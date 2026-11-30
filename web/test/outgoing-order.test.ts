import assert from "node:assert/strict";
import test from "node:test";
import type { Message } from "../src/api/types";
import { splitAfterOutgoing } from "../src/outgoing-order";

const row = (id: string, role: Message["role"], sequence: number, status = "completed") =>
  ({ id, role, sequence, status, text: id, createdAt: "2026-11-29T00:00:00Z" }) as Message;
const ids = (messages: Message[]) => messages.map((message) => message.id);

test("a reply that arrives after a message was sent waits below that message", () => {
  const { listed, held } = splitAfterOutgoing([row("hi", "user", 1), row("hello", "assistant", 2), row("reply", "assistant", 3, "streaming")], 2);
  assert.deepEqual(ids(listed), ["hi", "hello"]);
  assert.deepEqual(ids(held), ["reply"]);
});

test("an older reply still streaming when the person sends again stays above the new message", () => {
  const { listed, held } = splitAfterOutgoing([row("ask", "user", 1), row("old reply", "assistant", 2, "streaming")], 2);
  assert.deepEqual(ids(listed), ["ask", "old reply"]);
  assert.deepEqual(held, []);
});

test("with nothing in flight every message is listed", () => {
  const { listed, held } = splitAfterOutgoing([row("a", "user", 1), row("b", "assistant", 2)], undefined);
  assert.deepEqual(ids(listed), ["a", "b"]);
  assert.deepEqual(held, []);
});

test("on equal sequences the person's message comes before the reply's guessed place", () => {
  const { listed } = splitAfterOutgoing([row("reply", "assistant", 5, "streaming"), row("question", "user", 5)], undefined);
  assert.deepEqual(ids(listed), ["question", "reply"]);
});
