import test, { afterEach } from "node:test";
import assert from "node:assert/strict";
import { registerHooks } from "node:module";
import { ImpoClient, ownerScope } from "../src/api/client.ts";
import { keepOutgoingUploads, outgoingUpload } from "../src/api/download-cache.ts";
import { syncFileIds } from "../src/api/message-sync-types.ts";
import { OutgoingCommands, type OutgoingCommand } from "../src/api/outgoing-commands.ts";
import { isPendingCommand, Outbox, type PendingCommand } from "../src/api/outbox.ts";
import type { Message } from "../src/api/types.ts";
import type { Attachment } from "../src/attachments.ts";
import { withoutDriveFile, type DriveFileReference } from "../src/drive-chat.ts";
import { retryGroupChat } from "../src/group-recovery.ts";
import { estimatedMessageHeight } from "../src/message-height.ts";
import { forgetSentFiles, keepSentFile } from "../src/sent-files.ts";
import { historyRows, type ChatEntry } from "../src/timeline-rows.ts";
import { forgetHeardVoices, heardVoice, rememberHeardVoice } from "../src/voice-heard.ts";
import { mayHaveArrived } from "../src/outgoing-presentation.ts";
import { voiceWav, wavSamples } from "../src/voice-encode.ts";
import { messageVoice, readVoiceClip, voiceBubbleWidth, voicePart, voiceSeconds, voiceWords, VoiceNotReady } from "../src/voice-message.ts";
import { VoiceRecordings, voiceRecordings } from "../src/voice-recordings.ts";
import { commandBody, draftWithoutFile, pressedFilesLeft, voiceCommand } from "../src/voice-transport.ts";

const wasmAsset = registerHooks({
  resolve(specifier, context, nextResolve) {
    if (specifier === "@impoai/agenui-web/agenui.wasm?url")
      return { url: "data:text/javascript,export default 'agenui.wasm'", shortCircuit: true };
    return nextResolve(specifier, context);
  },
});
const { messageWords } = await import("../src/MessageActionSurface.tsx").finally(() => wasmAsset.deregister());

afterEach(forgetSentFiles);

const group = "4e789972-fde4-4a20-a9f5-37470b06ae4b";
const other = "c7b88efa-1138-46a2-ab81-da1638cc0fbc";
const createdAt = "2026-12-25T06:00:00Z";
const served = { fileId: "upload_server", durationMs: 4200, mediaType: "audio/mp4", sizeBytes: 5 };

function keptStorage() {
  const data = new Map<string, string>();
  return {
    get length() { return data.size; },
    getItem: (key: string) => data.get(key) ?? null,
    setItem: (key: string, value: string) => { data.set(key, value); },
    removeItem: (key: string) => { data.delete(key); },
    key: (index: number) => Array.from(data.keys())[index] ?? null,
  };
}

function useCaches(t: test.TestContext) {
  const files = new Map<string, Response>();
  const disk = { full: false };
  const cache = {
    async put(url: string, response: Response) {
      if (disk.full) throw new DOMException("The disk is full", "QuotaExceededError");
      files.set(url, response);
    },
    async match(url: string) { return files.get(url)?.clone(); },
    async delete(url: string) { return files.delete(url); },
  };
  const original = Object.getOwnPropertyDescriptor(globalThis, "caches");
  Object.defineProperty(globalThis, "caches", { configurable: true, value: { open: async () => cache } });
  t.after(() => {
    if (original) Object.defineProperty(globalThis, "caches", original);
    else Reflect.deleteProperty(globalThis, "caches");
  });
  return disk;
}

const spoken = (more: Partial<Parameters<typeof voiceCommand>[0]> = {}): PendingCommand =>
  voiceCommand({ clip: { id: "clip", size: 5 }, durationMs: 4200, files: [], createdAt, ...more });

const signal = new AbortController().signal;
const place = { outboxKey: "box", clientId: "id", signal };
const sound = () => voiceWav(new Int16Array([1, -2, 3]));
const aac = (bytes: string) => new Blob([bytes], { type: "audio/mp4" });

