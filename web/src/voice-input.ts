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
type Options = {
  getStream(): Promise<MediaStream>;
  createRecorder(stream: MediaStream): MediaRecorder;
  transcribe(blob: Blob, signal: AbortSignal): Promise<string>;
  onState(state: VoiceState): void;
  onError(error: VoiceInputError): void;
  onText(text: string): void;
  requestTimeoutMs?: number;
  maxDurationMs?: number;
  transcriptionTimeoutMs?: number;
};
type Capture = {
  controller: AbortController;
  stream?: MediaStream;
  recorder?: MediaRecorder;
  timer?: ReturnType<typeof setTimeout>;
};

/** One explicit gesture owns capture through transcription. Late results are discarded. */
export class VoiceCapture {
  state: VoiceState = "idle";
  private current?: Capture;
  constructor(private readonly options: Options) {}

  private stateChanged(state: VoiceState) {
    this.state = state;
    this.options.onState(state);
  }
  private release(capture: Capture) {
    clearTimeout(capture.timer);
    const recorder = capture.recorder;
    if (recorder) {
      recorder.ondataavailable = null;
      recorder.onstop = null;
      recorder.onerror = null;
      if (recorder.state !== "inactive") {
        try {
          recorder.stop();
        } catch {
          /* Tracks still need to be released. */
        }
      }
    }
    capture.stream?.getTracks().forEach((track) => track.stop());
  }
  private fail(capture: Capture, error: unknown) {
    if (this.current !== capture) return;
    this.current = undefined;
    capture.controller.abort();
    this.release(capture);
    this.stateChanged("idle");
    this.options.onError(classifyVoiceError(error));
  }
  cancel(notify = true) {
    const capture = this.current;
    this.current = undefined;
    if (capture) {
      capture.controller.abort();
      this.release(capture);
    }
    if (notify) this.stateChanged("idle");
    else this.state = "idle";
  }
  stop() {
    const capture = this.current;
    if (!capture?.recorder || this.state !== "recording") return;
    // Lock immediately, before MediaRecorder dispatches its asynchronous stop event.
    this.stateChanged("transcribing");
    try {
      capture.recorder.stop();
    } catch (error) {
      this.fail(capture, error);
    }
  }
  async start() {
    if (this.current) return;
    const capture: Capture = { controller: new AbortController() };
    this.current = capture;
    this.stateChanged("requesting");
    capture.timer = setTimeout(
      () =>
        this.fail(
          capture,
          new VoiceInputError("timeout", "Microphone request timed out"),
        ),
      this.options.requestTimeoutMs ?? 30_000,
    );
    try {
      const stream = await this.options.getStream();
      if (this.current !== capture) {
        stream.getTracks().forEach((track) => track.stop());
        return;
      }
      clearTimeout(capture.timer);
      capture.stream = stream;
      const recorder = this.options.createRecorder(stream);
      capture.recorder = recorder;
      const parts: Blob[] = [];
      let size = 0;
      recorder.ondataavailable = (event) => {
        if (this.current !== capture) return;
        parts.push(event.data);
        size += event.data.size;
        if (size > 1_800_000) this.stop();
      };
      recorder.onerror = () =>
        this.fail(
          capture,
          new VoiceInputError(
            "capture",
            "Voice recording stopped unexpectedly",
          ),
        );
      recorder.onstop = () => {
        if (this.current !== capture) return;
        this.release(capture);
        this.stateChanged("transcribing");
        // Chromium may add codecs to mimeType; the API accepts the base audio MIME.
        const mime = (
          recorder.mimeType ||
          parts[0]?.type ||
          "audio/webm"
        ).split(";")[0];
        const blob = new Blob(parts, { type: mime });
        void this.finish(capture, blob);
      };
      recorder.start(1000);
      this.stateChanged("recording");
      capture.timer = setTimeout(
        () => this.stop(),
        this.options.maxDurationMs ?? 120_000,
      );
    } catch (error) {
      this.fail(capture, error);
    }
  }
  private async finish(capture: Capture, blob: Blob) {
    try {
      if (!blob.size)
        throw new VoiceInputError("empty", "No speech was captured");
      if (blob.size > 2_097_152)
        throw new VoiceInputError("too-large", "Voice clip is too large");
      capture.timer = setTimeout(
        () =>
          this.fail(
            capture,
            new VoiceInputError(
              "transcription",
              "Voice transcription timed out",
            ),
          ),
        this.options.transcriptionTimeoutMs ?? 60_000,
      );
      const text = await this.options.transcribe(
        blob,
        capture.controller.signal,
      );
      if (this.current !== capture) return;
      if (!text.trim())
        throw new VoiceInputError("empty", "No speech was captured");
      this.options.onText(text);
      clearTimeout(capture.timer);
      this.current = undefined;
      this.stateChanged("idle");
    } catch (error) {
      this.fail(
        capture,
        error instanceof VoiceInputError
          ? error
          : new VoiceInputError(
              "transcription",
              "Couldn’t transcribe this recording",
            ),
      );
    }
  }
}
