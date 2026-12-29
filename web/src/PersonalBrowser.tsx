import { t } from "./i18n/runtime";
import {
  createContext,
  useCallback,
  useContext,
  useEffect,
  useMemo,
  useRef,
  useState,
  type ReactNode,
} from "react";
import {
  ArrowUp,
  Check,
  ChevronLeft,
  Ellipsis,
  Eye,
  EyeOff,
  Globe,
  Keyboard,
  Lock,
  LockOpen,
  RefreshCw,
  Square,
  Trash2,
  X,
} from "lucide-react";
import { DropdownMenu } from "@astryxdesign/core/DropdownMenu";
import {
  Button,
  Dialog,
  DialogBody,
  DialogHeader,
  ErrorNotice,
  HStack,
  Loading,
  TextInput,
  VStack,
} from "./ui";
import { useQueryClient } from "@tanstack/react-query";
import { useSession } from "./session";
import {
  signInMessage,
  vaultLoginFor,
  type VaultList,
  type VaultLogin,
} from "./vault";
import {
  addressURL,
  browserApi,
  browserHumanControl,
  hostLabel,
  liveViewURL,
  type BrowserAction,
  type BrowserCard,
  type BrowserCommand,
  type BrowserStatus,
  type BrowserViewer,
} from "./api/browser";
import { useSyncNotice } from "./sync";

const message = (error: unknown) =>
  error instanceof Error ? error.message : String(error);

/**
 * One controller per open viewer. Mirrors the iOS sheet: open, read status on each change notice,
 * renew the Live View grant and send heartbeats while this viewer is open.
 */
