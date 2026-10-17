import { useEffect, useRef, useState } from "react";
import { Banner } from "@astryxdesign/core/Banner";
import type { ImpoClient } from "./api/client";
import { Button, HStack, VStack } from "./ui";
import {
  VoiceCapture,
  VoiceInputError,
  voiceRecoveryDescription,
  type VoiceState,
} from "./voice-input";

export function useVoiceInput(
  api: ImpoClient,
  scope: string,
  onText: (text: string) => void,
) {
  const capture = useRef<VoiceCapture | null>(null);
  const [state, setState] = useState<VoiceState>("idle");
  const [error, setError] = useState<VoiceInputError>();
  const [permissionReady, setPermissionReady] = useState(false);
  useEffect(() => {
    setState("idle");
    setError(undefined);
    setPermissionReady(false);
    const voice = new VoiceCapture({
      async getStream() {
        if (!navigator.mediaDevices?.getUserMedia || !window.MediaRecorder)
          throw new VoiceInputError(
            "unsupported",
            "Voice input is unavailable here",
          );
        return navigator.mediaDevices.getUserMedia({ audio: true });
      },
      createRecorder(stream) {
        const mime = ["audio/webm", "audio/mp4", "audio/ogg"].find((type) =>
          MediaRecorder.isTypeSupported(type),
        );
        if (!mime)
          throw new VoiceInputError(
            "unsupported",
            "Voice input is unavailable here",
          );
        return new MediaRecorder(stream, {
          mimeType: mime,
          audioBitsPerSecond: 64000,
        });
      },
      async transcribe(blob, signal) {
        const bytes = new Uint8Array(await blob.arrayBuffer());
        signal.throwIfAborted();
        let binary = "";
        for (const byte of bytes) binary += String.fromCharCode(byte);
        const response = await api.response("/voice/transcriptions", {
          method: "POST",
          body: JSON.stringify({ audio: btoa(binary), mimeType: blob.type }),
          signal,
        });
        const result = (await response.json()) as { text: string };
        return result.text;
      },
      onState: setState,
      onError: setError,
      onText,
    });
    capture.current = voice;
    return () => {
      voice.cancel(false);
      if (capture.current === voice) capture.current = null;
    };
  }, [api, scope, onText]);
  useEffect(() => {
    if (state !== "requesting") return;
    const cancel = (event: KeyboardEvent) => {
      if (event.key === "Escape" && !event.defaultPrevented)
        capture.current?.cancel();
    };
    window.addEventListener("keydown", cancel);
    return () => window.removeEventListener("keydown", cancel);
  }, [state]);
  return {
    state,
    error,
    permissionReady,
    toggle() {
      const voice = capture.current;
      if (!voice) return;
      if (voice.state === "recording") voice.stop();
      else if (voice.state === "idle") {
        setError(undefined);
        setPermissionReady(false);
        void voice.start();
      }
    },
    cancel() {
      capture.current?.cancel();
    },
    permissionRestored() {
      setError(undefined);
      setPermissionReady(true);
    },
  };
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
