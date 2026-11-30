import test from "node:test";
import assert from "node:assert/strict";
import type { CaptureSink } from "@nomoat/voice-input/client";
import { englishVoiceStrings, voiceKeyHintText } from "@nomoat/voice-input/react";
import {
  classifyVoiceError,
  composerPanelStrings,
  composerVoiceStrings,
  impoVoiceCapture,
  VoiceInputError,
  voiceRecoveryDescription,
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

test("the hold footer says send in voice mode and insert in text mode", () => {
  assert.equal(composerPanelStrings({ mode: "voice", keys: false }).holdHint, "Release to send · Slide up to cancel");
  assert.equal(composerPanelStrings({ mode: "voice", keys: true }).holdHint, "Release to send · Slide up to cancel");
  assert.equal(composerPanelStrings({ mode: "text", keys: false }).holdHint, "Release to insert · Slide up to cancel");
  assert.equal(composerPanelStrings({ mode: "text", keys: true }).holdHint, englishVoiceStrings.holdHint);
  assert.equal(composerPanelStrings({ mode: "text", keys: true }).releaseToCancel, "Release to cancel");
});

test("hands-free names the way it started: the bar, or Space", () => {
  assert.equal(composerPanelStrings({ mode: "voice", keys: false }).tapHint, "Tap the bar again or Done when you finish");
  assert.equal(composerPanelStrings({ mode: "voice", keys: true }).tapHint, "Press Space again or tap Done when you finish");
  assert.equal(composerPanelStrings({ mode: "text", keys: true }).tapHint, "Press Space again or tap Done when you finish");
  assert.deepEqual(composerPanelStrings({ mode: "voice", keys: false }), composerVoiceStrings);
});
