import { t } from "./i18n/runtime";
import { webCapture, type CaptureFactory } from "@nomoat/voice-input/client";
import type { VoiceNotice, VoiceStrings } from "@nomoat/voice-input/react";
import { stopReading } from "./read-aloud";

export const composerVoiceStrings: VoiceStrings = {
  get holdHint() { return t("composerHold.releaseSend"); },
  get keyHint() { return t("voiceInput.holdSpaceSpeakPressSlash", { space: "{space}", slash: "{slash}" }); },
  unfinished: (minutes) => t("voiceInput.unfinished", { minutes }),
  get voiceInput() { return t("voiceInput.voiceInput"); },
  get buttonHint() { return t("chat.holdTalk"); },
  get stop() { return t("voiceInput.stop"); },
  get listening() { return t("voiceInput.listening"); },
  get connecting() { return t("voiceInput.connecting"); },
  get offline() { return t("voiceInput.offline"); },
  get paused() { return t("voiceInput.paused"); },
  get finishing() { return t("voiceInput.finishing"); },
  get tidying() { return t("voiceInput.tidying"); },
  get releaseToCancel() { return t("composerHold.releaseCancel"); },
  get tapHint() { return t("composerHold.releaseSend"); },
  get done() { return t("voiceInput.done"); },
  get cancel() { return t("settings.cancel"); },
  get close() { return t("echoNotes.close"); },
  get latest() { return t("voiceInput.latest"); },
  get stillListening() { return t("voiceInput.stillListening"); },
  get minuteLeft() { return t("voiceInput.minuteLeft"); },
  get stoppedAtLimit() { return t("voiceInput.stoppedAtLimit"); },
  get stoppedBySilence() { return t("voiceInput.stoppedBySilence"); },
  get savedOffline() { return t("voiceInput.savedOffline"); },
  get microphoneDenied() { return t("voiceInput.microphoneDenied"); },
  get signInAgain() { return t("voiceInput.signInAgain"); },
  get rejected() { return t("voiceInput.rejected"); },
  get emptyResult() { return t("chat.didnTCatchThatHold"); },
  get restore() { return t("voiceInput.restore"); },
  get insert() { return t("voiceInput.insert"); },
  get discard() { return t("voiceInput.discard"); },
  get showOriginal() { return t("voiceInput.showOriginal"); },
  get showTidied() { return t("voiceInput.showTidied"); },
  get spaceKey() { return t("voiceInput.space"); },
};

export function voiceNoticeText(notice: VoiceNotice): string {
  switch (notice) {
    case "empty": return composerVoiceStrings.emptyResult;
    case "microphone": return composerVoiceStrings.microphoneDenied;
    case "unauthorized": return composerVoiceStrings.signInAgain;
    case "rejected": return composerVoiceStrings.rejected;
    case "limit": return composerVoiceStrings.stoppedAtLimit;
    case "silence": return composerVoiceStrings.stoppedBySilence;
    case "pending": return composerVoiceStrings.savedOffline;
  }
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
    return new VoiceInputError("denied", t("voiceInput.microphoneAccessBlocked"));
  if (
    name === "NotFoundError" ||
    name === "DevicesNotFoundError" ||
    name === "OverconstrainedError"
  )
    return new VoiceInputError("no-device", t("voiceInput.noMicrophoneWasFound"));
  if (
    name === "NotReadableError" ||
    name === "TrackStartError" ||
    name === "AbortError"
  )
    return new VoiceInputError("busy", t("voiceInput.microphoneCouldNotStart"));
  if (name === "NotSupportedError")
    return new VoiceInputError(
      "unsupported",
      t("voiceInput.voiceInputUnavailableHere"),
    );
  return new VoiceInputError("capture", t("voiceInput.voiceRecordingStoppedUnexpectedly"));
}

export function voiceRecoveryDescription(
  error: VoiceInputError,
  desktop: boolean,
  restricted = false,
): string {
  switch (error.kind) {
    case "denied":
      if (restricted)
        return t("voiceInput.microphoneAccessRestrictedThisMac");
      return desktop
        ? t("voiceInput.systemSettingsPrivacySecurityMicrophone")
        : t("voiceInput.allowMicrophoneThisSiteYour");
    case "no-device":
      return t("voiceInput.connectOrSelectMicrophoneYour");
    case "busy":
      return t("voiceInput.checkThatYourMicrophoneConnected");
    case "unsupported":
      return t("voiceInput.useCurrentBrowserOverHttps");
    case "timeout":
      return t("voiceInput.microphonePermissionRequestStillUnanswered");
    case "empty":
      return t("voiceInput.noSpeechWasCapturedTry");
    case "too-large":
      return t("voiceInput.voiceClipTooLargeTry");
    case "transcription":
      return t("voiceInput.voiceClipCouldNotBe");
    case "capture":
      return t("voiceInput.checkYourMicrophoneTryRecording");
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

export function voiceStreamAddress(base: string, owner: string | undefined, href: string): string {
  const url = new URL(`${base}/voice/stream`, href);
  url.protocol = url.protocol === "https:" ? "wss:" : "ws:";
  if (owner) url.searchParams.set("owner", owner);
  return url.toString();
}
