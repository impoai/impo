import test from "node:test";
import assert from "node:assert/strict";
import { setTimeout as delay } from "node:timers/promises";
import type { Message } from "../src/api/types.ts";

// contracts/message-actions.md: Read aloud's stop button and Auto read (Main Chat).
let storageRefuses = false;
/** Items are own keys, as in a browser, so clearAccountStorage can list them. */
const storage = Object.defineProperties({} as Record<string, string>, {
  getItem: { value: (key: string) => (Object.hasOwn(storage, key) ? storage[key] : null) },
  setItem: {
    value: (key: string, value: string) => {
      if (storageRefuses) throw new Error("QuotaExceededError");
      storage[key] = String(value);
    },
  },
  removeItem: { value: (key: string) => void delete storage[key] },
}) as unknown as Storage & Record<string, string>;
const clearStorage = () => Object.keys(storage).forEach((key) => storage.removeItem(key));
/** The one audio element read aloud keeps; every play is recorded. */
class FakeAudio {
  static made = 0;
  /** The next play() is refused with this error name, as a browser without a tap does. */
  static refuseNext?: string;
  src = "";
  plays: string[] = [];
  playing = false;
  onplaying: (() => void) | null = null;
  onended: (() => void) | null = null;
  onerror: (() => void) | null = null;
  constructor() {
    FakeAudio.made++;
    audio = this;
  }
  play() {
    this.plays.push(this.src);
    const refuse = FakeAudio.refuseNext;
    FakeAudio.refuseNext = undefined;
    if (refuse) return Promise.reject(Object.assign(new Error("refused"), { name: refuse }));
    this.playing = true;
    return Promise.resolve();
  }
  pause() {
    this.playing = false;
  }
  removeAttribute(name: string) {
    if (name === "src") this.src = "";
  }
  load() {
    this.playing = false;
  }
}
let audio: FakeAudio | undefined;
Object.assign(globalThis, {
  window: new EventTarget(),
  localStorage: storage,
  Audio: FakeAudio,
});
const { autoRead, autoReadNotice, readsOnItsOwn, AUTO_READ_KEY } = await import(
  "../src/auto-read.ts"
);
const {
  AUTO_READ_RETRY_DELAYS,
  cancelAutoReadRetries,
  onReadAloudFailed,
  readingMessage,
  startReading,
  stopReading,
  unlockAudio,
} = await import("../src/read-aloud.ts");
const { ApiError, ImpoClient } = await import("../src/api/client.ts");
const { ConversationController } = await import("../src/api/conversation.ts");
const { clearAccountStorage } = await import("../src/api/outbox.ts");
const { impoVoiceCapture } = await import("../src/voice-input.ts");
const { LiveAudio } = await import("../src/live-audio.ts");

const settle = () => new Promise<void>((resolve) => setImmediate(resolve));
async function until(check: () => boolean) {
  for (let n = 0; n < 200 && !check(); n++) await delay(5);
  assert.ok(check(), "Expected state did not arrive");
}

// ---------- The switch ----------

test("the switch is off by default, remembered per device, and survives sign-out", () => {
  clearStorage();
  assert.equal(AUTO_READ_KEY, "chat.autoRead");
  assert.equal(autoRead.enabled(), false);
  let changes = 0;
  const count = () => changes++;
  window.addEventListener("impo:auto-read-change", count);
  autoRead.setEnabled(true);
  assert.equal(storage.getItem("chat.autoRead"), "true");
  assert.equal(autoRead.enabled(), true);
  // Signing out removes the account's outbox and drafts, not this device's switch.
  storage.setItem("impo:draft:alice:main", "draft");
  clearAccountStorage("alice", storage);
  assert.equal(storage.getItem("impo:draft:alice:main"), null);
  assert.equal(autoRead.enabled(), true);
  autoRead.setEnabled(false);
  assert.equal(storage.getItem("chat.autoRead"), "false");
  assert.equal(autoRead.enabled(), false);
  assert.equal(changes, 2);
  window.removeEventListener("impo:auto-read-change", count);
  assert.equal(autoReadNotice(true), "Replies will be read aloud");
  assert.equal(autoReadNotice(false), "Replies won't be read aloud");
});