function useBrowserController(isOpen: boolean, run: number) {
  const { api, fixture } = useSession();
  const browser = useMemo(() => browserApi(api), [api]);
  const [controllerId] = useState(() => crypto.randomUUID());
  const [status, setStatus] = useState<BrowserStatus>();
  const [viewer, setViewer] = useState<BrowserViewer>();
  const [error, setError] = useState<string>();
  const [busy, setBusy] = useState(false);
  const revision = useRef(0);
  const renewal = useRef(0);
  const resumeId = useRef(crypto.randomUUID());
  const statusRef = useRef<BrowserStatus>(undefined);
  const viewerRef = useRef<BrowserViewer>(undefined);
  const busyRef = useRef(false);
  const apply = useCallback((next: BrowserStatus) => {
    statusRef.current = next;
    setStatus(next);
  }, []);
  const show = useCallback((next?: BrowserViewer) => {
    viewerRef.current = next;
    setViewer(next);
  }, []);
  const refreshViewer = useCallback(
    async (pageId?: string) => {
      const current = statusRef.current;
      if (!current?.generation || current.status !== "ready") return;
      const before = revision.current;
      const result = await browser.viewer(
        controllerId,
        current.generation,
        pageId,
      );
      if (
        before !== revision.current ||
        statusRef.current?.generation !== current.generation ||
        statusRef.current?.status !== "ready"
      )
        return;
      if (!liveViewURL(result.url, fixture))
        throw new Error(t("personalBrowser.impoReturnedUnsupportedBrowserView"));
      show(result);
      setError(undefined);
      renewal.current =
        Date.now() + (result.refreshAfterSeconds ?? 480) * 1000;
    },
    [browser, controllerId, fixture, show],
  );

  // A `browser` notice (contracts/sync.md) wakes the status loop; nothing re-reads it on a timer.
  const wake = useRef<() => void>(undefined);
  useSyncNotice("browser", () => wake.current?.());
  useEffect(() => {
    if (!isOpen) return;
    const abort = new AbortController();
    const { signal } = abort;
    setError(undefined);
    /** Resolves on the next `browser` notice ("status") or at `ms` ("timer"). */
    const nextWake = (ms: number | undefined) =>
      new Promise<"status" | "timer">((resolve, reject) => {
        const done = (value: "status" | "timer") => {
          clearTimeout(timer);
          wake.current = undefined;
          signal.removeEventListener("abort", stop);
          resolve(value);
        };
        const stop = () => {
          clearTimeout(timer);
          wake.current = undefined;
          reject(signal.reason);
        };
        const timer =
          ms === undefined ? undefined : setTimeout(() => done("timer"), ms);
        wake.current = () => done("status");
        signal.addEventListener("abort", stop, { once: true });
      });
    const ours = (value?: BrowserStatus) =>
      value?.status === "starting" || value?.status === "ready";
    (async () => {
      apply(await browser.control("open", controllerId));
      let reopenAfterCleanup = statusRef.current?.status === "closing";
      let heartbeat = 0;
      let read: "status" | "timer" = "status";
      while (!signal.aborted) {
        const before = revision.current;
        // The lease's heartbeat answers with the status, so a timer wake reads nothing else.
        const beat = read === "timer" && ours(statusRef.current);
        const next = beat
          ? await browser.control("heartbeat", controllerId)
          : await browser.status(signal);
        if (beat) heartbeat = Date.now();
        if (signal.aborted) return;
        if (before !== revision.current) {
          read = "status";
          continue;
        }
        apply(next);
        if (next.status !== "ready") show(undefined);
        if (next.status === "idle") {
          if (reopenAfterCleanup) {
            reopenAfterCleanup = false;
            apply(await browser.control("open", controllerId));
            read = "status";
            continue;
          }
          show(undefined);
          setError(
            t("personalBrowser.yourBrowserSessionEndedReopen"),
          );
        }
        if (next.status === "failed")
          setError(next.error || t("personalBrowser.couldNotOpenYourBrowser"));
        if (next.status === "ready") {
          if (
            viewerRef.current?.generation !== next.generation ||
            Date.now() >= renewal.current
          )
            await refreshViewer();
        }
        if (Date.now() - heartbeat > 25_000 && ours(next)) {
          await browser.control("heartbeat", controllerId);
          heartbeat = Date.now();
        }
        // While this viewer holds the browser, wake for the next heartbeat or Live View renewal.
        const due = ours(next)
          ? Math.min(
              heartbeat + 25_000,
              next.status === "ready" ? renewal.current : Infinity,
            ) - Date.now()
          : undefined;
        read = await nextWake(due === undefined ? undefined : Math.max(1000, due));
      }
    })().catch((e) => {
      if (!signal.aborted) {
        show(undefined);
        setError(message(e));
      }
    });
    return () => {
      abort.abort();
      revision.current++;
      show(undefined);
      // Leaving this view never closes another screen's browser.
      void browser.control("detach", controllerId).catch(() => {});
    };
  }, [isOpen, run, browser, controllerId, apply, show, refreshViewer]);

  const control = useCallback(
    async (action: BrowserAction) => {
      if (busyRef.current) return false;
      revision.current++;
      busyRef.current = true;
      setBusy(true);
      try {
        apply(
          await browser.control(
            action,
            controllerId,
            action === "resume" ? resumeId.current : undefined,
          ),
        );
        if (action === "resume") resumeId.current = crypto.randomUUID();
        setError(undefined);
        return true;
      } catch (e) {
        setError(message(e));
        return false;
      } finally {
        busyRef.current = false;
        setBusy(false);
      }
    },
    [browser, controllerId, apply],
  );
  const canControl =
    browserHumanControl(status) &&
    status?.controllerId === controllerId &&
    viewer?.generation === status?.generation &&
    !!viewer &&
    !busy;
  const input = useCallback(
    async (command: BrowserCommand) => {
      const current = statusRef.current,
        pageId = viewerRef.current?.pageId;
      if (
        busyRef.current ||
        !browserHumanControl(current) ||
        current?.controllerId !== controllerId ||
        !current?.generation ||
        viewerRef.current?.generation !== current.generation ||
        !pageId
      )
        return false;
      revision.current++;
      busyRef.current = true;
      setBusy(true);
      try {
        // Uncertain mutations are never retried automatically.
        await browser.input(controllerId, current.generation, pageId, command);
        setError(undefined);
        return true;
      } catch (e) {
        setError(message(e));
        return false;
      } finally {
        busyRef.current = false;
        setBusy(false);
      }
    },
    [browser, controllerId],
  );
  return {
    status,
    viewer,
    error,
    setError,
    busy,
    canControl,
    humanControl: browserHumanControl(status) && status?.controllerId === controllerId,
    control,
    input,
    refreshViewer: (pageId?: string) =>
      refreshViewer(pageId).catch((e) => setError(message(e))),
  };
}

