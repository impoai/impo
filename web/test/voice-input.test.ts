import test from "node:test";
import assert from "node:assert/strict";
import type { CaptureSink } from "@nomoat/voice-input/client";
import { voiceKeyHintText } from "@nomoat/voice-input/react";
import {
  classifyVoiceError,
  composerVoiceStrings,
  impoVoiceCapture,
  VoiceInputError,
  voiceNoticeText,
  voiceRecoveryDescription,
  voiceStreamAddress,
} from "../src/voice-input.ts";

const sink: CaptureSink = { samples() {}, interrupted() {}, resumed() {} };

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

test("the microphone capture reports a classified error and still fails the session", async () => {
  const errors: VoiceInputError[] = [];
  const capture = impoVoiceCapture((error) => errors.push(error), async () => {
    throw new DOMException("Permission denied", "NotAllowedError");
  });
  await assert.rejects(capture(sink));
  assert.deepEqual(errors.map((e) => e.kind), ["denied"]);
});

test("the microphone capture passes a started capture through", async () => {
  const errors: VoiceInputError[] = [];
  let stopped = 0;
  const capture = impoVoiceCapture((error) => errors.push(error), async () => ({ stop: () => void stopped++ }));
  const started = await capture(sink);
  started.stop();
  assert.equal(stopped, 1);
  assert.deepEqual(errors, []);
});

test("the composer's key hint names Space and /", () => {
  assert.equal(voiceKeyHintText(composerVoiceStrings), "Hold Space to speak, press / to type");
  assert.equal(composerVoiceStrings.spaceKey, "Space");
});

test("every notice of the dictation has words", () => {
  for (const notice of ["empty", "microphone", "unauthorized", "rejected", "limit", "silence", "pending"] as const)
    assert.ok(voiceNoticeText(notice).trim(), notice);
});

test("the voice stream names the open Group, as Impo-Owner does for HTTP, and nothing in Personal", () => {
  assert.equal(voiceStreamAddress("/api/v1", undefined, "https://app.impo.ai/chat"), "wss://app.impo.ai/api/v1/voice/stream");
  assert.equal(
    voiceStreamAddress("http://127.0.0.1:8787/api/v1", "7d1f3c52-8a4e-4b6f-9c2d-0e5a6b7c8d9e", "http://localhost:5173/"),
    "ws://127.0.0.1:8787/api/v1/voice/stream?owner=7d1f3c52-8a4e-4b6f-9c2d-0e5a6b7c8d9e",
  );
});
