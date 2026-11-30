import { useEffect, useLayoutEffect, useMemo, useRef, useState, type ReactElement, type RefObject } from "react";
import { Banner } from "@astryxdesign/core/Banner";
import { focusTakesKeys, trackPointerFocus, useKeyboardDevice, useVoiceHotkeys, VoiceKeyHint, VoicePanelPortal, VoiceRecovery, voiceKeysBlockedByDialog, useVoiceInput as useVoiceSession, type VoiceHotkeysOptions } from "@nomoat/voice-input/react";
import type { ImpoClient } from "./api/client";
import { Button, HStack, VStack } from "./ui";
import { voiceTextGoes, type InputMode } from "./composer-hold";
import { classifyVoiceError, composerPanelStrings, composerVoiceStrings, impoVoiceCapture, VoiceInputError, voiceRecoveryDescription, type VoiceStart, type VoiceState } from "./voice-input";

const strings = composerVoiceStrings;

const PanelButton = ({ onClick, primary, disabled, children }: { onClick: () => void; primary: boolean; disabled?: boolean; children: string }): ReactElement => (
  <Button label={children} size="sm" variant={primary ? "primary" : "secondary"} isDisabled={disabled} onClick={onClick} />
);

const HOLD_AFTER_MS = 350;

export function voiceStreamURL(api: ImpoClient): string {
  const url = new URL(`${api.base}/voice/stream`, location.href);
  url.protocol = url.protocol === "https:" ? "wss:" : "ws:";
  return url.toString();
}

const deviceLanguages = () => [...new Set(navigator.languages?.length ? navigator.languages : [navigator.language || "en-US"])].slice(0, 4);

export function useVoiceInput(api: ImpoClient, scope: string, handlers: { onSend(text: string): void; onInsert(text: string): void }) {
  const [error, setError] = useState<VoiceInputError>();
  const [permissionReady, setPermissionReady] = useState(false);
  const [started, setStarted] = useState<VoiceStart>({ mode: "voice", keys: false });
  const startMode = useRef<InputMode>("voice");
  const deliver = useRef(handlers);
  deliver.current = handlers;
  const holdTimer = useRef<ReturnType<typeof setTimeout>>(undefined);
  const capture = useMemo(() => impoVoiceCapture((e) => setError(e)), []);
  const session = useVoiceSession({
    url: voiceStreamURL(api),
    token: async () => (await api.desktopToken().catch(() => null)) ?? undefined,
    // One socket stays signed in as this account, so a press starts listening at once.
    standbyAccount: api.account,
    languages: deviceLanguages(),
    target: scope,
    surface: "composer",
    capture,
    onText: (text, info) => {
      if (voiceTextGoes(info, startMode.current) === "send") deliver.current.onSend(text);
      else deliver.current.onInsert(text);
    },
  });
  const phase = session.view.state?.phase;
  const mode = session.view.state?.mode;
  const state: VoiceState = !session.view.open || !phase ? "idle"
    : phase === "starting" ? "requesting"
    : phase === "recording" || phase === "paused" ? "recording"
    : phase === "finishing" || session.view.tidying ? "transcribing"
    : "idle";
  useEffect(() => {
    if (error && session.view.notice === "microphone") session.close();
  }, [error, session.view.notice]);
  useEffect(() => () => clearTimeout(holdTimer.current), []);
  const setMode = session.setMode;
  return {
    state,
    error,
    permissionReady,
    handsFree: session.active && mode === "handsFree",
    started,
    session,
    start(immediate: boolean, from: VoiceStart) {
      if (session.active) return;
      setError(undefined);
      setPermissionReady(false);
      startMode.current = from.mode;
      setStarted(from);
      session.begin(immediate ? "undecided" : "hold");
      clearTimeout(holdTimer.current);
      if (immediate) holdTimer.current = setTimeout(() => {
        if (session.session.current?.state.mode === "undecided") setMode("hold");
      }, HOLD_AFTER_MS);
    },
    release() {
      clearTimeout(holdTimer.current);
      session.armCancel(false);
      setMode("hold");
      session.finish();
    },
    tap() {
      clearTimeout(holdTimer.current);
      setMode("handsFree");
    },
    interrupt() {
      clearTimeout(holdTimer.current);
      session.armCancel(false);
      session.session.current?.finish("interrupted");
    },
    finish() {
      session.finish();
    },
    cancel() {
      clearTimeout(holdTimer.current);
      session.armCancel(false);
      session.cancel();
    },
    armCancel(on: boolean) {
      session.armCancel(on);
    },
    async retry() {
      setError(undefined);
      setPermissionReady(false);
      try {
        if (!navigator.mediaDevices?.getUserMedia)
          throw new VoiceInputError("unsupported", "Voice input is unavailable here");
        const stream = await navigator.mediaDevices.getUserMedia({ audio: true });
        stream.getTracks().forEach((track) => track.stop());
        setPermissionReady(true);
      } catch (cause) {
        setError(classifyVoiceError(cause));
      }
    },
    permissionRestored() {
      setError(undefined);
      setPermissionReady(true);
    },
  };
}

export type ComposerVoice = ReturnType<typeof useVoiceInput>;

const DIALOG_ATTRIBUTES = ["open", "aria-modal", "hidden", "inert", "class", "style"];

