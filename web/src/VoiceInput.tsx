import { t } from "./i18n/runtime";
import { useEffect, useLayoutEffect, useMemo, useRef, useState, useSyncExternalStore, type ReactElement, type RefObject } from "react";
import { Banner } from "@astryxdesign/core/Banner";
import { focusTakesKeys, trackPointerFocus, useKeyboardDevice, useVoiceHotkeys, VoiceKeyHint, VoiceRecovery, defaultVoiceStore, voiceKeysBlockedByDialog, useVoiceInput as useVoiceSession, type VoiceHotkeysOptions } from "@nomoat/voice-input/react";
import { markDiscarded, webCapture, VoiceEndpointError, type VoiceSession } from "@nomoat/voice-input/client";
import type { ImpoClient } from "./api/client";
import { Button, HStack, VStack } from "./ui";
import { handleComposerSlash } from "./composer-shortcut";
import { classifyVoiceError, composerVoiceStrings, impoVoiceCapture, VoiceInputError, voiceNoticeText, voiceRecoveryDescription, voiceStreamAddress, type VoiceState } from "./voice-input";
import { prepareVoiceEncoder } from "./voice-encode";
import { holdIsOpen, VoiceHold, type HoldTarget } from "./voice-hold";
import { VoiceTape } from "./voice-tape";

const strings = composerVoiceStrings;

const PanelButton = ({ onClick, primary, disabled, children }: { onClick: () => void; primary: boolean; disabled?: boolean; children: string }): ReactElement => (
  <Button label={children} size="sm" variant={primary ? "primary" : "secondary"} isDisabled={disabled} onClick={onClick} />
);

export function voiceStreamURL(api: ImpoClient): string {
  return voiceStreamAddress(api.base, api.owner, location.href);
}

async function voiceTicket(api: ImpoClient) {
  const token = await api.desktopToken();
  if (!token) throw new VoiceEndpointError("unauthorized");
  return token;
}

const forgetDictation = (dictation: VoiceSession) =>
  void dictation.flushed().then(() => markDiscarded(defaultVoiceStore(), dictation.id)).catch(() => {});

const deviceLanguages = () => [...new Set(navigator.languages?.length ? navigator.languages : [navigator.language || "en-US"])].slice(0, 4);