const endingNoticeMs = 120_000;

function useEndsSoon(expiresAt: string | undefined) {
  const [endsSoon, setEndsSoon] = useState(false);
  useEffect(() => {
    setEndsSoon(false);
    const left = Date.parse(expiresAt ?? "") - Date.now();
    if (!(left > 0)) return;
    const timer = setTimeout(() => setEndsSoon(true), Math.max(0, left - endingNoticeMs));
    return () => clearTimeout(timer);
  }, [expiresAt]);
  return endsSoon;
}

export function PersonalBrowserDialog({
  isOpen,
  onClose,
}: {
  isOpen: boolean;
  onClose: () => void;
}) {
  const { fixture } = useSession();
  const [run, setRun] = useState(0);
  const [frameRevision, setFrameRevision] = useState(0);
  const frame = useRef<HTMLIFrameElement>(null);
  const browser = useBrowserController(isOpen, run);
  const { status, viewer, error, busy, canControl } = browser;
  const human = browser.humanControl;
  const endsSoon = useEndsSoon(status?.status === "ready" ? status.expiresAt : undefined);
  const [keyboard, setKeyboard] = useState(false);
  const [secure, setSecure] = useState(false);
  const [text, setText] = useState("");
  const [address, setAddress] = useState<string>();
  const [confirmReset, setConfirmReset] = useState(false);
  useEffect(() => {
    if (!human) {
      setKeyboard(false);
      setText("");
    }
  }, [human]);
  useEffect(() => {
    if (isOpen) return;
    setText("");
    setKeyboard(false);
    setAddress(undefined);
    setConfirmReset(false);
  }, [isOpen]);
  // The provider frame reports a lost connection; website content cannot reach the app.
  useEffect(() => {
    if (!viewer) return;
    const origin = new URL(viewer.url).origin;
    const listen = (event: MessageEvent) => {
      if (event.origin === origin && event.source === frame.current?.contentWindow && event.data === "browserbase-disconnected")
        browser.setError(t("personalBrowser.connectionLostRefreshConnectionContinue"));
    };
    window.addEventListener("message", listen);
    return () => window.removeEventListener("message", listen);
  }, [viewer, browser.setError]);

  const page = viewer?.pages?.find((p) => p.id === viewer.pageId);
  const ready = status?.status === "ready";
  const refreshConnection = async () => {
    await browser.refreshViewer(viewer?.pageId);
    setFrameRevision((revision) => revision + 1);
  };
  const src = viewer && liveViewURL(viewer.url, fixture);
  const title = human
    ? t("personalBrowser.youReControl")
    : status?.title || t("personalBrowser.yourBrowser");
  const subtitle = ready
    ? hostLabel(page?.url) || t("personalBrowser.yourBrowser")
    : status?.status === "idle"
      ? t("personalBrowser.sessionEnded")
      : status?.status === "failed"
        ? t("personalBrowser.couldNotConnect")
        : status?.status === "closing"
          ? t("personalBrowser.savingYourBrowser")
          : t("chat.connecting");
  const sendText = async () => {
    if (text && (await browser.input({ type: "text", text }))) setText("");
  };
  const done = async () => {
    if (human && status?.submissionId) {
      if (await browser.control("resume")) {
        setKeyboard(false);
        setText("");
      }
    } else onClose();
  };

  return (
    <Dialog
      isOpen={isOpen}
      onOpenChange={(open) => !open && onClose()}
      width="min(1200px, 96vw)"
      maxHeight="94dvh"
      className="browser-dialog"
    >
      <DialogHeader
        title={title}
        subtitle={subtitle}
        startContent={
          <DropdownMenu
            button={{
              label: t("personalBrowser.browserOptions"),
              isIconOnly: true,
              icon: <Ellipsis />,
              variant: "ghost",
            }}
            hasChevron={false}
            items={[
              {
                label: t("personalBrowser.goWebsite"),
                icon: <Globe />,
                isDisabled: !canControl,
                onClick: () => setAddress(""),
              },
              {
                label: t("personalBrowser.refreshConnection"),
                icon: <RefreshCw />,
                isDisabled: !ready,
                onClick: () => void refreshConnection(),
              },
              ...(viewer?.pages?.length
                ? [
                    {
                      type: "section" as const,
                      title: t("personalBrowser.tabs"),
                      items: viewer.pages.map((p) => ({
                        id: p.id,
                        label: p.title || t("personalBrowser.browserTab"),
                        description: hostLabel(p.url),
                        onClick: () => void browser.refreshViewer(p.id),
                      })),
                    },
                  ]
                : []),
              { type: "divider" as const },
              {
                label: t("personalBrowser.clearBrowserData"),
                icon: <Trash2 />,
                variant: "destructive",
                onClick: () => setConfirmReset(true),
              },
            ]}
          />
        }
        endContent={
          <Button
            label={human ? t("personalBrowser.doneUsingBrowser") : t("personalBrowser.closeBrowser")}
            isIconOnly
            icon={human ? <Check /> : <X />}
            variant="ghost"
            isDisabled={busy}
            onClick={() => void done()}
            data-testid="browser-done"
          />
        }
      />
      <DialogBody className="browser-body" gap={3}>
        {address !== undefined && (
          <HStack gap={2} vAlign="end" className="browser-address">
            <TextInput
              label={t("personalBrowser.goWebsite")}
              isLabelHidden
              placeholder="https://example.com"
              value={address}
              hasAutoFocus
              autoComplete="off"
              onChange={setAddress}
              onKeyDown={(event) => {
                if (event.key === "Escape") setAddress(undefined);
                if (
                  event.key !== "Enter" ||
                  event.nativeEvent.isComposing ||
                  !address.trim()
                )
                  return;
                event.preventDefault();
                void browser
                  .input({ type: "navigate", url: addressURL(address) })
                  .then((ok) => ok && setAddress(undefined));
              }}
              width="100%"
            />
            <Button
              label={t("desktop.main.go")}
              variant="primary"
              isDisabled={!address.trim() || !canControl}
              onClick={() =>
                void browser
                  .input({ type: "navigate", url: addressURL(address) })
                  .then((ok) => ok && setAddress(undefined))
              }
            />
            <Button label={t("settings.cancel")} onClick={() => setAddress(undefined)} />
          </HStack>
        )}
        {confirmReset && (
          <HStack
            className="notice error"
            gap={3}
            vAlign="center"
            wrap="wrap"
            role="alert"
          >
            <p>{t("personalBrowser.clearSavedCookiesWebsiteLogins")}</p>
            <Button label={t("settings.cancel")} onClick={() => setConfirmReset(false)} />
            <Button
              label={t("personalBrowser.clearBrowserData")}
              variant="destructive"
              isLoading={busy}
              onClick={async () => {
                if (await browser.control("reset")) onClose();
              }}
            />
          </HStack>
        )}
        <VStack
          className="browser-stage"
          data-watching={!human || busy || undefined}
          gap={0}
          hAlign="center"
          vAlign="center"
        >
          {src ? (
            <iframe
              key={`${src}:${frameRevision}`}
              ref={frame}
              className="browser-live-view"
              title={t("personalBrowser.yourBrowser")}
              src={src}
              sandbox="allow-same-origin allow-scripts"
              allow="clipboard-read; clipboard-write"
              referrerPolicy="no-referrer"
              tabIndex={human ? 0 : -1}
              onError={() => browser.setError(t("personalBrowser.connectionLostRefreshConnectionContinue"))}
              data-testid="browser-viewer"
            />
          ) : error ? (
            <Globe className="browser-placeholder" aria-hidden />
          ) : (
            <Loading label={t("personalBrowser.openingYourBrowser")} />
          )}
        </VStack>
        {endsSoon && <p className="notice" role="status">{t("personalBrowser.sessionEndsSoon")}</p>}
        {error && (
          <ErrorNotice error={error} retry={() => { if (ready) void refreshConnection(); else setRun((r) => r + 1); }} />
        )}
        {keyboard && human && (
          <VStack gap={2} className="browser-keyboard">
            <HStack gap={2} vAlign="end">
              <Button
                label={secure ? t("personalBrowser.passwordInput") : t("personalBrowser.passwordInputOff")}
                isIconOnly
                icon={secure ? <Lock /> : <LockOpen />}
                variant="ghost"
                onClick={() => setSecure(!secure)}
              />
              <TextInput
                label={t("personalBrowser.typeSelectedField")}
                isLabelHidden
                placeholder={t("personalBrowser.typeSelectedField")}
                type={secure ? "password" : "text"}
                autoComplete="off"
                value={text}
                hasAutoFocus
                onChange={setText}
                onKeyDown={(event) => {
                  if (event.key !== "Enter" || event.nativeEvent.isComposing)
                    return;
                  event.preventDefault();
                  void sendText();
                }}
                width="100%"
                data-testid="browser-text"
              />
              <Button
                label={t("personalBrowser.sendText")}
                isIconOnly
                icon={<ArrowUp />}
                variant="primary"
                isDisabled={!text || !canControl}
                onClick={() => void sendText()}
              />
            </HStack>
            <HStack gap={1} hAlign="end">
              {([["Tab", "tab"], ["Backspace", "backspace"], ["Enter", "enter"]] as const).map(([key, name]) => (
                <Button
                  key={key}
                  label={t(`browserKey.${name}`)}
                  variant="ghost"
                  isDisabled={!canControl}
                  onClick={() => void browser.input({ type: "key", key })}
                />
              ))}
            </HStack>
          </VStack>
        )}
        <HStack gap={3} vAlign="center" hAlign="between">
          {status?.submissionId ? (
            <Button
              label={t("personalBrowser.stopCurrentAction")}
              icon={<Square />}
              isDisabled={busy}
              onClick={() => void browser.control("stop")}
              data-testid="browser-stop"
            />
          ) : (
            <Button
              label={t("ui.back")}
              isIconOnly
              icon={<ChevronLeft />}
              isDisabled={!canControl}
              onClick={() => void browser.input({ type: "back" })}
            />
          )}
          {human ? (
            <Button
              label={keyboard ? t("personalBrowser.hideTextInput") : t("personalBrowser.typeText")}
              icon={<Keyboard />}
              onClick={() => setKeyboard(!keyboard)}
              aria-pressed={keyboard}
              data-testid="browser-keyboard"
            />
          ) : (
            <Button
              label={t("personalBrowser.takeControl")}
              variant="primary"
              isDisabled={busy || !ready}
              onClick={() => void browser.control("take")}
              data-testid="browser-take"
            />
          )}
        </HStack>
      </DialogBody>
    </Dialog>
  );
}