function useKeysFree(scope: RefObject<HTMLElement | null> | undefined, watching: boolean) {
  const [state, setState] = useState(() => ({
    focusFree: typeof document === "undefined" || !focusTakesKeys(document.activeElement),
    dialogFree: true,
  }));
  useLayoutEffect(() => trackPointerFocus(), []);
  useLayoutEffect(() => {
    if (!watching) return;
    let frame = 0;
    const read = () => {
      const focusFree = !focusTakesKeys(document.activeElement);
      const dialogFree = !voiceKeysBlockedByDialog(scope?.current);
      setState((current) => (current.focusFree === focusFree && current.dialogFree === dialogFree ? current : { focusFree, dialogFree }));
    };
    const update = () => {
      cancelAnimationFrame(frame);
      frame = requestAnimationFrame(read);
    };
    read();
    const dialogs = new MutationObserver(update);
    dialogs.observe(document.documentElement, { subtree: true, childList: true, attributes: true, attributeFilter: DIALOG_ATTRIBUTES });
    document.addEventListener("focusin", update);
    document.addEventListener("focusout", update);
    return () => {
      cancelAnimationFrame(frame);
      dialogs.disconnect();
      document.removeEventListener("focusin", update);
      document.removeEventListener("focusout", update);
    };
  }, [scope, watching]);
  return state;
}

export function useComposerVoiceKeys(options: VoiceHotkeysOptions) {
  useVoiceHotkeys(options);
  const keyboard = useKeyboardDevice();
  const { focusFree, dialogFree } = useKeysFree(options.scope, options.enabled);
  return { keyboard, focusFree, dialogFree };
}

export function ComposerKeyHint() {
  return <VoiceKeyHint strings={strings} className="composer-key-hint" keyClassName="composer-key" />;
}

export function VoicePanel({ voice, anchor }: { voice: ComposerVoice; anchor: RefObject<HTMLElement | null> }) {
  const panelStrings = useMemo(() => composerPanelStrings(voice.started), [voice.started]);
  return <VoicePanelPortal voice={voice.session} strings={panelStrings} anchor={anchor} Button={PanelButton} />;
}

export function VoiceRecoveryNotice({ api, scope, onInsert }: { api: ImpoClient; scope: string; onInsert(text: string): void }) {
  return (
    <VoiceRecovery
      target={scope}
      url={voiceStreamURL(api)}
      token={async () => (await api.desktopToken().catch(() => null)) ?? undefined}
      strings={strings}
      onText={(text) => onInsert(text)}
      Button={PanelButton}
      className="notice voice-recovery"
    />
  );
}

export function VoiceInputNotice({
  error,
  onRetry,
  onPermissionRestored,
  disabled,
}: {
  error: VoiceInputError;
  onRetry(): void;
  onPermissionRestored(): void;
  disabled: boolean;
}) {
  const bridge = window.impoDesktop;
  const [restricted, setRestricted] = useState(false);
  const [opening, setOpening] = useState(false);
  const openingRef = useRef(false);
  const [settingsFailed, setSettingsFailed] = useState(false);
  const restored = useRef(onPermissionRestored);
  restored.current = onPermissionRestored;
  useEffect(() => {
    if (error.kind !== "denied") return;
    let active = true;
    let checking = false;
    let previous: string | undefined;
    let permission: PermissionStatus | undefined;
    const changed = () => {
      if (!active || !permission) return;
      if (previous && previous !== "granted" && permission.state === "granted")
        restored.current();
      previous = permission.state;
    };
    const check = async () => {
      if (checking || document.hidden) return;
      checking = true;
      try {
        if (bridge?.microphoneStatus) {
          const status = await bridge.microphoneStatus();
          if (!active) return;
          setRestricted(status === "restricted");
          if (previous && previous !== "granted" && status === "granted")
            restored.current();
          previous = status;
        } else if (!bridge && navigator.permissions?.query) {
          const next = await navigator.permissions.query({
            name: "microphone" as PermissionName,
          });
          if (!active) return;
          permission?.removeEventListener("change", changed);
          permission = next;
          changed();
          permission.addEventListener("change", changed);
        }
      } catch {
        // Some browsers do not expose microphone permission status. Explicit retry still works.
      } finally {
        checking = false;
      }
    };
    void check();
    window.addEventListener("focus", check);
    document.addEventListener("visibilitychange", check);
    return () => {
      active = false;
      window.removeEventListener("focus", check);
      document.removeEventListener("visibilitychange", check);
      permission?.removeEventListener("change", changed);
    };
  }, [error, bridge]);
  const canOpenSettings =
    error.kind === "denied" && !!bridge?.openMicrophoneSettings;
  const canRetry = error.kind !== "unsupported" && !restricted;
  return (
    <Banner
      status="warning"
      title={restricted ? "Microphone access is restricted" : error.message}
      description={voiceRecoveryDescription(error, !!bridge, restricted)}
      collapsible={false}
    >
      {(canOpenSettings || canRetry || settingsFailed) && (
        <VStack gap={2}>
          <HStack gap={2} wrap="wrap">
            {canOpenSettings && (
              <Button
                label="Open Settings"
                variant="secondary"
                isLoading={opening}
                onClick={() => {
                  if (openingRef.current) return;
                  openingRef.current = true;
                  setOpening(true);
                  setSettingsFailed(false);
                  void bridge!.openMicrophoneSettings!()
                    .catch(() => setSettingsFailed(true))
                    .finally(() => {
                      openingRef.current = false;
                      setOpening(false);
                    });
                }}
              />
            )}
            {canRetry && (
              <Button
                label="Try microphone again"
                variant="secondary"
                isDisabled={disabled || opening}
                onClick={onRetry}
              />
            )}
          </HStack>
          {settingsFailed && (
            <p role="alert">
              Couldn’t open System Settings. Open it manually, then choose
              Privacy &amp; Security → Microphone and allow Impo.
            </p>
          )}
        </VStack>
      )}
    </Banner>
  );
}
