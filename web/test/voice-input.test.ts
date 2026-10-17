import test from "node:test";
import assert from "node:assert/strict";
import { setTimeout as delay } from "node:timers/promises";
import {
  classifyVoiceError,
  VoiceCapture,
  VoiceInputError,
  voiceRecoveryDescription,
  type VoiceState,
} from "../src/voice-input.ts";

function deferred<T>() {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>((done) => {
    resolve = done;
  });
  return { promise, resolve };
}
function fixture() {
  let stops = 0;
  let streamRequests = 0;
  const stream = {
    getTracks: () => [
      {
        stop() {
          stops++;
        },
      },
    ],
  } as unknown as MediaStream;
  const states: VoiceState[] = [];
  const errors: VoiceInputError[] = [];
  const texts: string[] = [];
  const blobs: Blob[] = [];
  const recorder = {
    state: "inactive",
    mimeType: "audio/webm;codecs=opus",
    stream,
    ondataavailable: null as ((event: { data: Blob }) => void) | null,
    onstop: null as (() => void) | null,
    onerror: null as (() => void) | null,
    stopCalls: 0,
    start() {
      this.state = "recording";
    },
    stop() {
      this.stopCalls++;
      this.state = "inactive";
      queueMicrotask(() => {
        this.ondataavailable?.({
          data: new Blob(["audio"], { type: this.mimeType }),
        });
        this.onstop?.();
      });
    },
  };
  const options = {
    getStream: async () => {
      streamRequests++;
      return stream;
    },
    createRecorder: () => recorder as unknown as MediaRecorder,
    transcribe: async (blob: Blob) => {
      blobs.push(blob);
      return "Spoken words";
    },
    onState: (state: VoiceState) => states.push(state),
    onError: (error: VoiceInputError) => errors.push(error),
    onText: (text: string) => texts.push(text),
  };
  return {
    stream,
    recorder,
    options,
    states,
    errors,
    texts,
    blobs,
    stops: () => stops,
    requests: () => streamRequests,
  };
}

test("capture errors distinguish denied, missing, busy and unsupported microphones", () => {
  for (const [name, kind] of Object.entries({
    NotAllowedError: "denied",
    SecurityError: "denied",
    NotFoundError: "no-device",
    NotReadableError: "busy",
    AbortError: "busy",
    NotSupportedError: "unsupported",
  }))
    assert.equal(
      classifyVoiceError(new DOMException("raw platform text", name)).kind,
      kind,
    );
  const denied = classifyVoiceError(
    new DOMException("Permission denied", "NotAllowedError"),
  );
  assert.match(voiceRecoveryDescription(denied, true), /allow Impo/);
  assert.doesNotMatch(voiceRecoveryDescription(denied, true), /Computer Use/);
  assert.match(voiceRecoveryDescription(denied, false), /site-permission/);
  assert.match(voiceRecoveryDescription(denied, true, true), /administrator/);
});

test("repeated starts and stops create only one capture and one transcript", async () => {
  const f = fixture();
  const pending = deferred<MediaStream>();
  let requests = 0;
  const voice = new VoiceCapture({
    ...f.options,
    getStream: () => {
      requests++;
      return pending.promise;
    },
  });
  const first = voice.start();
  await voice.start();
  assert.equal(requests, 1);
  assert.equal(voice.state, "requesting");
  pending.resolve(f.stream);
  await first;
  voice.stop();
  voice.stop();
  await voice.start();
  await delay(0);
  assert.equal(f.recorder.stopCalls, 1);
  assert.deepEqual(f.texts, ["Spoken words"]);
  assert.equal(f.blobs[0].type, "audio/webm");
  assert.equal(voice.state, "idle");
  assert.ok(f.stops() > 0);
});

