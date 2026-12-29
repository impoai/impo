import assert from "node:assert/strict";
import test from "node:test";
import { decodeLastMessage, projectSyncedMessage, spaceMessagePreview, withOwnSpaceMessages, withServerLastMessage, type LastMessage } from "../src/space-last-message";
import type { SyncMessage } from "../src/api/message-sync-types";
import { decodeSpaces, spaceLastMessages } from "../src/read-state-logic";
import { keepContexts, keepSpaceLastMessages, noSpaces, readSpaces, writeSpaces } from "../src/spaces";
import { newDelivery } from "../src/api/outgoing-delivery";
import type { OwnerContext } from "../src/family";

const reader = "alice";
const owner = "cedar";
const yesterday = "2026-12-04T15:00:00Z";
const today = "2026-12-05T15:00:00Z";
const last: LastMessage = { id: "reply", seq: 4, sender: { kind: "agent", name: "Impo" },
  kind: "text", text: "Meet at nine", createdAt: yesterday };
const contexts: OwnerContext[] = [
  { kind: "personal", ownerId: reader, name: "Personal", role: null, lastMessage: last },
  { kind: "family", ownerId: owner, name: "Cedar", role: "owner", lastMessage: last },
];

test("a cold list uses contexts even for a Group this device has never opened", () => {
  const stored = new Map<string, string>();
  const storage = { getItem: (key: string) => stored.get(key) ?? null,
    setItem: (key: string, value: string) => { stored.set(key, value); }, removeItem: (key: string) => { stored.delete(key); } };
  const spaces = keepSpaceLastMessages(keepContexts(noSpaces, contexts), spaceLastMessages(undefined, contexts), reader);
  writeSpaces(reader, spaces, storage);
  const kept = readSpaces(reader, storage);
  assert.equal(kept.chatReader, reader);
  assert.deepEqual(spaceMessagePreview(kept.chatPreviews?.[owner], true, reader),
    { text: "Impo: Meet at nine", date: new Date(yesterday) });
  assert.equal(spaceMessagePreview(kept.chatPreviews?.personal, false)?.text, "Meet at nine");
});

test("read-state updates and clears the preview independently of activity, with an old-server fallback", () => {
  const newer = { ...last, id: "later", seq: 6, createdAt: today };
  const read = decodeSpaces([{ ownerId: reader }, { ownerId: owner, lastActivityAt: today, lastMessage: newer }]);
  assert.deepEqual(spaceLastMessages(read, contexts).get(owner), newer);
  assert.deepEqual(spaceLastMessages(decodeSpaces([{ ownerId: reader }, { ownerId: owner, lastActivityAt: today }]), contexts).get(owner), last);
  assert.equal(spaceLastMessages(decodeSpaces([{ ownerId: reader }, { ownerId: owner, lastMessage: null }]), contexts).get(owner), null);
  assert.equal(decodeLastMessage({ ...last, seq: "4" }), undefined);
  assert.equal(decodeLastMessage({ ...last, sender: null }), undefined);
  assert.equal(decodeLastMessage({ ...last, createdAt: "unavailable" }), undefined);
});

test("an image gets a local label and a Group reader sees their name as You", () => {
  const image: LastMessage = { ...last, kind: "image", text: "", sender: { kind: "person", id: reader, name: "Alice" } };
  const look = { lastMessage: image };
  assert.equal(spaceMessagePreview(look, true, reader)?.text, "You: [Photo]");
  assert.equal(spaceMessagePreview(look, true, "bob")?.text, "Alice: [Photo]");
});

test("only this device's outgoing command can override the server preview", () => {
  const command = { path: "/family/main-chat/messages", createdAt: today, body: { text: "**On my way**" } };
  const delivery = newDelivery("alice~cedar:main", "local", String(command.body.text));
  const sent = { command: { ...command, receipt: { messageId: "sent", sequence: 7, text: "On my way" } },
    delivery: { ...delivery, phase: "accepted" as const } };
  const look = { lastMessage: last };
  const pending = withOwnSpaceMessages(look, [{ command, delivery }], []);
  assert.equal(spaceMessagePreview(pending, true)?.text, "You: On my way");
  assert.equal(spaceMessagePreview(withOwnSpaceMessages(pending, [], []), true)?.text, "Impo: Meet at nine");
  const accepted = withOwnSpaceMessages(withOwnSpaceMessages(look, [sent], []), [], []);
  assert.equal(spaceMessagePreview(accepted, true)?.text, "You: On my way");
  const server = { ...last, id: "after", seq: 8, text: "See you", createdAt: yesterday };
  assert.equal(withServerLastMessage(accepted, server).accepted, undefined);
  assert.equal(spaceMessagePreview(withServerLastMessage(accepted, server), true)?.text, "Impo: See you");
});

test("a person's reply previews as the words under its quote, a quote alone as the quote, Impo's text as written", () => {
  const synced = (role: string, text: string) => ({ id: "m", role, sequence: 3, text, status: "completed", createdAt: today,
    author: role === "user" ? { name: "Bob", userId: "bob", self: false } : undefined, parts: [] }) as unknown as SyncMessage;
  const text = (role: string, value: string) => projectSyncedMessage(synced(role, value), reader, "Impo", "Alice", false)?.text;
  assert.equal(text("user", "> Dinner at seven?\n> At home\n\nI will bring cake"), "I will bring cake");
  assert.equal(text("user", "> Dinner at **seven**?\n\n"), "Dinner at seven?");
  assert.equal(text("assistant", "> Dinner at seven?\n\nYes, at home"), "Dinner at seven? Yes, at home");
});

test("every kind reads as one bracketed line, like WeChat", () => {
  const preview = (kind: string, text = "") => spaceMessagePreview({ lastMessage: decodeLastMessage({ ...last, kind, text,
    sender: { kind: "person", id: "bob", name: "Bob" } }) as LastMessage }, true, reader)?.text;
  assert.equal(preview("voice", "Dinner at seven"), "Bob: [Voice] Dinner at seven");
  assert.equal(preview("voice"), "Bob: [Voice]");
  assert.equal(preview("file", "Quote.pdf, Notes.txt"), "Bob: [File] Quote.pdf, Notes.txt");
  assert.equal(preview("sticker", "🐱"), "Bob: [Sticker]");
  assert.equal(preview("call"), "Bob: [Call]");
  assert.equal(preview("failed"), "Bob: [Reply failed]");
  assert.equal(preview("stopped"), "Bob: [Reply stopped]");
  assert.equal(preview("a later kind", "words"), "Bob: [Message]", "an unknown kind is kept as a message, not dropped");
  const file = (name: string) => ({ type: "data-instant-file", data: { schemaVersion: 1, fileId: name, name, mediaType: "application/pdf", sizeBytes: 3 } });
  const synced = { id: "m", role: "user", sequence: 3, text: "", status: "completed", createdAt: today,
    author: { name: "Bob", userId: "bob", self: false }, parts: [file("Quote.pdf"), file("Notes.txt")] } as unknown as SyncMessage;
  assert.deepEqual([projectSyncedMessage(synced, reader, "Impo", "Alice", false)?.kind, projectSyncedMessage(synced, reader, "Impo", "Alice", false)?.text],
    ["file", "Quote.pdf, Notes.txt"]);
  const failed = { id: "f", role: "assistant", sequence: 4, text: "", status: "failed", createdAt: today, parts: [] } as unknown as SyncMessage;
  assert.equal(projectSyncedMessage(failed, reader, "Impo", "Alice", false)?.kind, "failed");
});