test("storage that refuses writes keeps the switch for this page", () => {
  clearStorage();
  storageRefuses = true;
  try {
    autoRead.setEnabled(true);
    assert.equal(autoRead.enabled(), true);
    autoRead.setEnabled(false);
    assert.equal(autoRead.enabled(), false);
  } finally {
    storageRefuses = false;
    autoRead.setEnabled(false);
  }
});

test("only a completed reply with text, to this page's send, with the switch on, in Main Chat, in front, reads", () => {
  const live = {
    switchOn: true,
    mainChat: true,
    own: true,
    status: "completed",
    text: "Here it is.",
    foreground: true,
  };
  assert.equal(readsOnItsOwn(live), true);
  assert.equal(readsOnItsOwn({ ...live, switchOn: false }), false);
  // A Task, Trigger or Gadget conversation is never read on its own.
  assert.equal(readsOnItsOwn({ ...live, mainChat: false }), false);
  // Another device's or Family member's message, or a reply from history.
  assert.equal(readsOnItsOwn({ ...live, own: false }), false);
  // The app in the background.
  assert.equal(readsOnItsOwn({ ...live, foreground: false }), false);
  assert.equal(readsOnItsOwn({ ...live, status: "failed" }), false);
  assert.equal(readsOnItsOwn({ ...live, status: "cancelled" }), false);
  assert.equal(readsOnItsOwn({ ...live, text: "  " }), false);
});

// ---------- Which replies are this page's own (the controller) ----------

type Run = { submissionId: string; status: string };
function conversation(history: { messages?: Message[]; activeSubmissions?: Run[] } = {}) {
  const writers = new Map<string, ReadableStreamDefaultController<Uint8Array>>();
  const api = new ImpoClient("alice", async () => "token", async (input) => {
    const path = String(input);
    const run = /\/submissions\/([^/]+)\/stream/.exec(path)?.[1];
    if (run)
      return new Response(
        new ReadableStream<Uint8Array>({
          start(writer) {
            writers.set(run, writer);
          },
        }),
        { headers: { "Content-Type": "text/event-stream" } },
      );
    return Response.json({
      conversationId: "main",
      messages: history.messages ?? [],
      activeSubmissions: history.activeSubmissions ?? [],
      hasMore: false,
      nextAfterSequence: 0,
    });
  });
  const controller = new ConversationController(api, "/conversation", () => {});
  const read: string[] = [];
  const attach = () =>
    controller.attach(
      () => {},
      (reply) => read.push(reply.id),
    );
  /** The reply's live stream, from start to finish. */
  const finish = (
    run: string,
    reply: string,
    end: { status?: string; text?: string; error?: string; abort?: boolean } = {},
  ) => {
    const events: unknown[] = [
      { type: "start", messageId: reply },
      { type: "text-start", id: "t" },
      { type: "text-delta", id: "t", delta: end.text ?? "Here it is." },
      { type: "text-end", id: "t" },
      ...(end.abort ? [{ type: "abort" }] : []),
      ...(end.error ? [{ type: "error", errorText: end.error }] : []),
      {
        type: "data-instant-submission",
        data: { schemaVersion: 1, submissionId: run, status: end.status ?? "completed" },
      },
      { type: "finish" },
      "[DONE]",
    ];
    const writer = writers.get(run)!;
    writer.enqueue(
      new TextEncoder().encode(
        events
          .map((event) => `data: ${typeof event === "string" ? event : JSON.stringify(event)}\n\n`)
          .join(""),
      ),
    );
    writer.close();
  };
  const reply = (id: string) => controller.state.messages.find((m) => m.id === id);
  return { api, controller, writers, read, attach, finish, reply };
}
const receipt = (submissionId: string) => ({
  submissionId,
  messageId: `question-${submissionId}`,
  taskId: undefined,
} as never);