test("a voice message asks the server to keep real MP4 audio and names no transcript it does not have", () => {
  const command = spoken();
  assert.equal(command.path, "/family/main-chat/voice-messages");
  assert.deepEqual({ ...command.body, clientMessageId: "id" },
    { clientMessageId: "id", keepAudio: true, durationMs: 4200, mimeType: "audio/mp4" });
  assert.equal(spoken({ text: "See you at 5" }).body.text, "See you at 5");
  assert.equal(isPendingCommand(JSON.parse(JSON.stringify(command))), true);
  assert.equal(isPendingCommand({ ...command, voice: { id: "" } }), false);
  assert.equal(isPendingCommand({ ...command, parts: [{ type: "data-impo-voice", data: { fileId: "x" } }] }), false);
  assert.deepEqual(withoutDriveFile(command, "again", createdAt).voice, command.voice, "a retry without the file keeps the voice");
});

test("every attempt sends the saved bytes, and a lost recording is not sent empty", async (t) => {
  useCaches(t);
  const command = spoken();
  const reader = { outbox: new Outbox("reader", "main", keptStorage()) };
  await assert.rejects(commandBody(reader, command, signal), { code: "local_upload_missing", retryable: false });
  await keepOutgoingUploads("reader", "box", "id", [{ id: "clip", file: new File(["voice"], "voice.m4a", { type: "audio/mp4" }) }], signal);
  const first = await commandBody(reader, command, signal);
  assert.equal(first.audio, btoa("voice"));
  assert.deepEqual(await commandBody(reader, command, signal), first);
  await assert.rejects(commandBody({ outbox: new Outbox("other", "main", keptStorage()) }, command, signal), { code: "local_upload_missing" });
  const words = { path: "/conversation/messages", body: { clientMessageId: "text" }, createdAt };
  assert.equal(await commandBody(reader, words, signal), words.body);
});

test("Group recovery sends a waiting voice message to its own Group", async (t) => {
  useCaches(t);
  const storage = keptStorage();
  const scope = ownerScope("reader", group);
  const box = new Outbox(scope, "main", storage);
  const command = spoken();
  box.save(command);
  await keepOutgoingUploads(scope, box.key, String(command.body.clientMessageId),
    [{ id: "clip", file: new File(["voice"], "voice.m4a", { type: "audio/mp4" }) }], new AbortController().signal);
  const posts: Array<{ path: string; owner: string | null; body: Record<string, unknown> }> = [];
  const api = new ImpoClient("reader", async () => "synthetic", async (url, request) => {
    posts.push({ path: String(url), owner: new Headers(request?.headers).get("Impo-Owner"), body: JSON.parse(String(request?.body)) });
    return Response.json({ messageId: "accepted", sequence: 1, text: "hi" });
  });
  await retryGroupChat(api, { ownerId: group, name: "Team", kind: "family", role: "member" }, storage as unknown as Storage);
  assert.equal(posts.length, 1);
  assert.match(posts[0].path, /\/family\/main-chat\/voice-messages$/);
  assert.equal(posts[0].owner, group);
  assert.equal(posts[0].body.audio, btoa("voice"));
  assert.equal(posts[0].body.clientMessageId, command.body.clientMessageId);
  api.close();
});

test("the local voice message stays until the server's one carries the voice, then its bytes go", async (t) => {
  useCaches(t);
  const storage = keptStorage();
  const box = new Outbox("reader", "main", storage);
  const deliveries = new OutgoingCommands(box, "reader:main", storage);
  const command = spoken();
  const clientId = String(command.body.clientMessageId);
  await keepOutgoingUploads("reader", box.key, clientId, [{ id: "clip", file: new File(["voice"], "voice.m4a") }], new AbortController().signal);
  deliveries.capture(command);
  await deliveries.dispatch(clientId, async () => ({ messageId: "canonical", sequence: 7, text: "🎤" }));
  const message: Message = { id: "canonical", clientMessageId: clientId, role: "user", text: "🎤", sequence: 7, status: "completed", createdAt };
  deliveries.observe([message]);
  assert.equal(deliveries.get().length, 1);
  deliveries.observe([{ ...message, parts: [voicePart(served)] }]);
  assert.equal(deliveries.get().length, 0);
  await new Promise((resolve) => setImmediate(resolve));
  assert.equal(await outgoingUpload("reader", "clip"), undefined);
});

