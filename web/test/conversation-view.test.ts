import test from "node:test";
import assert from "node:assert/strict";
import {
  ConversationFeed,
  conversationSummary,
} from "../src/conversation-view.ts";
import type { ConversationState } from "../src/api/conversation.ts";
import type { Message } from "../src/api/types.ts";

const message = (sequence: number, status: string, text = "hi"): Message =>
  ({
    id: `m${sequence}`,
    sequence,
    role: "assistant",
    status,
    text,
    createdAt: "2026-10-28T10:00:00Z",
  }) as Message;
const state = (messages: Message[], active: string[] = []): ConversationState => ({
  messages,
  active,
  entries: [],
  event: "open",
  loading: false,
  hasOlder: false,
  loadingOlder: false,
});

test("a streaming delta keeps the same summary object", () => {
  const first = conversationSummary(state([message(1, "completed"), message(2, "streaming", "Hel")], ["s"]));
  const next = conversationSummary(state([message(1, "completed"), message(2, "streaming", "Hello")], ["s"]), first);
  assert.equal(next, first);
  assert.equal(first.newestFinished, 1);
  assert.equal(first.working, true);
});

test("a finished reply changes the summary", () => {
  const first = conversationSummary(state([message(1, "completed"), message(2, "streaming")], ["s"]));
  const next = conversationSummary(state([message(1, "completed"), message(2, "completed")]), first);
  assert.notEqual(next, first);
  assert.equal(next.newestFinished, 2);
  assert.equal(next.working, false);
});

test("the feed notifies only for a new state", () => {
  const initial = state([]);
  const feed = new ConversationFeed(initial);
  let calls = 0;
  const stop = feed.subscribe(() => calls++);
  feed.set(initial);
  feed.set(state([message(1, "completed")]));
  stop();
  feed.set(state([]));
  assert.equal(calls, 1);
});
