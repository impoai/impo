import { readKeptLogin, readPendingSignOut } from "./clerk-session";
import { t } from "./i18n/runtime";
import { Tooltip } from "@astryxdesign/core/Tooltip";
import { useEffect, useRef, useState, useSyncExternalStore } from "react";
import { CircleArrowUp, X } from "lucide-react";
import { useQuery } from "@tanstack/react-query";
import { ComputerPermissionGuide, permissionAllowed, permissionLabel } from "./ComputerPermissionGuide";
import type { DesktopBridge, DesktopPreferences, DesktopState, DesktopUpdate } from "../../contracts/desktop";
import { useSession } from "./session";
import { VStack, HStack, Button, Switch, ErrorNotice } from "./ui";

declare global { interface Window { impoDesktop?: DesktopBridge } }
let current: DesktopState | undefined;
let currentAccount: string | undefined;
type DesktopConnection = { error?: string; refreshing: boolean; retry?: () => void };
const emptyConnection: DesktopConnection = { refreshing: false };
let connection = emptyConnection;
let sessionEpoch = 0;
let disconnecting: Promise<unknown> = Promise.resolve();
const listeners = new Set<() => void>();
// The session re-reads the native state every second. An equal read keeps the old object, so
// nothing that reads useDesktop() renders again (Chat and every reply row read it).
const same = (a: unknown, b: unknown) => a === b || (!!a && !!b && JSON.stringify(a) === JSON.stringify(b));
function publish(state: DesktopState | undefined) {
  if (same(state, current)) return;
  current = state;
  listeners.forEach(listener => listener());
}
function publishConnection(value: DesktopConnection) {
  if (value.error === connection.error && value.refreshing === connection.refreshing && value.retry === connection.retry) return;
  connection = value;
  listeners.forEach(listener => listener());
}
export function useDesktop() {
  const { account } = useSession();
  return useSyncExternalStore(listener => { listeners.add(listener); return () => { listeners.delete(listener); }; }, () => currentAccount === account ? current : undefined, () => undefined);
}
export function useDesktopConnection() {
  const { account } = useSession();
  return useSyncExternalStore(listener => { listeners.add(listener); return () => { listeners.delete(listener); }; }, () => currentAccount === account ? connection : emptyConnection, () => emptyConnection);
}
/** Authentication follows the account, while execution lives in the desktop main process. */
export function DesktopSession({ onReady }: { onReady: (ready: boolean) => void }) {
  const { api, account } = useSession();
  useEffect(() => {
    const bridge = window.impoDesktop;
    if (!bridge) return;
    const epoch = ++sessionEpoch;
    let alive = true, refreshing = false, lastToken = 0, retryAfter = 0;
    let pendingConnect: Promise<void> | undefined;
    let restoring = true;
    const isCurrent = () => alive && sessionEpoch === epoch;
    const retry = () => void refresh(true);
    async function refresh(force = false) {
      if (!isCurrent() || refreshing || (!force && Date.now() < retryAfter)) return;
      refreshing = true;
      if (force) lastToken = 0;
      publishConnection({ ...connection, refreshing: true, retry });
      try {
        // Finish the previous account's native handshake and disconnect before a new one starts.
        await disconnecting;
        if (!isCurrent()) return;
        if (restoring && bridge!.rewindRestore) {
          restoring = false;
          try {
            const kept = readKeptLogin(localStorage);
            if (kept?.account === account && !readPendingSignOut(localStorage, kept)) {
              pendingConnect = bridge!.rewindRestore(kept).then(ok => { if (ok && isCurrent()) onReady(true); });
              await pendingConnect;
              pendingConnect = undefined;
            }
          } catch { pendingConnect = undefined; }
          if (!isCurrent()) return;
        }
        if (Date.now() - lastToken > 25000) {
          const token = await api.desktopToken();
          if (!isCurrent()) return;
          if (!token) {
            onReady(false);
            await bridge!.disconnect(account);
            if (!isCurrent()) return;
            publish(undefined);
            throw new Error(t("desktop.yourSignSessionCouldNot"));
          }
          pendingConnect = bridge!.connect({ account, token });
          await pendingConnect;
          pendingConnect = undefined;
          if (!isCurrent()) return;
          lastToken = Date.now();
          onReady(true);
        }
        const state = await bridge!.state();
        if (!isCurrent()) return;
        retryAfter = 0;
        publish(state);
        publishConnection({ refreshing: false, retry });
      } catch (error) {
        if (!isCurrent()) return;
        lastToken = 0;
        retryAfter = Date.now() + 5000;
        if (current) publish({ ...current, connected: false, deviceId: undefined });
        const message = String((error as Error).message || error).replace(/^Error invoking remote method '[^']+': (?:Error: )?/, "");
        publishConnection({ refreshing: false, retry, error: message });
      } finally {
        refreshing = false;
      }
    }
    onReady(false);
    currentAccount = account;
    publish(undefined);
    publishConnection({ refreshing: false, retry });
    void refresh();
    const timer = setInterval(() => void refresh(), 1000);
    return () => {
      alive = false;
      clearInterval(timer);
      if (sessionEpoch === epoch) {
        sessionEpoch++;
        currentAccount = undefined;
        publish(undefined);
        publishConnection(emptyConnection);
      }
      disconnecting = Promise.all([disconnecting, pendingConnect?.catch(() => undefined)])
        .then(() => bridge.disconnect(account)).catch(() => undefined);
    };
  }, [api, account, onReady]);
  return null;
}
let keptUpdate: DesktopUpdate | undefined;
export function useDesktopUpdate() {
  const [update, setUpdate] = useState(keptUpdate);
  useEffect(() => {
    const bridge = window.impoDesktop;
    if (!bridge) return;
    let alive = true;
    let receivedEvent = false;
    const keep = (value: DesktopUpdate) => { keptUpdate = value; setUpdate(value); };
    const stop = bridge.onUpdate(value => {
      receivedEvent = true;
      keep(value);
    });
    void bridge.update().then(value => { if (alive && !receivedEvent) keep(value); }, () => undefined);
    return () => { alive = false; stop(); };
  }, []);
  return update;
}
export function useDesktopAppInfo() {
  const read = window.impoDesktop?.appInfo;
  return useQuery({
    queryKey: ["desktop-app-info"], queryFn: () => read!(), enabled: !!read, staleTime: Infinity,
  });
}
const remindersKey = "impo:desktop-update-reminders";
function readUpdateReminders() {
  try { return localStorage.getItem(remindersKey) !== "off"; } catch { return true; }
}
let updateReminders = window.impoDesktop ? readUpdateReminders() : true;
const reminderListeners = new Set<() => void>();
function subscribeToReminders(listener: () => void) {
  reminderListeners.add(listener);
  return () => { reminderListeners.delete(listener); };
}
function setUpdateReminders(enabled: boolean) {
  try { localStorage.setItem(remindersKey, enabled ? "on" : "off"); } catch {}
  updateReminders = enabled;
  reminderListeners.forEach(listener => listener());
}
function useUpdateReminders() {
  return useSyncExternalStore(subscribeToReminders, () => updateReminders);
}
function RestartToUpdate({ update, variant, onError }: { update: DesktopUpdate; variant: "primary" | "secondary" | "glass"; onError: (error: unknown) => void }) {
  const install = () => { onError(undefined); window.impoDesktop!.installUpdate().catch(onError); };
  // The sidebar button matches Start Rewind beside it; Settings names the version.
  if (variant === "glass") return <Button label={t("desktop.main.restartUpdate")} variant="glass" icon={<CircleArrowUp />} isDisabled={update.status === "installing"} onClick={install} />;
  return (
    <Button label={update.version ? t("desktop.restartUpdateImpoVersion", { version: update.version }) : t("desktop.restartUpdateImpo")}
      variant={variant} isDisabled={update.status === "installing"} onClick={install}>
      <HStack as="span" gap={2} vAlign="center"><CircleArrowUp size={16} />{t("desktop.main.restartUpdate")}</HStack>
    </Button>
  );
}
type ReadyUpdate = DesktopUpdate & { status: "ready" | "installing" };
const updateReady = (update?: DesktopUpdate): update is ReadyUpdate => update?.status === "ready" || update?.status === "installing";
let deferredUpdate: string | undefined;
export function DesktopUpdateNavButton({ iconOnly = false }: { iconOnly?: boolean }) {
  const update = useDesktopUpdate();
  const reminders = useUpdateReminders();
  const [deferred, setDeferred] = useState(deferredUpdate);
  const [error, setError] = useState<unknown>();
  if (!window.impoDesktop || !updateReady(update) || !reminders) return null;
  const version = update.version ?? "";
  if (update.status === "ready" && deferred === version) return null;
  return (
    <VStack gap={2}>
      <HStack gap={1} vAlign="center">
      {iconOnly ? (
        <Tooltip content={t("desktop.main.restartUpdate")} placement="end" delay={150}>
          <Button label={t("desktop.main.restartUpdate")} variant="glass" icon={<CircleArrowUp />} isIconOnly isDisabled={update.status === "installing"}
            onClick={() => { setError(undefined); window.impoDesktop!.installUpdate().catch(setError); }} />
        </Tooltip>
      ) : <RestartToUpdate update={update} variant="glass" onError={setError} />}
      {update.status === "ready" && <Button label={t("desktop.updateLater")} icon={<X />} isIconOnly
        tooltip={t("desktop.updateLater")} variant="ghost" size="sm" onClick={() => {
          deferredUpdate = version;
          setDeferred(version);
        }} />}
      </HStack>
      {!!error && <ErrorNotice error={error} />}
    </VStack>
  );
}
/** The installed version stays discoverable even when no update is waiting. */
export function DesktopUpdateButton({ versionOnly = false }: { versionOnly?: boolean }) {
  const update = useDesktopUpdate();
  const { data: appInfo, isLoading: readingVersion } = useDesktopAppInfo();
  const [error, setError] = useState<unknown>();
  if (!window.impoDesktop) return null;
  const versionLabel = appInfo ? `${t("app.name")} ${appInfo.version}${appInfo.build === undefined ? "" : ` (${appInfo.build})`}` : readingVersion ? t("desktop.checkingInstalledVersion") : t("desktop.seeImpoAboutImpoInstalled");
  return (
    <VStack gap={2}>
      <p className="muted" data-testid="settings-version">{versionLabel}</p>
      {!versionOnly && updateReady(update) && <RestartToUpdate update={update} variant="secondary" onError={setError} />}
      {!!error && <ErrorNotice error={error} />}
    </VStack>
  );
}
export function DesktopAppUpdates({ update }: { update?: DesktopUpdate }) {
  const { data: appInfo, isLoading: readingVersion } = useDesktopAppInfo();
  const reminders = useUpdateReminders();
  const [checkError, setCheckError] = useState(false);
  const [installError, setInstallError] = useState<unknown>();
  const check = window.impoDesktop?.checkForUpdates;

  useEffect(() => { void check?.().catch(() => setCheckError(true)); }, [check]);

  const ready = updateReady(update);
  const checking = update?.status === "checking" || !update || (update.status === "idle" && !update.checked);
  const downloading = update?.status === "downloading";
  const unavailable = !check || update?.status === "unavailable";
  const status = ready
    ? update.version ? t("appUpdates.newVersion", { version: update.version }) : t("appUpdates.ready")
    : unavailable ? t("appUpdates.unavailable")
    : checkError || update?.status === "error" ? t("appUpdates.checkError")
    : downloading ? t("appUpdates.downloading")
    : checking ? t("appUpdates.checking") : t("appUpdates.upToDate");
  const version = appInfo
    ? `${appInfo.version}${appInfo.build === undefined ? "" : ` (${appInfo.build})`}`
    : readingVersion ? t("desktop.checkingInstalledVersion") : t("desktop.seeImpoAboutImpoInstalled");

  return (
    <VStack gap={6}>
      <VStack className="settings-group" gap={3}>
        <HStack hAlign="between" vAlign="center" gap={3}>
          <span>{t("appUpdates.version")}</span>
          <span className="muted">{version}</span>
        </HStack>
        <p role="status" className="muted">{status}</p>
        {ready ? <RestartToUpdate update={update} variant="primary" onError={setInstallError} /> : check && (
          <Button label={t("appUpdates.check")} variant="primary" isDisabled={unavailable || update?.status === "checking" || downloading}
            onClick={() => { setCheckError(false); void check().catch(() => setCheckError(true)); }} />
        )}
        {!!installError && <ErrorNotice error={installError} />}
      </VStack>
      {!unavailable && <VStack className="settings-group" gap={3}>
        <Switch label={t("appUpdates.reminders")} value={reminders} width="100%" labelPosition="start" labelSpacing="spread"
          onChange={setUpdateReminders} />
        <p className="muted">{t("appUpdates.remindersFooter")}</p>
      </VStack>}
    </VStack>
  );
}
export function DesktopSettings() {
  const { account } = useSession();
  const desktop = useDesktop();
  const connection = useDesktopConnection();
  const [error, setError] = useState<unknown>();
  const [pending, setPending] = useState<{ name: string; epoch: number }>();
  const actionRef = useRef<typeof pending>(undefined);
  useEffect(() => {
    setError(undefined);
    setPending(undefined);
    actionRef.current = undefined;
    return () => { actionRef.current = undefined; };
  }, [account]);
  const bridge = window.impoDesktop;
  if (!bridge) return null;
  async function action(name: string, run: () => Promise<unknown>, returnsState = false) {
    const epoch = sessionEpoch;
    if (actionRef.current?.epoch === epoch) return;
    const request = { name, epoch };
    actionRef.current = request;
    setPending(request);
    setError(undefined);
    try {
      const result = await run();
      if (epoch !== sessionEpoch || actionRef.current !== request) return;
      const next = returnsState ? result as DesktopState : await bridge!.state();
      if (epoch === sessionEpoch && actionRef.current === request) publish(next);
    } catch (error) {
      if (epoch === sessionEpoch && actionRef.current === request) setError(error);
    } finally {
      if (actionRef.current === request) {
        actionRef.current = undefined;
        setPending(undefined);
      }
    }
  }
  const preferences = desktop?.preferences;
  const helper = desktop?.helper;
  const busy = pending?.epoch === sessionEpoch;
  const screen = helper && helper.status !== "ready" ? undefined : desktop?.permissions.screen;
  const accessibility = helper && helper.status !== "ready" ? undefined : desktop?.permissions.accessibility;
  const needsScreen = preferences?.input && !preferences.screen;
  const blocked = !preferences?.paused && ((preferences?.screen && (!permissionAllowed(screen) || (helper && helper.status !== "ready"))) || (preferences?.input && (needsScreen || !permissionAllowed(accessibility))));
  const needsFolder = preferences && (preferences.files || preferences.shell) && !preferences.roots.length;
  const hasCapabilities = preferences && (((preferences.files || preferences.shell) && preferences.roots.length > 0) || preferences.screen || preferences.open);
  const options: { key: keyof Omit<DesktopPreferences, "roots" | "paused">; label: string; description: string }[] = [
    { key: "files", label: t("desktop.filesChosenFolders"), description: t("desktop.readTextListFilesCreating") },
    { key: "shell", label: t("desktop.commands"), description: t("desktop.reviewEachCommandBeforeRuns") },
    { key: "screen", label: t("desktop.screenSharing"), description: t("desktop.shareScreenshotsYourPrimaryDisplay") },
    { key: "input", label: t("desktop.keyboardMouse"), description: t("desktop.allowControl10MinutesStop") },
    { key: "open", label: t("desktop.openLinks"), description: t("desktop.askBeforeOpeningLinkYour") },
  ];
  return (
    <VStack as="section" gap={4}>
      <p role="status">{connection.error ? t("desktop.thisComputerCouldNotConnect") : preferences?.paused ? t("desktop.computerAccessPaused") : preferences && !hasCapabilities ? needsScreen ? t("desktop.enableScreenSharingBeforeUsing") : needsFolder ? t("desktop.chooseFolderMakeFileAccess") : t("desktop.noComputerCapabilitiesAreEnabled") : !desktop?.connected ? t("desktop.connectingThisComputer") : blocked || needsFolder ? t("desktop.thisComputerConnectedSomeEnabled") : t("desktop.thisComputerAvailableYourAgent")}</p>
      <p className="muted">{t("desktop.desktopChatCanUseCapabilities")}</p>
      {connection.error && <VStack gap={2}>
        <ErrorNotice error={connection.error} />
        <HStack><Button label={t("desktop.retryConnection")} isLoading={connection.refreshing} isDisabled={connection.refreshing} onClick={connection.retry} /></HStack>
      </VStack>}
      {helper && preferences && <ComputerPermissionGuide key={account} bridge={bridge} helper={helper} screen={screen} accessibility={accessibility}
        busy={busy} pending={pending?.name} onAction={action} />}
      {preferences && <>
        <HStack gap={3} wrap="wrap">
          <Button label={preferences.paused ? t("desktop.resumeComputerAccess") : t("desktop.main.stopComputerAccess")}
            isLoading={busy && pending.name === "access"} isDisabled={busy}
            onClick={() => void action("access", () => preferences.paused ? bridge.configure({ paused: false }) : bridge.stop())} />
        </HStack>
        {options.map(({ key, label, description }) => (
          <Switch key={key} label={label} description={description} value={preferences[key]}
            labelPosition="start" labelSpacing="spread" width="100%"
            isLoading={busy && pending.name === key}
            isDisabled={busy || (key === "input" && (preferences.paused || !preferences.screen))}
            disabledMessage={key === "input" && (preferences.paused || !preferences.screen) ? t("desktop.resumeComputerAccessEnableScreen") : undefined}
            onChange={value => void action(key, () => bridge.configure({ [key]: value }), true)} />
        ))}
        <p className="eyebrow">{t("desktop.chosenFolders")}</p>
        {!preferences.roots.length && <p className="muted">{t("desktop.chooseFolderEnableFileAccess")}</p>}
        {preferences.roots.map(path => <HStack gap={3} wrap="wrap" key={path}>
          <p>{path}</p><Button label={t("desktop.removePath", { path })} variant="ghost" isDisabled={busy} onClick={() => void action("folders", () => bridge.removeFolder(path), true)} />
        </HStack>)}
        <Button label={t("desktop.chooseFolder")} isLoading={busy && pending.name === "folders"} isDisabled={busy} onClick={() => void action("folders", () => bridge.chooseFolder(), true)} />
        {!helper && <VStack gap={3}>
          <p className="eyebrow">{t("desktop.systemPermissions")}</p>
          <p>{t("desktop.permission.summary", { screen: permissionLabel(screen), accessibility: permissionLabel(accessibility) })}</p>
          <HStack gap={3} wrap="wrap">
            <Button label={t("rewindStart.allowScreenRecording")} isDisabled={busy || permissionAllowed(screen)} onClick={() => void action("screen-permission", () => bridge.permission("screen"))} />
            <Button label={t("desktop.allowAccessibility")} isDisabled={busy || permissionAllowed(accessibility)} onClick={() => void action("accessibility-permission", () => bridge.permission("accessibility"))} />
          </HStack>
        </VStack>}
        <p className="muted" role="status">{desktop?.activity}</p>
      </>}
      {!!(error || desktop?.error) && <ErrorNotice error={error || new Error(desktop?.error)} />}
    </VStack>
  );
}