test("one bubble shows one voice, the server's as soon as it is there", () => {
  const command = spoken();
  const local = { command, delivery: { clientId: "c1", phase: "accepted", text: "" } } as unknown as OutgoingCommand;
  const server: Message = { id: "m1", role: "user", text: "Hello", sequence: 7, status: "completed", createdAt };
  const entry = (message: Message) => ({ kind: "message", key: "c1", clientId: "c1", sequence: 7, local, server: message }) as unknown as ChatEntry;
  assert.equal(messageVoice(historyRows([entry(server)])[0].parts)?.fileId, "upload_clip");
  const row = historyRows([entry({ ...server, parts: [voicePart(served)] })])[0];
  assert.deepEqual(row.parts?.filter((part) => part.type === "data-impo-voice"), [voicePart(served)]);
});

test("a voice without words offers none, and old messages keep theirs", () => {
  const voice = { role: "user", text: "🎤", parts: [voicePart(served)] };
  assert.equal(voiceWords(voice), "");
  assert.equal(messageWords(voice), "");
  assert.equal(messageWords({ ...voice, text: "See you" }), "See you");
  assert.equal(messageWords({ role: "user", text: "🎤" }), "🎤", "a typed microphone is a message");
  assert.equal(readVoiceClip({ type: "data-impo-voice", data: { ...served, durationMs: 0 } }), undefined);
  assert.deepEqual([...syncFileIds({ id: "m", sequence: 1, status: "completed", createdAt, ...voice })], [served.fileId]);
  const row = { id: "m", rowKey: "m", sequence: 1, status: "completed", createdAt, ...voice, text: "word ".repeat(400) };
  assert.ok(estimatedMessageHeight(row) < 150, "the words are folded away");
});

test("a longer voice is a wider bubble", () => {
  assert.equal(voiceSeconds(1400), 1);
  assert.equal(voiceBubbleWidth(1000), 76);
  assert.equal(voiceBubbleWidth(60_000), 210);
  assert.ok(voiceBubbleWidth(5000) < voiceBubbleWidth(20_000));
});

test("a recording is saved before it is encoded, and is encoded once", async (t) => {
  useCaches(t);
  let encoded = 0;
  let forgotten = 0;
  const recordings = new VoiceRecordings(async () => aac(`voice ${++encoded}`));
  recordings.hold("reader", "clip", sound(), () => { forgotten++; });
  await recordings.save("clip", place);
  assert.equal(recordings.unsaved("clip"), false);
  assert.equal(forgotten, 1, "the words are not offered beside a saved recording");
  const kept = (await outgoingUpload("reader", "clip"))!;
  assert.equal(kept.type, "audio/wav");
  assert.deepEqual([...await wavSamples(kept)], [1, -2, 3]);
  const reopened = new VoiceRecordings(async () => aac(`voice ${++encoded}`));
  assert.equal(await (await reopened.clip("reader", "clip", place))!.text(), "voice 1");
  assert.equal(await (await reopened.clip("reader", "clip", place))!.text(), "voice 1");
  assert.equal(await (await recordings.clip("reader", "clip", place))!.text(), "voice 1");
});