test("leaving or cancelling while the permission prompt waits discards and closes the late stream", async () => {
  for (const notify of [false, true]) {
    const f = fixture();
    const pending = deferred<MediaStream>();
    const voice = new VoiceCapture({
      ...f.options,
      getStream: () => pending.promise,
    });
    const start = voice.start();
    voice.cancel(notify);
    const stateCount = f.states.length;
    pending.resolve(f.stream);
    await start;
    assert.equal(f.stops(), 1);
    assert.equal(f.recorder.state, "inactive");
    assert.equal(f.states.length, stateCount);
    assert.deepEqual(f.texts, []);
  }
});

test("recorder construction and start failures release an acquired microphone", async () => {
  for (const stage of ["construct", "start"]) {
    const f = fixture();
    if (stage === "start")
      f.recorder.start = () => {
        throw new DOMException("cannot start", "NotReadableError");
      };
    const voice = new VoiceCapture({
      ...f.options,
      createRecorder: () => {
        if (stage === "construct")
          throw new DOMException("bad format", "NotSupportedError");
        return f.recorder as unknown as MediaRecorder;
      },
    });
    await voice.start();
    assert.equal(f.stops(), 1);
    assert.equal(voice.state, "idle");
    assert.equal(
      f.errors[0].kind,
      stage === "construct" ? "unsupported" : "busy",
    );
    assert.deepEqual(f.texts, []);
  }
});

test("recorder failure discards partial audio instead of transcribing it", async () => {
  const f = fixture();
  const voice = new VoiceCapture(f.options);
  await voice.start();
  f.recorder.onerror?.();
  await delay(0);
  assert.equal(voice.state, "idle");
  assert.equal(f.errors[0].kind, "capture");
  assert.deepEqual(f.blobs, []);
  assert.ok(f.stops() > 0);
});

test("late transcription cannot append into another conversation after disposal", async () => {
  const f = fixture();
  const result = deferred<string>();
  const voice = new VoiceCapture({
    ...f.options,
    transcribe: () => result.promise,
  });
  await voice.start();
  voice.stop();
  await delay(0);
  voice.cancel(false);
  const states = f.states.length;
  result.resolve("Wrong conversation");
  await delay(0);
  assert.deepEqual(f.texts, []);
  assert.equal(f.states.length, states);
});

test("unanswered permission prompts time out and cannot start a late recording", async () => {
  const f = fixture();
  const pending = deferred<MediaStream>();
  const voice = new VoiceCapture({
    ...f.options,
    getStream: () => pending.promise,
    requestTimeoutMs: 5,
  });
  const start = voice.start();
  await delay(15);
  assert.equal(f.errors[0].kind, "timeout");
  assert.equal(voice.state, "idle");
  pending.resolve(f.stream);
  await start;
  assert.equal(f.stops(), 1);
  assert.equal(f.recorder.state, "inactive");
});

test("transcription failure leaves capture reusable without publishing a transcript", async () => {
  const f = fixture();
  const voice = new VoiceCapture({
    ...f.options,
    transcribe: async () => {
      throw new Error("offline");
    },
  });
  await voice.start();
  voice.stop();
  await delay(0);
  assert.equal(voice.state, "idle");
  assert.equal(f.errors[0].kind, "transcription");
  assert.deepEqual(f.texts, []);
  await voice.start();
  assert.equal(f.requests(), 2);
  voice.cancel(false);
});

test("a stalled transcription is aborted and cannot lock or overwrite the draft", async () => {
  const f = fixture();
  const result = deferred<string>();
  let requestSignal: AbortSignal | undefined;
  const voice = new VoiceCapture({
    ...f.options,
    transcriptionTimeoutMs: 5,
    transcribe: (_blob, signal) => {
      requestSignal = signal;
      return result.promise;
    },
  });
  await voice.start();
  voice.stop();
  await delay(20);
  assert.equal(requestSignal?.aborted, true);
  assert.equal(voice.state, "idle");
  assert.equal(f.errors[0].message, "Voice transcription timed out");
  result.resolve("Too late");
  await delay(0);
  assert.deepEqual(f.texts, []);
  await voice.start();
  assert.equal(voice.state, "recording");
  voice.cancel(false);
});
