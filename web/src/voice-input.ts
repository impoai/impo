import { webCapture, type CaptureFactory } from "@nomoat/voice-input/client";
import { englishVoiceStrings, type VoiceStrings } from "@nomoat/voice-input/react";
import { holdHint, type InputMode } from "./composer-hold";
import { stopReading } from "./read-aloud";

export const composerVoiceStrings: VoiceStrings = {
  ...englishVoiceStrings,
  holdHint: holdHint(false, "voice"),
  tapHint: "Tap the bar again or Done when you finish",
  emptyResult: "Didn’t catch that. Hold while you speak, then release.",
  keyHint: "Hold {space} to speak, press {slash} to type",
  spaceKey: "Space",
};

export type VoiceStart = { mode: InputMode; keys: boolean };

export function composerPanelStrings(start: VoiceStart): VoiceStrings {
  return {
    ...composerVoiceStrings,
    holdHint: holdHint(false, start.mode),
    ...(start.keys ? { tapHint: "Press Space again or tap Done when you finish" } : {}),
  };
}

export type VoiceFailure =
  | "denied"
  | "no-device"
  | "busy"
  | "unsupported"
  | "timeout"
  | "capture"
  | "empty"
  | "too-large"
  | "transcription";

export class VoiceInputError extends Error {
  constructor(
    public readonly kind: VoiceFailure,
    message: string,
  ) {
    super(message);
    this.name = "VoiceInputError";
  }
}

export function classifyVoiceError(error: unknown): VoiceInputError {
  if (error instanceof VoiceInputError) return error;
  const name = (error as { name?: string } | null)?.name;
  if (
    name === "NotAllowedError" ||
    name === "PermissionDeniedError" ||
    name === "SecurityError"
  )
    return new VoiceInputError("denied", "Microphone access is blocked");
  if (
    name === "NotFoundError" ||
    name === "DevicesNotFoundError" ||
    name === "OverconstrainedError"
  )
    return new VoiceInputError("no-device", "No microphone was found");
  if (
    name === "NotReadableError" ||
    name === "TrackStartError" ||
    name === "AbortError"
  )
    return new VoiceInputError("busy", "The microphone could not start");
  if (name === "NotSupportedError")
    return new VoiceInputError(
      "unsupported",
      "Voice input is unavailable here",
    );
  return new VoiceInputError("capture", "Voice recording stopped unexpectedly");
}

export function voiceRecoveryDescription(
  error: VoiceInputError,
  desktop: boolean,
  restricted = false,
): string {
  switch (error.kind) {
    case "denied":
      if (restricted)
        return "Microphone access is restricted on this Mac. Check with your device administrator. You can keep typing here.";
      return desktop
        ? "In System Settings → Privacy & Security → Microphone, allow Impo. If macOS asks, quit and reopen Impo. Then try again. Your draft is kept."
        : "Allow the microphone for this site in your browser’s site-permission controls. Also check that your system allows this browser to use the microphone. Then try again. Your draft is kept.";
    case "no-device":
      return "Connect or select a microphone in your system’s sound settings, then try again. You can keep typing here.";
    case "busy":
      return "Check that your microphone is connected. If another app is using it, stop that recording, then try again.";
    case "unsupported":
      return "Use a current browser over HTTPS, or update Impo Desktop. You can type your message instead.";
    case "timeout":
      return "The microphone permission request is still unanswered. Close or answer the prompt, then try again. No recording has started.";
    case "empty":
      return "No speech was captured. Try again and speak before stopping the recording.";
    case "too-large":
      return "The voice clip is too large. Try a shorter message. Your draft is kept.";
    case "transcription":
      return "The voice clip could not be transcribed. Check your connection and try recording again. Your draft is kept.";
    case "capture":
      return "Check your microphone and try recording again. Your draft is kept.";
  }
}

export type VoiceState = "idle" | "requesting" | "recording" | "transcribing";

export function impoVoiceCapture(onError: (error: VoiceInputError) => void, base: CaptureFactory = webCapture()): CaptureFactory {
  return async (sink) => {
    stopReading();
    try {
      return await base(sink);
    } catch (cause) {
      onError(classifyVoiceError(cause));
      throw cause;
    }
  };
}