test("a voice takes only the files that were there at the press", () => {
  const attachment = (id: string) => ({ id, name: id, mediaType: "image/png", size: 1, status: "ready" }) as unknown as Attachment;
  const file = { itemId: "item", name: "Plan" } as DriveFileReference;
  const pressed = { files: [attachment("a")], file };
  const draft = { text: "", file, fileAsk: false };
  assert.deepEqual(pressedFilesLeft(pressed, [attachment("a"), attachment("later")], draft), pressed);
  assert.deepEqual(draftWithoutFile(draft, file), { text: "" });
  const replaced = { text: "", file: { ...file, itemId: "another" } };
  assert.deepEqual(pressedFilesLeft(pressed, [attachment("later")], replaced), { files: [], file: undefined });
  assert.equal(draftWithoutFile(replaced, file), replaced, "a file picked later stays in the draft");
});

test("an encoder that never answers does not hold up the queue", async (t) => {
  useCaches(t);
  const recordings = new VoiceRecordings(() => new Promise(() => {}), 5);
  recordings.hold("reader", "clip", sound());
  const waiting = setTimeout(() => {}, 1000);
  await assert.rejects(recordings.clip("reader", "clip", place), VoiceNotReady);
  clearTimeout(waiting);
  assert.ok(await recordings.sound("reader", "clip"));
});

test("a recording that cannot be encoded stays, and can be tried again", async (t) => {
  useCaches(t);
  let fails = true;
  const recordings = new VoiceRecordings(async () => {
    if (fails) throw new Error("no encoder");
    return aac("voice");
  });
  recordings.hold("reader", "clip", sound());
  await recordings.save("clip", place);
  await assert.rejects(recordings.clip("reader", "clip", place), VoiceNotReady);
  assert.equal((await recordings.sound("reader", "clip"))?.type, "audio/wav");
  fails = false;
  assert.equal(await (await recordings.clip("reader", "clip", place))!.text(), "voice");
});

test("a browser that cannot save keeps the recording in memory and says so", async (t) => {
  const disk = useCaches(t);
  disk.full = true;
  let forgotten = 0;
  let encoded = 0;
  const recordings = new VoiceRecordings(async () => aac(`voice ${++encoded}`));
  recordings.hold("reader", "clip", sound(), () => { forgotten++; });
  await recordings.save("clip", place);
  assert.equal(recordings.unsaved("clip"), true);
  assert.equal(recordings.unsavedIn("reader"), true);
  assert.equal(recordings.unsavedIn("someone"), false);
  assert.equal(await (await recordings.clip("reader", "clip", place))!.text(), "voice 1");
  assert.equal(forgotten, 0);
  disk.full = false;
  assert.equal(await (await recordings.clip("reader", "clip", place))!.text(), "voice 1", "a retry sends the same bytes");
  assert.equal(recordings.unsaved("clip"), false);
  assert.equal(forgotten, 1);
});

test("a saved recording whose encoded copy cannot be saved is not sent", async (t) => {
  const disk = useCaches(t);
  const recordings = new VoiceRecordings(async () => aac("voice"));
  recordings.hold("reader", "clip", sound());
  await recordings.save("clip", place);
  disk.full = true;
  await assert.rejects(recordings.clip("reader", "clip", place), VoiceNotReady);
  assert.equal((await outgoingUpload("reader", "clip"))?.type, "audio/wav");
});

test("a recording is heard only in its own account and Group, and goes with its account", async (t) => {
  useCaches(t);
  const recordings = new VoiceRecordings(async () => aac("voice"));
  const own = ownerScope("reader", group);
  let forgotten = 0;
  recordings.hold(own, "clip", sound(), () => { forgotten++; });
  recordings.hold("reader-2", "other", sound());
  assert.equal(await recordings.sound(ownerScope("reader", other), "clip"), undefined);
  assert.equal(await recordings.sound("reader", "clip"), undefined);
  recordings.clear("reader");
  assert.equal(await recordings.sound(own, "clip"), undefined);
  assert.equal(await recordings.clip(own, "clip", place), undefined);
  assert.equal(forgotten, 1, "its words cannot be restored either");
  assert.ok(await recordings.sound("reader-2", "other"));
});

