import test from "node:test";
import assert from "node:assert/strict";
import type { CaptureSink } from "@nomoat/voice-input/client";
import { holdSecondsLeft, VoiceHold, waveHeights, type HeldRecording, type HoldDictation, type HoldTarget } from "../src/voice-hold.ts";
import { VoiceTape } from "../src/voice-tape.ts";

const second = () => new Int16Array(16_000).fill(1000);

function fixture(t: test.TestContext, target: Partial<Pick<HoldTarget, "voice" | "inserts">> = {}) {
  t.mock.timers.enable({ apis: ["setInterval", "setTimeout", "Date"] });
  const log: string[] = [];
  const recordings: HeldRecording[] = [];
  let sink: CaptureSink | undefined;
  let heard = "";
  let microphones = 0;
  const tape = new VoiceTape();
  const capture = tape.wrap(async (next) => {
    sink = next;
    microphones++;
    return { stop: () => { microphones--; } };
  });
  let dictation: { stop(): void } | undefined;
  const session: HoldDictation = {
    begin: () => void capture({ samples() {}, interrupted() {}, resumed() {} }).then((started) => { dictation = started; }),
    finish: (stoppedBy) => { log.push(`finish${stoppedBy ? `:${stoppedBy}` : ""}`); dictation?.stop(); },
    cancel: () => { log.push("cancel"); dictation?.stop(); },
    discard: () => { log.push("discard"); dictation?.stop(); },
    setAside: () => { log.push("setAside"); dictation?.stop(); return () => { log.push("forget"); }; },
    heard: () => heard,
  };
  const hold = new VoiceHold(session, tape);
  hold.onNotice = (notice) => log.push(`notice:${notice}`);
  const goal: HoldTarget = {
    voice: true, inserts: false, ...target,
    sendVoice: (recording) => { log.push("voice"); recordings.push(recording); },
    keepVoice: (recording) => { log.push("keep"); recordings.push(recording); },
    sendText: (text) => log.push(`text:${text}`),
    place: (text) => log.push(`place:${text}`),
    leaveWords: (text) => log.push(`leave:${text}`),
  };
  return {
    hold, log, recordings, goal,
    microphones: () => microphones,
    hear: (words: string) => { heard = words; },
    loseWords: () => dictation?.stop(),
    interrupt: () => sink!.interrupted(),
    async start(seconds: number) {
      assert.equal(hold.begin(goal), true);
      await new Promise((resolve) => setImmediate(resolve));
      for (let index = 0; index < seconds; index++) sink!.samples(second());
      t.mock.timers.tick(60);
    },
    tick: (ms: number) => t.mock.timers.tick(ms),
  };
}

test("a Group hold sends its own recording and lets go of the microphone", async (t) => {
  const f = fixture(t);
  await f.start(3);
  assert.equal(f.hold.get().levels.length, 1);
  f.hold.release("send");
  assert.deepEqual(f.log, ["setAside", "voice"]);
  assert.equal(f.recordings[0].durationMs, 3000);
  assert.equal(f.recordings[0].samples.length, 48_000);
  assert.equal(f.recordings[0].text, undefined, "the server writes the words down");
  assert.equal(f.hold.stage(), "idle");
  assert.equal(f.microphones(), 0);
});

test("a hold for Impo or Personal sends only words", async (t) => {
  const f = fixture(t, { voice: false });
  await f.start(2);
  f.hold.release("send");
  assert.equal(f.hold.stage(), "finishing");
  assert.equal(f.hold.delivered("Buy milk", false), true);
  assert.deepEqual(f.log, ["finish", "text:Buy milk"]);
  assert.deepEqual(f.recordings, []);
});

test("holding the empty field only inserts the words", async (t) => {
  const f = fixture(t, { voice: false, inserts: true });
  await f.start(2);
  f.hold.release("send");
  f.hold.delivered("Buy milk", false);
  assert.deepEqual(f.log, ["finish", "place:Buy milk"]);
});

test("less than one second says so and sends nothing", async (t) => {
  const f = fixture(t);
  await f.start(0);
  f.hold.release("send");
  assert.equal(f.hold.stage(), "tooShort");
  assert.deepEqual(f.log, ["discard"]);
  f.tick(1000);
  assert.equal(f.hold.stage(), "idle");
});

test("the cancel zone sends nothing", async (t) => {
  const f = fixture(t);
  await f.start(5);
  f.hold.move("cancel");
  f.hold.release();
  assert.deepEqual(f.log, ["discard"]);
  assert.equal(f.microphones(), 0);
});

