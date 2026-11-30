import test from "node:test";
import assert from "node:assert/strict";
import type { Message } from "../src/api/types.ts";

const values = new Map<string, string>();
Object.assign(globalThis, {
  window: new EventTarget(),
  localStorage: {
    getItem: (key: string) => values.get(key) ?? null,
    setItem: (key: string, value: string) => values.set(key, value),
    removeItem: (key: string) => values.delete(key),
  },
});
const { debugMode, debugTapCounter } = await import("../src/debug-mode.ts");
const { ImpoClient } = await import("../src/api/client.ts");
const { ConversationController } = await import("../src/api/conversation.ts");
const { MemoryConversationCache } = await import(
  "../src/api/conversation-cache.ts"
);

test("seven taps within two seconds of each other switch Debug mode", (t) => {
  values.clear();
  let now = 10_000;
  t.mock.method(Date, "now", () => now);
  const tap = debugTapCounter();
  for (let i = 0; i < 6; i++, now += 1500) assert.equal(tap(), undefined);
  now += 1000; // a pause longer than two seconds starts the count again
  for (let i = 0; i < 6; i++, now += 100) assert.equal(tap(), undefined);
  assert.equal(tap(), true);
  assert.equal(debugMode.enabled(), true);
  for (let i = 0; i < 6; i++) assert.equal(tap(), undefined);
  assert.equal(tap(), false);
  assert.equal(debugMode.enabled(), false);
});

test("conversation reads ask for usage only while Debug mode is on", async () => {
  values.clear();
  const paths: string[] = [];
  const api = new ImpoClient(
    "account",
    async () => "token",
    async (input) => {
      paths.push(String(input));
      return Response.json({
        conversationId: "c",
        messages: [],
        hasMore: false,
      });
    },
  );
  await api.history("/conversation");
  debugMode.setEnabled(true);
  await api.history("/tasks/t/conversation", undefined, { afterSequence: 4 });
  debugMode.setEnabled(false);
  assert.deepEqual(paths, [
    `/api/v1/conversation?beforeSequence=${Number.MAX_SAFE_INTEGER}&limit=10`,
    "/api/v1/tasks/t/conversation?afterSequence=4&limit=10&usage=true",
  ]);
});

test("Debug mode hydrates cached Main Chat and task replies, including older cached pages", async () => {
  for (const path of ["/conversation", "/tasks/t/conversation"]) {
    values.clear();
    const usage = {
      model: "test-model",
      inputTokens: 1200,
      cachedInputTokens: 800,
      outputTokens: 100,
      reasoningTokens: 20,
      credits: 2,
      costUsd: 0.02,
    };
    const messages: Message[] = Array.from({ length: 30 }, (_, i) => ({
      id: `m${i + 1}`,
      role: i % 2 ? "assistant" : "user",
      sequence: i + 1,
      text: `Message ${i + 1}`,
      status: "completed",
      createdAt: "2026-10-29T00:00:00Z",
    }));
    const cache = new MemoryConversationCache();
    await cache.setConversationId("c");
    await cache.setReachedStart(true);
    await cache.store(messages);
    const requests: URL[] = [];
    const api = new ImpoClient(
      "account",
      async () => "token",
      async (input) => {
        const url = new URL(String(input), "http://fixture");
        requests.push(url);
        const after = Number(url.searchParams.get("afterSequence"));
        const page = messages.filter((m) => m.sequence > after).slice(0, 10);
        return Response.json({
          conversationId: "c",
          messages: page.map((m) =>
            m.role === "assistant" && url.searchParams.has("usage")
              ? { ...m, usage }
              : m,
          ),
          activeSubmissions: [],
          hasMore: after + 10 < 30,
          nextAfterSequence: page.at(-1)?.sequence ?? after,
          nextBeforeSequence: page[0]?.sequence ?? 31,
        });
      },
    );
    const controller = new ConversationController(api, path, () => {}, cache);
    try {
      await controller.refresh();
      // The newest stored page (21-30) is read again (contracts/conversation-cache.md).
      assert.equal(requests.at(-1)!.searchParams.get("afterSequence"), "20");
      assert.equal(
        controller.state.messages.some((m) => m.usage),
        false,
      );
      debugMode.setEnabled(true);
      await controller.refresh();
      assert.equal(requests.at(-1)!.searchParams.get("afterSequence"), "20");
      assert.equal(controller.state.messages.filter((m) => m.usage).length, 5);
      assert.deepEqual(controller.state.messages.at(-1)!.usage, usage);
      // The immutable cache still contains the original content without debug metadata.
      assert.equal(
        (await cache.latest()).some((m) => m.usage),
        false,
      );
      await controller.loadOlder();
      // loadOlder starts usage recovery; wait for its emitted state, without a UI test.
      for (
        let i = 0;
        i < 50 && !controller.state.messages.find((m) => m.id === "m12")?.usage;
        i++
      )
        await new Promise((resolve) => setTimeout(resolve, 5));
      assert.deepEqual(
        controller.state.messages.find((m) => m.id === "m12")?.usage,
        usage,
      );
      debugMode.setEnabled(false);
      await controller.refresh();
      assert.equal(requests.at(-1)!.searchParams.has("usage"), false);
    } finally {
      controller.close();
      api.close();
      values.clear();
    }
  }
});

test("missing provider usage is not fetched repeatedly while Debug mode stays on", async () => {
  values.clear();
  debugMode.setEnabled(true);
  const message: Message = {
    id: "reply",
    role: "assistant",
    sequence: 1,
    text: "Reply",
    status: "completed",
    createdAt: "2026-10-29T00:00:00Z",
  };
  // The reply sits below the newest stored page (2-11), which every refresh reads again anyway.
  const later: Message[] = Array.from({ length: 10 }, (_, i) => ({
    id: `said-${i + 2}`,
    role: "user",
    sequence: i + 2,
    text: "Hi",
    status: "completed",
    createdAt: "2026-10-29T00:00:00Z",
  }));
  const cache = new MemoryConversationCache();
  await cache.store([message, ...later]);
  const cursors: number[] = [];
  const api = new ImpoClient(
    "account",
    async () => "token",
    async (input) => {
      const url = new URL(String(input), "http://fixture");
      const after = Number(url.searchParams.get("afterSequence"));
      if (url.searchParams.has("afterSequence")) cursors.push(after);
      return Response.json({
        conversationId: "c",
        messages: !url.searchParams.has("afterSequence")
          ? [message]
          : [message, ...later].filter((m) => m.sequence > after),
        activeSubmissions: [],
        hasMore: false,
        nextAfterSequence: 11,
        nextBeforeSequence: 1,
      });
    },
  );
  const controller = new ConversationController(
    api,
    "/conversation",
    () => {},
    cache,
  );
  try {
    await controller.refresh();
    // Opening the cached older page asks once for its usage.
    await controller.loadOlder();
    for (let i = 0; i < 50 && cursors.length < 2; i++)
      await new Promise((resolve) => setTimeout(resolve, 5));
    await controller.refresh();
    await controller.refresh();
    assert.deepEqual(cursors, [1, 0, 1, 1]);
  } finally {
    controller.close();
    api.close();
    values.clear();
  }
});