test("the live end of a reply to this page's own send is read, once", async () => {
  const chat = conversation();
  try {
    chat.attach();
    await chat.controller.refresh();
    chat.controller.accepted(receipt("run"), "What's the weather?", new Date().toISOString());
    await until(() => chat.writers.has("run"));
    chat.finish("run", "reply");
    await until(() => chat.reply("reply")?.status === "completed");
    await settle();
    assert.deepEqual(chat.read, ["reply"]);
  } finally {
    chat.controller.close();
    chat.api.close();
  }
});

test("replies from history, the cache or a sync, and another device's or member's run, are not read", async () => {
  const old: Message = {
    id: "old-reply",
    role: "assistant",
    text: "From before.",
    status: "completed",
    createdAt: "2026-11-19T08:00:00Z",
    sequence: 1,
  };
  // A run this page did not send: another device's message, or a Family member's.
  const chat = conversation({
    messages: [old],
    activeSubmissions: [{ submissionId: "elsewhere", status: "running" }],
  });
  try {
    chat.attach();
    await chat.controller.refresh();
    await until(() => chat.writers.has("elsewhere"));
    chat.finish("elsewhere", "their-reply");
    await until(() => chat.reply("their-reply")?.status === "completed");
    // The change stream names the conversation again (contracts/sync.md).
    chat.controller.changed();
    await settle();
    assert.equal(chat.reply("old-reply")?.status, "completed");
    assert.deepEqual(chat.read, []);
  } finally {
    chat.controller.close();
    chat.api.close();
  }
});

test("a reply already running when the chat opens again is not read", async () => {
  const chat = conversation({ activeSubmissions: [{ submissionId: "run", status: "running" }] });
  try {
    chat.attach();
    chat.controller.accepted(receipt("run"), "Question", new Date().toISOString());
    await until(() => chat.writers.has("run"));
    // Another tab comes in front: the view detaches and its stream closes.
    chat.controller.detach();
    chat.writers.clear();
    chat.attach();
    await chat.controller.refresh();
    await until(() => chat.writers.has("run"));
    chat.finish("run", "reply");
    await until(() => chat.reply("reply")?.status === "completed");
    await settle();
    assert.deepEqual(chat.read, []);
  } finally {
    chat.controller.close();
    chat.api.close();
  }
});

test("a receipt that arrives while the chat is away is not read when it returns", async () => {
  const chat = conversation({ activeSubmissions: [{ submissionId: "run", status: "running" }] });
  try {
    chat.attach();
    chat.controller.detach();
    chat.controller.accepted(receipt("run"), "Sent, then left", new Date().toISOString());
    chat.attach();
    await chat.controller.refresh();
    await until(() => chat.writers.has("run"));
    chat.finish("run", "reply");
    await until(() => chat.reply("reply")?.status === "completed");
    await settle();
    assert.deepEqual(chat.read, []);
  } finally {
    chat.controller.close();
    chat.api.close();
  }
});

test("failed, cancelled and empty replies, and a device recovery's run, are not read", async () => {
  const chat = conversation();
  try {
    chat.attach();
    await chat.controller.refresh();
    const now = new Date().toISOString();
    chat.controller.accepted(receipt("failed"), "One", now);
    chat.controller.accepted(receipt("cancelled"), "Two", now);
    chat.controller.accepted(receipt("empty"), "Three", now);
    chat.controller.resumeSubmission("recovered");
    await until(() => ["failed", "cancelled", "empty", "recovered"].every((run) => chat.writers.has(run)));
    chat.finish("failed", "failed-reply", { error: "The model failed", status: "failed" });
    chat.finish("cancelled", "cancelled-reply", { abort: true, status: "cancelled" });
    chat.finish("empty", "empty-reply", { text: " " });
    chat.finish("recovered", "recovered-reply");
    await until(() => chat.reply("recovered-reply")?.status === "completed");
    await until(() => chat.reply("failed-reply")?.status === "failed");
    await until(() => chat.reply("cancelled-reply")?.status === "cancelled");
    await settle();
    assert.deepEqual(chat.read, []);
  } finally {
    chat.controller.close();
    chat.api.close();
  }
});

// ---------- Playing, retries and stops (the engine) ----------