test("the text zone edits the words, then sends them or the voice with them", async (t) => {
  const f = fixture(t);
  await f.start(4);
  f.hold.release("text");
  f.hold.edit("ignored");
  f.hold.sendWords();
  assert.equal(f.hold.stage(), "editing", "nothing is sent before the words settle");
  f.hold.delivered("See you at 5", false);
  f.hold.edit("See you at 6");
  f.hold.sendWords();
  assert.deepEqual(f.log, ["finish", "text:See you at 6"]);
  await f.start(4);
  f.hold.release("text");
  f.hold.delivered("See you at 5", false);
  f.hold.sendOriginal();
  assert.equal(f.recordings[0].text, "See you at 5");
  assert.equal(f.recordings[0].durationMs, 4000);
});

test("words that broke off are never sent as the transcript of the voice", async (t) => {
  const f = fixture(t);
  f.hear("See you");
  await f.start(4);
  f.hold.release("text");
  f.hold.problem("unauthorized");
  assert.equal(f.hold.get().words, "See you");
  assert.equal(f.log.includes("forget"), false);
  f.hold.sendOriginal();
  assert.equal(f.recordings[0].text, undefined);
  assert.equal(f.log.includes("forget"), false);
  f.recordings[0].forgetWords?.();
  assert.equal(f.log.at(-1), "forget");
});

test("recognition that fails during a Group hold does not end the recording", async (t) => {
  const f = fixture(t);
  await f.start(2);
  f.loseWords();
  f.hold.problem("rejected");
  assert.equal(f.hold.stage(), "holding");
  assert.equal(f.microphones(), 1);
  f.hold.release("send");
  assert.equal(f.recordings[0].durationMs, 2000);
});

test("a lost window keeps the recording once, sends nothing and leaves the field alone", async (t) => {
  const f = fixture(t);
  await f.start(6);
  f.hold.interrupt();
  assert.deepEqual(f.log, ["setAside", "keep"]);
  assert.equal(f.recordings[0].durationMs, 6000);
  assert.equal(f.hold.delivered("On my way", true), false);
  assert.equal(f.hold.stage(), "idle");
});

test("nothing is kept when the window goes away over the cancel zone", async (t) => {
  for (const end of ["interrupt", "leave"] as const) {
    const f = fixture(t);
    await f.start(6);
    f.hold.move("cancel");
    f.hold[end]();
    assert.deepEqual(f.log, ["discard"]);
    assert.deepEqual(f.recordings, []);
    t.mock.timers.reset();
  }
});

test("a microphone another app took ends the hold like a lost window", async (t) => {
  const f = fixture(t, { voice: false });
  await f.start(3);
  f.interrupt();
  f.tick(700);
  assert.equal(f.hold.stage(), "finishing");
  f.hold.delivered("On my way", false);
  assert.equal(f.log.at(-1), "place:On my way");
});

test("sixty seconds act on the zone under the finger, after a countdown", async (t) => {
  assert.equal(holdSecondsLeft(49_999), undefined);
  assert.equal(holdSecondsLeft(50_000), 10);
  assert.equal(holdSecondsLeft(59_999), 1);
  const f = fixture(t);
  await f.start(50);
  assert.equal(f.hold.get().secondsLeft, 10);
  f.hold.discard();
  await f.start(61);
  assert.equal(f.recordings[0].durationMs, 60_000);
  assert.equal(f.hold.stage(), "idle");
});

test("a closed conversation keeps an edited recording and never sends it", async (t) => {
  const f = fixture(t);
  await f.start(4);
  f.hold.release("text");
  f.hold.delivered("See you at 5", false);
  f.hold.leave();
  assert.deepEqual(f.log, ["finish", "setAside", "keep"]);
  assert.equal(f.recordings[0].text, "See you at 5");
  assert.equal(f.hold.delivered("late", false), false, "a late result belongs to no hold");
});

test("a microphone that opens after the release is closed again", async (t) => {
  t.mock.timers.enable({ apis: ["Date"] });
  const tape = new VoiceTape();
  let open!: () => void;
  let stopped = 0;
  let ready = 0;
  tape.onLateMicrophone = () => { ready++; };
  const capture = tape.wrap(() => new Promise((resolve) => { open = () => resolve({ stop: () => { stopped++; } }); }));
  tape.begin(true);
  const started = capture({ samples() {}, interrupted() {}, resumed() {} });
  t.mock.timers.tick(1500);
  tape.end();
  open();
  await started;
  assert.equal(stopped, 1);
  assert.equal(ready, 1, "the person answered the permission question");
});

test("the wave grows from its middle and rests in silence", () => {
  assert.deepEqual(waveHeights([], 5), [5, 5, 5, 5, 5]);
  const wave = waveHeights([0.2, 0.5, 1], 5);
  assert.equal(wave[2], 33);
  assert.deepEqual(wave, [...wave].reverse());
  assert.ok(wave[2] > wave[1] && wave[1] > wave[0]);
});