export function useVoiceInput(api: ImpoClient, scope: string, handlers: { onInsert(text: string): void; onNotice(text: string): void }) {
  const [error, setError] = useState<VoiceInputError>();
  const [permissionReady, setPermissionReady] = useState(false);
  const deliver = useRef(handlers);
  deliver.current = handlers;
  const tape = useMemo(() => new VoiceTape(), []);
  const capture = useMemo(() => impoVoiceCapture((e) => setError(e), tape.wrap(webCapture())), [tape]);
  const hold = useRef<VoiceHold>(undefined);
  const session = useVoiceSession({
    url: voiceStreamURL(api),
    token: () => voiceTicket(api),
    // One socket stays signed in as this account, so a press starts listening at once.
    standbyAccount: api.account,
    languages: deviceLanguages(),
    target: scope,
    surface: "composer",
    capture,
    onText: (text, info) => {
      if (!hold.current?.delivered(text, !!info.stoppedBy)) deliver.current.onInsert(text);
    },
  });
  const live = useRef(session);
  live.current = session;
  hold.current ??= new VoiceHold({
    begin() {
      if (live.current.session.current) live.current.cancel();
      live.current.begin("hold");
    },
    finish: (stoppedBy) => live.current.session.current?.finish(stoppedBy),
    cancel: () => live.current.cancel(),
    discard() {
      const dictation = live.current.session.current;
      live.current.cancel();
      if (dictation) forgetDictation(dictation);
    },
    setAside() {
      const dictation = live.current.session.current;
      if (!dictation) return () => {};
      dictation.abandon();
      live.current.close();
      return () => forgetDictation(dictation);
    },
    heard() {
      const state = live.current.session.current?.state;
      return state ? state.committed + state.interim : "";
    },
  }, tape);
  const voice = hold.current;
  useEffect(() => {
    const leave = () => voice.leave();
    window.addEventListener("pagehide", leave);
    return () => window.removeEventListener("pagehide", leave);
  }, [voice]);
  const stage = useSyncExternalStore(voice.subscribe, voice.stage);
  const { notice } = session.view;
  const phase = session.view.state?.phase;
  const state: VoiceState = !session.view.open || !phase ? "idle"
    : phase === "starting" ? "requesting"
    : phase === "recording" || phase === "paused" ? "recording"
    : phase === "finishing" || session.view.tidying ? "transcribing"
    : "idle";
  useEffect(() => {
    voice.onNotice = (kind) => { if (kind !== "microphone") deliver.current.onNotice(voiceNoticeText(kind)); };
    tape.onLateMicrophone = () => setPermissionReady(true);
    if (live.current.view.open && !live.current.session.current) live.current.close();
  }, [voice, tape]);
  useEffect(() => { if (notice) voice.problem(notice); }, [notice, voice]);
  useEffect(() => {
    if (error && notice === "microphone") session.close();
  }, [error, notice]);
  useLayoutEffect(() => () => voice.leave(), [voice]);
  return {
    state,
    stage,
    holdOpen: holdIsOpen(stage),
    hold: voice,
    error,
    permissionReady,
    start(target: HoldTarget, center?: number) {
      if (!voice.begin(target, center)) return false;
      setError(undefined);
      setPermissionReady(false);
      if (target.voice) void prepareVoiceEncoder().catch(() => {});
      return true;
    },
    cancel() {
      voice.leave();
      live.current.cancel();
    },
    async retry() {
      setError(undefined);
      setPermissionReady(false);
      try {
        if (!navigator.mediaDevices?.getUserMedia)
          throw new VoiceInputError("unsupported", t("voiceInput.voiceInputUnavailableHere"));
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

export function useComposerVoiceKeys({ focus, slashEnabled, ...options }: Omit<VoiceHotkeysOptions, "focus"> & {
  focus: () => boolean;
  slashEnabled: boolean;
}) {
  useVoiceHotkeys(options);
  const { scope } = options;
  const slash = useRef({ focus, enabled: slashEnabled });
  slash.current = { focus, enabled: slashEnabled };
  useEffect(() => {
    const keyDown = (event: KeyboardEvent) => {
      if (!slash.current.enabled) return;
      handleComposerSlash(event, () => {
        const composer = scope?.current;
        return {
          available: !!composer?.isConnected && composer.getClientRects().length > 0 && !composer.closest("[inert]"),
          focusTaken: focusTakesKeys(document.activeElement),
          dialogOpen: voiceKeysBlockedByDialog(),
        };
      }, slash.current.focus);
    };
    window.addEventListener("keydown", keyDown);
    return () => window.removeEventListener("keydown", keyDown);
  }, [scope]);
  const keyboard = useKeyboardDevice();
  const { focusFree, dialogFree } = useKeysFree(options.scope, options.enabled);
  return { keyboard, focusFree, dialogFree };
}

export function ComposerKeyHint() {
  return <VoiceKeyHint strings={strings} className="composer-key-hint" keyClassName="composer-key" />;
}

export function VoiceRecoveryNotice({ api, scope, onInsert }: { api: ImpoClient; scope: string; onInsert(text: string): void }) {
  return (
    <VoiceRecovery
      target={scope}
      url={voiceStreamURL(api)}
      token={() => voiceTicket(api)}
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
      title={restricted ? t("voiceInput.microphoneAccessRestricted") : error.message}
      description={voiceRecoveryDescription(error, !!bridge, restricted)}
      collapsible={false}
    >
      {(canOpenSettings || canRetry || settingsFailed) && (
        <VStack gap={2}>
          <HStack gap={2} wrap="wrap">
            {canOpenSettings && (
              <Button
                label={t("voiceInput.openSettings")}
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
                label={t("voiceInput.tryMicrophoneAgain")}
                variant="secondary"
                isDisabled={disabled || opening}
                onClick={onRetry}
              />
            )}
          </HStack>
          {settingsFailed && (
            <p role="alert">
              {t("voiceInput.couldnTOpenSystemSettings")}
            </p>
          )}
        </VStack>
      )}
    </Banner>
  );
}