const BrowserLauncher = createContext<(() => void) | null>(null);
/** One viewer per window, opened from navigation or any Browser card. */
export function PersonalBrowserProvider({ children }: { children: ReactNode }) {
  const [open, setOpen] = useState(false);
  const launch = useCallback(() => setOpen(true), []);
  // The native Settings command replaces this viewer instead of stacking dialogs.
  useEffect(() => window.impoDesktop?.onOpenSettings?.(() => setOpen(false)), []);
  return (
    <BrowserLauncher.Provider value={launch}>
      {children}
      <PersonalBrowserDialog isOpen={open} onClose={() => setOpen(false)} />
    </BrowserLauncher.Provider>
  );
}
export const useBrowserLauncher = () => useContext(BrowserLauncher);

function BrowserCardView({
  card,
  onSignIn,
}: {
  card: BrowserCard;
  onSignIn?: (text: string) => void;
}) {
  const { api } = useSession();
  const launch = useBrowserLauncher();
  const [preview, setPreview] = useState<string>();
  const signIn = card.signIn && onSignIn ? card.signIn : undefined;
  // Read once, then again after each `browser` notice (contracts/sync.md), never on a timer.
  const [changes, setChanges] = useState(0);
  useSyncNotice("browser", () => setChanges((n) => n + 1));
  useEffect(() => {
    if (signIn) return;
    const abort = new AbortController();
    void browserApi(api)
      .preview(abort.signal)
      .then((result) => {
        if (result?.image && !abort.signal.aborted)
          setPreview(`data:image/jpeg;base64,${result.image}`);
      })
      .catch(() => {});
    return () => abort.abort();
  }, [api, changes, signIn]);
  return (
    <VStack className="browser-card" gap={3} data-testid="browser-card">
      <HStack gap={3} vAlign="center">
        <HStack
          className="browser-card-icon"
          hAlign="center"
          vAlign="center"
          aria-hidden
        >
          {signIn ? <Lock /> : <Globe />}
        </HStack>
        <VStack gap={1}>
          <h3>{signIn ? t("personalBrowser.signWebsite", { website: signIn.website }) : t("app.browser")}</h3>
          <p className="generated-summary">
            {signIn
              ? t("personalBrowser.savedSavedLoginsImpoTypes")
              : card.title}
          </p>
        </VStack>
      </HStack>
      {signIn ? (
        <SignInForm
          website={signIn.website}
          onSaved={() => onSignIn?.(signInMessage(signIn.website))}
        />
      ) : (
        preview && <img className="browser-card-preview" src={preview} alt="" />
      )}
      {launch && (
        <Button
          label={signIn ? t("personalBrowser.signMyselfBrowser") : t("personalBrowser.openBrowser")}
          variant={signIn ? "ghost" : undefined}
          width="100%"
          onClick={launch}
          data-testid="browser-card-open"
        />
      )}
    </VStack>
  );
}