type Answer = string | InstanceType<typeof ApiError>;
function speechApi(answers: Answer[]) {
  const asked: string[] = [];
  const api = {
    media: async () => new Blob(),
    async speech(messageId: string, signal?: AbortSignal) {
      asked.push(messageId);
      signal?.throwIfAborted();
      const answer = answers.shift() ?? "/api/v1/speech/token";
      if (typeof answer !== "string") throw answer;
      return answer;
    },
  } as unknown as InstanceType<typeof ImpoClient>;
  return { api, asked };
}
const notFound = () => new ApiError("Not found", 404, "not_found", false);
const nothingToRead = () => new ApiError("Nothing to read", 409, "nothing_to_read", false);
function failures() {
  const ids: string[] = [];
  const stop = onReadAloudFailed((id) => ids.push(id));
  return { ids, stop };
}

test("a tap unlocks the one audio element once; a refused unlock tries again on the next tap", async () => {
  stopReading();
  FakeAudio.refuseNext = "NotAllowedError";
  unlockAudio();
  const element = audio!;
  assert.match(element.plays.at(-1) ?? "", /^data:audio\/wav;base64,/);
  await settle();
  unlockAudio();
  await settle();
  assert.equal(element.plays.length, 2, "the refused unlock was tried again");
  unlockAudio();
  assert.equal(element.plays.length, 2, "unlocked once");
});

test("every reply plays through that one element; starting another stops the first", async () => {
  stopReading();
  const before = FakeAudio.made;
  const element = audio!;
  const plays = element.plays.length;
  const { api } = speechApi(["/api/v1/speech/one", "/api/v1/speech/two"]);
  const first = startReading(api, "one");
  assert.deepEqual(readingMessage(), { messageId: "one", phase: "loading", automatic: false });
  await settle();
  element.onplaying?.();
  assert.equal(readingMessage()?.phase, "playing");
  void startReading(api, "two");
  await first;
  await settle();
  assert.equal(readingMessage()?.messageId, "two");
  assert.equal(element.plays.slice(plays).length, 2);
  assert.ok(element.plays.slice(plays).every((src) => src.startsWith("blob:")));
  assert.equal(FakeAudio.made, before, "no new element per reply");
  element.onended?.();
  await settle();
  assert.equal(readingMessage(), undefined);
});

test("Auto read asks again after 1 s and 3 s when the link trails the finish, then plays", async (t) => {
  stopReading();
  t.mock.timers.enable({ apis: ["setTimeout"] });
  const { api, asked } = speechApi([notFound(), nothingToRead(), "/api/v1/speech/late"]);
  const failed = failures();
  try {
    assert.deepEqual(AUTO_READ_RETRY_DELAYS, [1000, 3000]);
    const reading = startReading(api, "reply", { automatic: true });
    await settle();
    assert.equal(asked.length, 1);
    // The filled stop button stays on the reply while it waits.
    assert.deepEqual(readingMessage(), { messageId: "reply", phase: "loading", automatic: true });
    t.mock.timers.tick(999);
    await settle();
    assert.equal(asked.length, 1);
    t.mock.timers.tick(1);
    await settle();
    assert.equal(asked.length, 2);
    t.mock.timers.tick(2999);
    await settle();
    assert.equal(asked.length, 2);
    t.mock.timers.tick(1);
    await settle();
    assert.equal(asked.length, 3);
    assert.match(audio!.plays.at(-1) ?? "", /^blob:/);
    audio!.onplaying?.();
    assert.equal(readingMessage()?.phase, "playing");
    audio!.onended?.();
    await reading;
    assert.deepEqual(failed.ids, []);
  } finally {
    failed.stop();
    stopReading();
  }
});

test("after the second retry Auto read gives up with the failure notice", async (t) => {
  stopReading();
  t.mock.timers.enable({ apis: ["setTimeout"] });
  const { api, asked } = speechApi([notFound(), notFound(), notFound()]);
  const failed = failures();
  try {
    const reading = startReading(api, "reply", { automatic: true });
    const outcome = reading.then(() => "played", () => "failed");
    await settle();
    t.mock.timers.tick(1000);
    await settle();
    t.mock.timers.tick(3000);
    await settle();
    assert.equal(await outcome, "failed");
    assert.equal(asked.length, 3);
    assert.deepEqual(failed.ids, ["reply"]);
    assert.equal(readingMessage(), undefined);
  } finally {
    failed.stop();
  }
});

