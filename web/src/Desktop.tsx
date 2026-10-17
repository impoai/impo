import { useEffect, useRef, useState, useSyncExternalStore } from "react";
import { CircleArrowUp } from "lucide-react";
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
function publish(state: DesktopState | undefined) { current = state; listeners.forEach(listener => listener()); }
function publishConnection(value: DesktopConnection) { connection = value; listeners.forEach(listener => listener()); }
export function useDesktop() {
  const { account } = useSession();
  return useSyncExternalStore(listener => { listeners.add(listener); return () => { listeners.delete(listener); }; }, () => currentAccount === account ? current : undefined, () => undefined);
}
function useDesktopConnection() {
  const { account } = useSession();
  return useSyncExternalStore(listener => { listeners.add(listener); return () => { listeners.delete(listener); }; }, () => currentAccount === account ? connection : emptyConnection, () => emptyConnection);
}
/** Authentication follows the account, while execution lives in the desktop main process. */
export function DesktopSession() {
  const { api, account } = useSession();
  useEffect(() => {
    const bridge = window.impoDesktop;
    if (!bridge) return;
    const epoch = ++sessionEpoch;
    let alive = true, refreshing = false, lastToken = 0, retryAfter = 0;
    let pendingConnect: Promise<void> | undefined;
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
        if (Date.now() - lastToken > 25000) {
          const token = await api.desktopToken();
          if (!isCurrent()) return;
          if (!token) {
            await bridge!.disconnect(account);
            if (!isCurrent()) return;
            publish(undefined);
            throw new Error("Your sign-in session could not connect this computer. Try again.");
          }
          pendingConnect = bridge!.connect({ account, token });
          await pendingConnect;
          pendingConnect = undefined;
          if (!isCurrent()) return;
          lastToken = Date.now();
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
  }, [api, account]);
  return null;
}
/** The installed version stays discoverable even when no update is waiting. */
export function DesktopUpdateButton() {
  const [update, setUpdate] = useState<DesktopUpdate>();
  const [appInfo, setAppInfo] = useState<{ version: string; build?: number }>();
  const [readingVersion, setReadingVersion] = useState(!!window.impoDesktop?.appInfo);
  const [error, setError] = useState<unknown>();
  useEffect(() => {
    const bridge = window.impoDesktop;
    if (!bridge) return;
    let alive = true;
    void bridge.appInfo?.().then(value => { if (alive) setAppInfo(value); }, () => undefined)
      .finally(() => { if (alive) setReadingVersion(false); });
    const refresh = () => void bridge.update?.().then(value => { if (alive) setUpdate(value); }, () => undefined);
    refresh();
    const timer = setInterval(refresh, 30000);
    return () => { alive = false; clearInterval(timer); };
  }, []);
  if (!window.impoDesktop) return null;
  const canUpdate = update?.status === "ready" || update?.status === "installing";
  return (
    <VStack gap={2}>
      <p className="muted" role="status">{appInfo
        ? `Impo ${appInfo.version}${appInfo.build === undefined ? "" : ` (build ${appInfo.build})`}`
        : readingVersion ? "Checking installed version…" : "See Impo → About Impo for the installed version."}</p>
      {canUpdate && <Button label={update.version ? `Restart to update to Impo ${update.version}` : "Restart to update Impo"}
        variant="secondary" isDisabled={update.status === "installing"}
        onClick={() => { setError(undefined); window.impoDesktop!.installUpdate().catch(setError); }}>
        <HStack as="span" gap={2} vAlign="center"><CircleArrowUp size={16} />Restart to update</HStack>
      </Button>}
      {!!error && <ErrorNotice error={error} />}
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
    { key: "files", label: "Files in chosen folders", description: "Read text and list files. Creating a file asks you first." },
    { key: "shell", label: "Commands", description: "Review each command before it runs. Commands can access your account beyond the chosen folders." },
    { key: "screen", label: "Screen sharing", description: "Share screenshots of your primary display with your agent." },
    { key: "input", label: "Keyboard and mouse", description: "Allow control for 10 minutes. Stop it at any time from the menu bar or with Ctrl/⌘ + Shift + Escape." },
    { key: "open", label: "Open links", description: "Ask before opening a link in your default browser." },
  ];
  return (
    <VStack as="section" gap={4}>
      <p role="status">{connection.error ? "This computer could not connect." : preferences?.paused ? "Computer access is paused." : preferences && !hasCapabilities ? needsScreen ? "Enable Screen sharing before using the keyboard and mouse." : needsFolder ? "Choose a folder to make file access or commands available." : "No computer capabilities are enabled." : !desktop?.connected ? "Connecting this computer…" : blocked || needsFolder ? "This computer is connected. Some enabled capabilities need attention below." : "This computer is available to your agent."}</p>
      <p className="muted">Desktop chat can use the capabilities you enable here. Closing the window keeps Impo in the menu bar. Quitting Impo stops computer access.</p>
      {connection.error && <VStack gap={2}>
        <ErrorNotice error={connection.error} />
        <HStack><Button label="Retry connection" isLoading={connection.refreshing} isDisabled={connection.refreshing} onClick={connection.retry} /></HStack>
      </VStack>}
      {helper && preferences && <ComputerPermissionGuide key={account} bridge={bridge} helper={helper} screen={screen} accessibility={accessibility}
        busy={busy} pending={pending?.name} onAction={action} />}
      {preferences && <>
        <HStack gap={3} wrap="wrap">
          <Button label={preferences.paused ? "Resume computer access" : "Stop computer access"}
            isLoading={busy && pending.name === "access"} isDisabled={busy}
            onClick={() => void action("access", () => preferences.paused ? bridge.configure({ paused: false }) : bridge.stop())} />
        </HStack>
        {options.map(({ key, label, description }) => (
          <Switch key={key} label={label} description={description} value={preferences[key]}
            labelPosition="start" labelSpacing="spread" width="100%"
            isLoading={busy && pending.name === key}
            isDisabled={busy || (key === "input" && (preferences.paused || !preferences.screen))}
            disabledMessage={key === "input" && (preferences.paused || !preferences.screen) ? "Resume computer access and enable Screen sharing first." : undefined}
            onChange={value => void action(key, () => bridge.configure({ [key]: value }), true)} />
        ))}
        <p className="eyebrow">Chosen folders</p>
        {!preferences.roots.length && <p className="muted">Choose a folder to enable file access or commands.</p>}
        {preferences.roots.map(path => <HStack gap={3} wrap="wrap" key={path}>
          <p>{path}</p><Button label={`Remove ${path}`} variant="ghost" isDisabled={busy} onClick={() => void action("folders", () => bridge.removeFolder(path), true)} />
        </HStack>)}
        <Button label="Choose a folder" isLoading={busy && pending.name === "folders"} isDisabled={busy} onClick={() => void action("folders", () => bridge.chooseFolder(), true)} />
        {!helper && <VStack gap={3}>
          <p className="eyebrow">System permissions</p>
          <p>Screen Recording: {permissionLabel(screen)}. Accessibility: {permissionLabel(accessibility)}.</p>
          <HStack gap={3} wrap="wrap">
            <Button label="Allow screen recording" isDisabled={busy || permissionAllowed(screen)} onClick={() => void action("screen-permission", () => bridge.permission("screen"))} />
            <Button label="Allow accessibility" isDisabled={busy || permissionAllowed(accessibility)} onClick={() => void action("accessibility-permission", () => bridge.permission("accessibility"))} />
          </HStack>
        </VStack>}
        <p className="muted" role="status">{desktop?.activity}</p>
      </>}
      {!!(error || desktop?.error) && <ErrorNotice error={error || new Error(desktop?.error)} />}
    </VStack>
  );
}