/** Saves the login to the Vault, then the card sends the follow-up. The password stays in this form. */
function SignInForm({
  website,
  onSaved,
}: {
  website: string;
  onSaved: () => void;
}) {
  const { api } = useSession();
  const queryClient = useQueryClient();
  const [existing, setExisting] = useState<VaultLogin | null>();
  const [username, setUsername] = useState("");
  const [password, setPassword] = useState("");
  const [showPassword, setShowPassword] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>();
  useEffect(() => {
    const request = new AbortController();
    api
      .get<VaultList>("/vault", request.signal)
      .then((list) => {
        const login = vaultLoginFor(list.logins, website) ?? null;
        setExisting(login);
        if (login) setUsername((current) => current || login.username);
      })
      // Without the list a save could duplicate a login, so the form stays disabled.
      .catch((e) => !request.signal.aborted && setError(e));
    return () => request.abort();
  }, [api, website]);
  async function save() {
    if (!password || busy || existing === undefined) return;
    setBusy(true);
    setError(undefined);
    try {
      if (existing)
        await api.mutate(
          `/vault/logins/${existing.id}`,
          { name: existing.name, username, password, websites: existing.websites },
          "PUT",
        );
      else
        await api.mutate("/vault/logins", {
          id: crypto.randomUUID(),
          name: website,
          username,
          password,
          websites: [website],
        });
      setPassword("");
      await queryClient.invalidateQueries({ queryKey: ["/vault"] });
      onSaved();
    } catch (e) {
      setError(e);
    } finally {
      setBusy(false);
    }
  }
  return (
    <VStack gap={3}>
      <TextInput
        label={t("personalBrowser.usernameEmailOrPhone")}
        width="100%"
        autoComplete="off"
        value={username}
        onChange={setUsername}
        data-testid="sign-in-username"
      />
      <HStack gap={2} vAlign="end">
        <TextInput
          label={t("personalBrowser.password")}
          type={showPassword ? "text" : "password"}
          width="100%"
          autoComplete="new-password"
          value={password}
          onChange={setPassword}
          data-testid="sign-in-password"
        />
        <Button
          label={showPassword ? t("personalBrowser.hidePassword") : t("personalBrowser.showPassword")}
          icon={showPassword ? <EyeOff /> : <Eye />}
          isIconOnly
          variant="ghost"
          onClick={() => setShowPassword(!showPassword)}
        />
      </HStack>
      {error !== undefined && <ErrorNotice error={error} />}
      <Button
        label={t("personalBrowser.saveSign")}
        width="100%"
        onClick={() => void save()}
        isLoading={busy}
        isDisabled={!password || existing === undefined}
        data-testid="sign-in-save"
      />
    </VStack>
  );
}
export function BrowserCards({
  cards,
  onSignIn,
}: {
  cards: BrowserCard[];
  /** Present only on the live reply, as for reply links; older sign-in requests show a plain card. */
  onSignIn?: (text: string) => void;
}) {
  return cards.map((card) => (
    <BrowserCardView key={card.browserId} card={card} onSignIn={onSignIn} />
  ));
}