test("an account that leaves while its recording is encoded saves nothing", async (t) => {
  useCaches(t);
  const leaving = new AbortController();
  const recordings = new VoiceRecordings(async () => {
    leaving.abort();
    return aac("voice");
  });
  recordings.hold("reader", "clip", sound());
  await assert.rejects(recordings.clip("reader", "clip", { ...place, signal: leaving.signal }), { name: "AbortError" });
  assert.equal(await outgoingUpload("reader", "clip"), undefined);
});

test("a held recording is one failed row with Retry, and it keeps its row, target and files", async () => {
  const storage = keptStorage();
  const deliveries = new OutgoingCommands(new Outbox("reader", "main", storage), "reader:main", storage);
  const command = spoken();
  let consumed = 0;
  const row = deliveries.keepVoice(command, false, () => { consumed++; });
  const clientId = row.delivery.clientId;
  assert.equal(consumed, 1);
  assert.equal(deliveries.next(), undefined, "it never sends by itself");
  assert.equal(mayHaveArrived(row), false);
  const reopened = new OutgoingCommands(new Outbox("reader", "main", storage), "reader:main", storage);
  assert.deepEqual(reopened.get().map(({ delivery }) => [delivery.clientId, delivery.phase, delivery.retryable]), [[clientId, "failed", true]]);
  assert.equal(reopened.retry(clientId), true);
  assert.deepEqual(reopened.get().map((next) => next.command), [row.command]);
  assert.equal(reopened.next()?.delivery.clientId, clientId);
});

test("a waiting recording needs its own Retry once its Group was left", async () => {
  const storage = keptStorage();
  const deliveries = new OutgoingCommands(new Outbox("reader", "main", storage), "reader:main", storage);
  const text = { path: "/family/main-chat/messages", body: { clientMessageId: "text", text: "Hello" }, createdAt };
  deliveries.capture(text);
  const { delivery } = deliveries.keepVoice(spoken({ awaitingAuthorization: true }), true, () => {});
  assert.equal(delivery.phase, "preparing");
  const { departures } = deliveries;
  deliveries.leave();
  assert.notEqual(deliveries.departures, departures);
  assert.deepEqual(deliveries.get().map((row) => row.delivery.phase), ["preparing", "failed"]);
  deliveries.retry(delivery.clientId);
  const reopened = new OutgoingCommands(new Outbox("reader", "main", storage), "reader:main", storage);
  assert.equal(reopened.get().at(-1)?.delivery.phase, "failed", "a new page does not send it either");
});

test("a recording the browser cannot save stays in the conversation until it is retried or deleted", async () => {
  const storage = keptStorage();
  const { setItem } = storage;
  const deliveries = new OutgoingCommands(new Outbox("reader", "main", storage), "reader:main", storage);
  let forgotten = 0;
  voiceRecordings.hold("reader", "clip", sound(), () => { forgotten++; });
  storage.setItem = () => { throw new DOMException("The disk is full", "QuotaExceededError"); };
  const { delivery } = deliveries.keepVoice(spoken(), true, () => {});
  assert.equal(delivery.failureCode, "voice_unsaved");
  assert.equal(deliveries.retry(delivery.clientId), false);
  deliveries.reload();
  assert.equal(deliveries.get().length, 1);
  storage.setItem = setItem;
  assert.equal(deliveries.retry(delivery.clientId), true);
  assert.equal(deliveries.next()?.delivery.clientId, delivery.clientId);
  deliveries.setAside(delivery.clientId, "voice_held");
  keepSentFile("reader", "clip", aac("voice"));
  deliveries.dismiss(delivery.clientId);
  assert.equal(deliveries.get().length, 0);
  assert.equal(forgotten, 1, "a deleted recording cannot be restored");
  assert.equal(await voiceRecordings.sound("reader", "clip"), undefined);
});

test("the red dot is remembered for one account", () => {
  assert.equal(heardVoice("reader", "m1"), false);
  rememberHeardVoice("reader", "m1");
  assert.equal(heardVoice("reader", "m1"), true);
  assert.equal(heardVoice("someone", "m1"), false);
  forgetHeardVoices("reader");
});
