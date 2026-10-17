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
import { useSession } from "./session";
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

const sleep = (ms: number, signal: AbortSignal) =>
  new Promise<void>((resolve, reject) => {
    const timer = setTimeout(resolve, ms);
    signal.addEventListener(
      "abort",
      () => {
        clearTimeout(timer);
        reject(signal.reason);
      },
      { once: true },
    );
  });
const message = (error: unknown) =>
  error instanceof Error ? error.message : String(error);

/**
 * One controller per open viewer. Mirrors the iOS sheet: open, poll status,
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
      const result = await browser.viewer(
        controllerId,
        current.generation,
        pageId,
      );
      if (!liveViewURL(result.url, fixture))
        throw new Error("Impo returned an unsupported browser view.");
      show(result);
      setError(undefined);
      renewal.current =
        Date.now() + (result.refreshAfterSeconds ?? 480) * 1000;
    },
    [browser, controllerId, fixture, show],
  );

  useEffect(() => {
    if (!isOpen) return;
    const abort = new AbortController();
    const { signal } = abort;
    setError(undefined);
    (async () => {
      apply(await browser.control("open", controllerId));
      let reopenAfterCleanup = statusRef.current?.status === "closing";
      let heartbeat = 0;
      while (!signal.aborted) {
        const before = revision.current;
        const next = await browser.status(signal);
        if (signal.aborted) return;
        if (before !== revision.current) continue;
        apply(next);
        if (next.status === "closing") show(undefined);
        if (next.status === "idle") {
          if (reopenAfterCleanup) {
            reopenAfterCleanup = false;
            apply(await browser.control("open", controllerId));
            continue;
          }
          show(undefined);
          setError(
            "Your browser session ended. Reopen it to continue with your saved profile.",
          );
        }
        if (next.status === "failed")
          setError(next.error || "Could not open your browser.");
        if (next.status === "ready") {
          if (next.controllerId !== controllerId) {
            show(undefined);
            setError("This browser is open on another screen.");
            return;
          }
          if (
            viewerRef.current?.generation !== next.generation ||
            Date.now() >= renewal.current
          )
            await refreshViewer();
        }
        if (
          Date.now() - heartbeat > 25_000 &&
          next.controllerId === controllerId &&
          (next.status === "starting" || next.status === "ready")
        ) {
          await browser.control("heartbeat", controllerId);
          heartbeat = Date.now();
        }
        await sleep(2000, signal);
      }
    })().catch((e) => {
      if (!signal.aborted) setError(message(e));
    });
    return () => {
      abort.abort();
      show(undefined);
      // Human sessions close; an agent session may continue without this viewer.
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
  const canControl = browserHumanControl(status) && !!viewer && !busy;
  const input = useCallback(
    async (command: BrowserCommand) => {
      const current = statusRef.current,
        pageId = viewerRef.current?.pageId;
      if (
        busyRef.current ||
        !browserHumanControl(current) ||
        !current?.generation ||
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
    control,
    input,
    refreshViewer: (pageId?: string) =>
      refreshViewer(pageId).catch((e) => setError(message(e))),
  };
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
  const browser = useBrowserController(isOpen, run);
  const { status, viewer, error, busy, canControl } = browser;
  const human = browserHumanControl(status);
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
      if (event.origin === origin && event.data === "browserbase-disconnected")
        browser.setError("Connection lost. Refresh the connection to continue.");
    };
    window.addEventListener("message", listen);
    return () => window.removeEventListener("message", listen);
  }, [viewer, browser.setError]);

  const page = viewer?.pages?.find((p) => p.id === viewer.pageId);
  const ready = status?.status === "ready";
  const src = viewer && liveViewURL(viewer.url, fixture);
  const title = human
    ? "You're in control"
    : status?.title || "Your browser";
  const subtitle = ready
    ? hostLabel(page?.url) || "Your browser"
    : "Connecting…";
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
              label: "Browser options",
              isIconOnly: true,
              icon: <Ellipsis />,
              variant: "ghost",
            }}
            hasChevron={false}
            items={[
              {
                label: "Go to website",
                icon: <Globe />,
                isDisabled: !canControl,
                onClick: () => setAddress(""),
              },
              {
                label: "Refresh connection",
                icon: <RefreshCw />,
                isDisabled: !ready,
                onClick: () => void browser.refreshViewer(),
              },
              ...(viewer?.pages?.length
                ? [
                    {
                      type: "section" as const,
                      title: "Tabs",
                      items: viewer.pages.map((p) => ({
                        id: p.id,
                        label: p.title || "Browser tab",
                        description: hostLabel(p.url),
                        onClick: () => void browser.refreshViewer(p.id),
                      })),
                    },
                  ]
                : []),
              { type: "divider" as const },
              {
                label: "Clear browser data",
                icon: <Trash2 />,
                variant: "destructive",
                onClick: () => setConfirmReset(true),
              },
            ]}
          />
        }
        endContent={
          <Button
            label={human ? "Done using browser" : "Close browser"}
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
              label="Go to website"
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
              label="Go"
              variant="primary"
              isDisabled={!address.trim() || !canControl}
              onClick={() =>
                void browser
                  .input({ type: "navigate", url: addressURL(address) })
                  .then((ok) => ok && setAddress(undefined))
              }
            />
            <Button label="Cancel" onClick={() => setAddress(undefined)} />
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
            <p>Clear saved cookies and website logins?</p>
            <Button label="Cancel" onClick={() => setConfirmReset(false)} />
            <Button
              label="Clear browser data"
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
              key={src}
              className="browser-live-view"
              title="Your browser"
              src={src}
              sandbox="allow-same-origin allow-scripts"
              allow="clipboard-read; clipboard-write"
              referrerPolicy="no-referrer"
              tabIndex={human ? 0 : -1}
              data-testid="browser-viewer"
            />
          ) : error ? (
            <Globe className="browser-placeholder" aria-hidden />
          ) : (
            <Loading label="Opening your browser…" />
          )}
        </VStack>
        {error && (
          <ErrorNotice error={error} retry={() => setRun((r) => r + 1)} />
        )}
        {keyboard && human && (
          <VStack gap={2} className="browser-keyboard">
            <HStack gap={2} vAlign="end">
              <Button
                label={secure ? "Password input on" : "Password input off"}
                isIconOnly
                icon={secure ? <Lock /> : <LockOpen />}
                variant="ghost"
                onClick={() => setSecure(!secure)}
              />
              <TextInput
                label="Type in the selected field"
                isLabelHidden
                placeholder="Type in the selected field"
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
                label="Send text"
                isIconOnly
                icon={<ArrowUp />}
                variant="primary"
                isDisabled={!text || !canControl}
                onClick={() => void sendText()}
              />
            </HStack>
            <HStack gap={1} hAlign="end">
              {(["Tab", "Backspace", "Enter"] as const).map((key) => (
                <Button
                  key={key}
                  label={key}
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
              label="Stop current action"
              icon={<Square />}
              isDisabled={busy}
              onClick={() => void browser.control("stop")}
              data-testid="browser-stop"
            />
          ) : (
            <Button
              label="Back"
              isIconOnly
              icon={<ChevronLeft />}
              isDisabled={!canControl}
              onClick={() => void browser.input({ type: "back" })}
            />
          )}
          {human ? (
            <Button
              label={keyboard ? "Hide text input" : "Type text"}
              icon={<Keyboard />}
              onClick={() => setKeyboard(!keyboard)}
              aria-pressed={keyboard}
              data-testid="browser-keyboard"
            />
          ) : (
            <Button
              label="Take control"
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

function BrowserCardView({ card }: { card: BrowserCard }) {
  const { api } = useSession();
  const launch = useBrowserLauncher();
  const [preview, setPreview] = useState<string>();
  useEffect(() => {
    const abort = new AbortController();
    const browser = browserApi(api);
    (async () => {
      while (!abort.signal.aborted) {
        if (document.visibilityState === "visible") {
          const result = await browser
            .preview(abort.signal)
            .catch(() => undefined);
          if (result?.image && !abort.signal.aborted)
            setPreview(`data:image/jpeg;base64,${result.image}`);
        }
        await sleep(12_000, abort.signal);
      }
    })().catch(() => {});
    return () => abort.abort();
  }, [api]);
  return (
    <VStack className="browser-card" gap={3} data-testid="browser-card">
      <HStack gap={3} vAlign="center">
        <HStack
          className="browser-card-icon"
          hAlign="center"
          vAlign="center"
          aria-hidden
        >
          <Globe />
        </HStack>
        <VStack gap={1}>
          <h3>Browser</h3>
          <p className="generated-summary">{card.title}</p>
        </VStack>
      </HStack>
      {preview && (
        <img className="browser-card-preview" src={preview} alt="" />
      )}
      {launch && (
        <Button
          label="Open browser"
          width="100%"
          onClick={launch}
          data-testid="browser-card-open"
        />
      )}
    </VStack>
  );
}
export function BrowserCards({ cards }: { cards: BrowserCard[] }) {
  return cards.map((card) => (
    <BrowserCardView key={card.browserId} card={card} />
  ));
}