test("a tap on Read aloud and other errors never retry", async () => {
  stopReading();
  const failed = failures();
  try {
    const manual = speechApi([notFound()]);
    await assert.rejects(startReading(manual.api, "tapped"));
    assert.equal(manual.asked.length, 1);
    const unavailable = speechApi([new ApiError("Busy", 503, "voice_unavailable", true)]);
    await assert.rejects(startReading(unavailable.api, "auto", { automatic: true }));
    assert.equal(unavailable.asked.length, 1);
    assert.deepEqual(failed.ids, ["tapped", "auto"]);
  } finally {
    failed.stop();
  }
});

test("turning the switch off, a newer reading or a tap in the action row cancels the pending retries", async (t) => {
  stopReading();
  t.mock.timers.enable({ apis: ["setTimeout"] });
  const failed = failures();
  try {
    // The switch turns off (it stops the reading) while Auto read waits to ask again.
    const off = speechApi([notFound()]);
    const first = startReading(off.api, "first", { automatic: true });
    await settle();
    stopReading();
    await first;
    t.mock.timers.tick(5000);
    await settle();
    assert.equal(off.asked.length, 1);
    // A newer reply starts reading.
    const newer = speechApi([notFound(), "/api/v1/speech/newer"]);
    const waiting = startReading(newer.api, "older", { automatic: true });
    await settle();
    void startReading(newer.api, "newer");
    await waiting;
    t.mock.timers.tick(5000);
    await settle();
    assert.deepEqual(newer.asked, ["older", "newer"]);
    assert.equal(readingMessage()?.messageId, "newer");
    stopReading();
    // A tap in the action row, or a send, while it waits: it stops quietly.
    const tap = speechApi([notFound()]);
    const tapped = startReading(tap.api, "tap", { automatic: true });
    await settle();
    cancelAutoReadRetries();
    await tapped;
    assert.equal(readingMessage(), undefined);
    t.mock.timers.tick(5000);
    await settle();
    assert.equal(tap.asked.length, 1);
    assert.deepEqual(failed.ids, []);
  } finally {
    failed.stop();
    stopReading();
  }
});

test("a tap while the first request is out means no retry; a playing reply keeps playing", async () => {
  stopReading();
  const failed = failures();
  let answer!: (url: string | Error) => void;
  const api = {
    media: async () => new Blob(),
    speech: () =>
      new Promise<string>((resolve, reject) => {
        answer = (value) => (typeof value === "string" ? resolve(value) : reject(value));
      }),
  } as unknown as InstanceType<typeof ImpoClient>;
  try {
    const first = startReading(api, "reply", { automatic: true });
    await settle();
    cancelAutoReadRetries();
    answer(notFound());
    await first;
    assert.equal(readingMessage(), undefined);
    const second = startReading(api, "reply", { automatic: true });
    await settle();
    answer("/api/v1/speech/token");
    await settle();
    audio!.onplaying?.();
    cancelAutoReadRetries();
    assert.equal(readingMessage()?.phase, "playing");
    audio!.onended?.();
    await second;
    assert.deepEqual(failed.ids, []);
  } finally {
    failed.stop();
    stopReading();
  }
});

test("hold to talk and a Call stop read aloud", async () => {
  stopReading();
  const { api } = speechApi([]);
  void startReading(api, "reply");
  await settle();
  assert.equal(readingMessage()?.messageId, "reply");
  void impoVoiceCapture(() => {}, () => new Promise(() => {}))({ samples() {}, interrupted() {}, resumed() {} });
  assert.equal(readingMessage(), undefined, "hold to talk stopped it");
  void startReading(api, "reply");
  await settle();
  assert.equal(readingMessage()?.messageId, "reply");
  // A Call (and Live) starts its audio: there is no AudioContext here, so it fails after the stop.
  await new LiveAudio(() => {}).start().catch(() => {});
  assert.equal(readingMessage(), undefined, "the Call stopped it");
});
