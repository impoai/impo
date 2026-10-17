import test from "node:test";
import assert from "node:assert/strict";
import { ImpoClient } from "../src/api/client.ts";
import { ConversationController } from "../src/api/conversation.ts";
import {
  MemoryConversationCache,
  TolerantConversationCache,
  type ConversationCache,
} from "../src/api/conversation-cache.ts";
import type { Message } from "../src/api/types.ts";

const message = (sequence: number, status = "completed"): Message => ({
  id: `m${sequence}`,
  sequence,
  role: "assistant",
  text: `Message ${sequence}`,
  status,
  createdAt: "2026-10-08T00:00:00Z",
});

test("a stalled local cache cannot keep a cold chat blank or require reopening", async () => {
  const cache = new MemoryConversationCache();
  cache.latest = () => new Promise(() => {});
  const f = fixture(30, new TolerantConversationCache(cache, 10));
  try {
    await f.controller.refresh();
    assert.equal(f.controller.state.loading, false);
    assert.equal(f.controller.state.messages.length, 30);
    assert.equal(f.requests.length, 1);
    await f.controller.refresh();
    assert.equal(f.requests.length, 2);
  } finally {
    f.close();
  }
});

test("completed empty replies stay behind the recovery cursor until their content arrives", async () => {
  const f = fixture(1);
  f.messages[0] = {
    ...message(1),
    text: "",
    parts: [{ type: "text", text: "" }],
  };
  try {
    await f.controller.refresh();
    assert.equal(f.controller.state.recoveringEmpty, true);
    f.messages[0] = { ...message(1), text: "Restored reply" };
    await f.controller.refresh();
    assert.equal(f.requests.at(-1)!.searchParams.get("afterSequence"), "0");
    assert.equal(f.controller.state.messages[0].text, "Restored reply");
    assert.equal(f.controller.state.recoveringEmpty, false);
  } finally {
    f.close();
  }
});

test("blank-history recovery is bounded and a truly empty or tool-only history stays valid", async () => {
  const f = fixture(1);
  f.messages[0] = { ...message(1), text: "" };
  try {
    for (let attempt = 0; attempt < 5; attempt++) await f.controller.refresh();
    assert.equal(f.controller.state.recoveringEmpty, false);
    assert.equal(f.controller.state.connection, "offline");
    f.messages[0] = {
      ...message(1),
      text: "",
      parts: [
        {
          type: "dynamic-tool",
          toolName: "impo_publish_ui",
          state: "output-available",
        },
      ],
    };
    await f.controller.refresh();
    assert.equal(f.controller.state.recoveringEmpty, false);
    assert.equal(f.controller.state.connection, undefined);
  } finally {
    f.close();
  }
  const empty = fixture(0);
  try {
    await empty.controller.refresh();
    assert.equal(empty.controller.state.recoveringEmpty, false);
    assert.equal(empty.controller.state.connection, undefined);
  } finally {
    empty.close();
  }
});
function fixture(count: number, cache?: ConversationCache) {
  const messages = Array.from({ length: count }, (_, i) => message(i + 1));
  const requests: URL[] = [];
  let conversationId = "main";
  let olderGate: Promise<void> | undefined;
  let failOlder = false;
  const api = new ImpoClient(
    "alice",
    async () => "test",
    async (path) => {
      const url = new URL(String(path), "http://fixture");
      requests.push(url);
      const before = Number(url.searchParams.get("beforeSequence"));
      const after = Number(url.searchParams.get("afterSequence"));
      const backward = url.searchParams.has("beforeSequence");
      if (backward && before !== Number.MAX_SAFE_INTEGER) {
        if (failOlder)
          return Response.json(
            { error: { message: "Offline", code: "offline" } },
            { status: 503 },
          );
        await olderGate;
      }
      const eligible = messages.filter((m) =>
        backward ? m.sequence < before : m.sequence > after,
      );
      const page = backward ? eligible.slice(-50) : eligible.slice(0, 50);
      return Response.json({
        conversationId,
        messages: page,
        activeSubmissions: [],
        hasMore: eligible.length > 50,
        nextAfterSequence: page.at(-1)?.sequence ?? after,
        nextBeforeSequence: page[0]?.sequence ?? before,
      });
    },
  );
  const controller = new ConversationController(
    api,
    "/conversation",
    () => {},
    cache,
  );
  return {
    api,
    controller,
    requests,
    messages,
    replaceConversation: (id: string) => {
      conversationId = id;
      messages.length = 0;
    },
    delayOlder: (gate: Promise<void>) => {
      olderGate = gate;
    },
    failOlder: (value: boolean) => {
      failOlder = value;
    },
    close: () => {
      controller.close();
      api.close();
    },
  };
}

test("opening a long chat fetches only the newest page; older pages are explicit and deduplicated", async () => {
  const f = fixture(600);
  try {
    await f.controller.refresh();
    assert.equal(f.requests.length, 1);
    assert.equal(
      f.requests[0].searchParams.get("beforeSequence"),
      String(Number.MAX_SAFE_INTEGER),
    );
    assert.deepEqual(
      f.controller.state.messages.map((m) => m.sequence),
      Array.from({ length: 50 }, (_, i) => 551 + i),
    );
    assert.equal(f.controller.state.hasOlder, true);
    await Promise.all([f.controller.loadOlder(), f.controller.loadOlder()]);
    assert.equal(f.requests.length, 2);
    assert.equal(f.requests[1].searchParams.get("beforeSequence"), "551");
    assert.equal(f.controller.state.messages.length, 100);
    await f.controller.refresh();
    assert.equal(f.requests.at(-1)!.searchParams.get("afterSequence"), "600");
    assert.equal(f.controller.state.messages.length, 100);
  } finally {
    f.close();
  }
});

test("forward catch-up can span multiple pages without fetching unseen older history", async () => {
  const f = fixture(600);
  try {
    await f.controller.refresh();
    f.messages.push(...Array.from({ length: 105 }, (_, i) => message(601 + i)));
    await f.controller.refresh();
    assert.deepEqual(
      f.requests.slice(1).map((r) => r.searchParams.get("afterSequence")),
      ["600", "650", "700"],
    );
    assert.equal(f.controller.state.messages[0].sequence, 551);
    assert.equal(f.controller.state.messages.at(-1)!.sequence, 705);
    assert.equal(f.controller.state.messages.length, 155);
  } finally {
    f.close();
  }
});

test("late older pages preserve messages arriving during the read", async () => {
  const f = fixture(600);
  try {
    await f.controller.refresh();
    let release!: () => void;
    f.delayOlder(
      new Promise<void>((resolve) => {
        release = resolve;
      }),
    );
    const loading = f.controller.loadOlder();
    f.messages.push(message(601));
    await f.controller.refresh();
    release();
    await loading;
    assert.equal(f.controller.state.messages[0].sequence, 501);
    assert.equal(f.controller.state.messages.at(-1)!.sequence, 601);
    assert.equal(f.controller.state.messages.length, 101);
  } finally {
    f.close();
  }
});

test("an unfinished reply below the sync cursor is reread to recover its final text", async () => {
  const f = fixture(20);
  f.messages[9] = { ...message(10, "running"), text: "Partial" };
  try {
    await f.controller.refresh();
    f.messages[9] = {
      ...message(10),
      text: "Complete answer",
      parts: [{ type: "data-instant-file", id: "file" }],
    };
    await f.controller.refresh();
    assert.equal(f.requests[1].searchParams.get("afterSequence"), "9");
    assert.equal(
      f.controller.state.messages.find((m) => m.id === "m10")!.text,
      "Complete answer",
    );
    assert.equal(
      f.controller.state.messages.find((m) => m.id === "m10")!.parts!.length,
      1,
    );
    await f.controller.refresh();
    assert.equal(f.requests[2].searchParams.get("afterSequence"), "20");
  } finally {
    f.close();
  }
});

test("older-page errors keep the current chat and cursor for retry", async () => {
  const f = fixture(75);
  try {
    await f.controller.refresh();
    f.failOlder(true);
    await f.controller.loadOlder();
    assert.equal(f.controller.state.messages.length, 50);
    assert.equal(f.controller.state.olderError?.message, "Offline");
    f.failOlder(false);
    await f.controller.loadOlder();
    assert.equal(f.controller.state.messages.length, 75);
    assert.equal(f.controller.state.hasOlder, false);
    assert.equal(f.controller.state.olderError, undefined);
  } finally {
    f.close();
  }
});

test("closing a conversation fences a late older-page response", async () => {
  const f = fixture(75);
  await f.controller.refresh();
  let release!: () => void;
  f.delayOlder(
    new Promise<void>((resolve) => {
      release = resolve;
    }),
  );
  const loading = f.controller.loadOlder();
  // Let token acquisition reach the request before closing the account.
  await new Promise((resolve) => setTimeout(resolve, 0));
  f.close();
  release();
  await loading;
  assert.equal(f.controller.state.messages.length, 50);
});

test("a reopened chat shows the stored tail before any request and syncs only what is new", async () => {
  const cache = new MemoryConversationCache();
  const first = fixture(600, cache);
  await first.controller.refresh();
  first.close();
  const f = fixture(600, cache);
  try {
    f.messages.push(message(601), message(602));
    const states: number[] = [];
    f.controller.attach((state) => states.push(state.messages.length));
    await f.controller.refresh();
    // Attach reports the empty controller, the cache restores 50, then the sync adds two.
    assert.deepEqual(states.slice(0, 2), [0, 50]);
    assert.equal(f.requests.length, 1);
    assert.equal(f.requests[0].searchParams.get("afterSequence"), "600");
    assert.equal(f.controller.state.loading, false);
    assert.equal(f.controller.state.messages.length, 52);
    assert.equal(f.controller.state.hasOlder, true);
  } finally {
    f.close();
  }
});

test("older pages come from the cache when the device has them", async () => {
  const cache = new MemoryConversationCache();
  const first = fixture(120, cache);
  await first.controller.refresh();
  await first.controller.loadOlder();
  await first.controller.loadOlder();
  assert.equal(first.controller.state.hasOlder, false);
  first.close();
  const f = fixture(120, cache);
  try {
    await f.controller.refresh();
    assert.equal(f.controller.state.messages.length, 50);
    assert.equal(f.controller.state.hasOlder, true);
    await f.controller.loadOlder();
    await f.controller.loadOlder();
    assert.equal(f.controller.state.messages.length, 120);
    assert.equal(f.controller.state.hasOlder, false);
    // Only the forward sync touched the server.
    assert.equal(f.requests.length, 1);
    assert.equal(f.requests[0].searchParams.get("afterSequence"), "120");
  } finally {
    f.close();
  }
});

test("unfinished replies are never stored and are reread on the next open", async () => {
  const cache = new MemoryConversationCache();
  const first = fixture(20, cache);
  first.messages[19] = { ...message(20, "running"), text: "Partial" };
  await first.controller.refresh();
  first.close();
  assert.equal(await cache.newestSequence(), 19);
  const f = fixture(20, cache);
  try {
    f.messages[19] = { ...message(20), text: "Complete answer" };
    await f.controller.refresh();
    assert.equal(f.requests[0].searchParams.get("afterSequence"), "19");
    assert.equal(
      f.controller.state.messages.find((m) => m.id === "m20")!.text,
      "Complete answer",
    );
    assert.equal(await cache.newestSequence(), 20);
  } finally {
    f.close();
  }
});

test("a replaced conversation resets the cache and starts from the newest page", async () => {
  const cache = new MemoryConversationCache();
  const first = fixture(60, cache);
  await first.controller.refresh();
  first.close();
  const f = fixture(60, cache);
  try {
    f.replaceConversation("fresh");
    f.messages.push(message(1), message(2));
    await f.controller.refresh();
    assert.deepEqual(
      f.requests.map((r) =>
        r.searchParams.has("afterSequence")
          ? `after=${r.searchParams.get("afterSequence")}`
          : "newest",
      ),
      ["after=60", "newest"],
    );
    assert.deepEqual(
      f.controller.state.messages.map((m) => m.sequence),
      [1, 2],
    );
    assert.equal(f.controller.state.hasOlder, false);
    assert.equal(await cache.conversationId(), "fresh");
    assert.equal(await cache.newestSequence(), 2);
  } finally {
    f.close();
  }
});

test("the start of the conversation is final even when the cache cannot keep metadata", async () => {
  // A cache whose metadata writes are lost (storage unavailable) must not
  // leave "older messages" available forever at the top of the chat.
  class Amnesiac extends MemoryConversationCache {
    async setReachedStart() {}
  }
  const f = fixture(120, new Amnesiac());
  try {
    await f.controller.refresh();
    await f.controller.loadOlder();
    await f.controller.loadOlder();
    assert.equal(f.controller.state.messages.length, 120);
    assert.equal(f.controller.state.hasOlder, false);
    const requests = f.requests.length;
    await f.controller.loadOlder();
    assert.equal(f.requests.length, requests);
  } finally {
    f.close();
  }
});

test("returning to a conversation clears a stale older-page error so scrolling loads again", async () => {
  const f = fixture(120);
  try {
    await f.controller.refresh();
    f.failOlder(true);
    await f.controller.loadOlder();
    assert.ok(f.controller.state.olderError);
    f.controller.detach();
    let seen: Error | undefined = new Error("unset");
    f.controller.attach((state) => (seen = state.olderError));
    assert.equal(seen, undefined);
    f.failOlder(false);
    await f.controller.loadOlder();
    assert.equal(f.controller.state.messages.length, 100);
  } finally {
    f.close();
  }
});

test("a delayed acceptance preserves the original persisted submission timestamp", () => {
  const f = fixture(0);
  const createdAt = "2026-10-15T23:59:59-07:00";
  try {
    f.controller.accepted(
      { messageId: "submitted", submissionId: "run" },
      "Draft before midnight",
      createdAt,
    );
    assert.equal(
      f.controller.state.messages.find((m) => m.id === "submitted")?.createdAt,
      createdAt,
    );
    f.controller.accepted(
      { messageId: "submitted", submissionId: "run" },
      "Retry",
      "2026-10-16T00:01:00-07:00",
    );
    assert.equal(
      f.controller.state.messages.find((m) => m.id === "submitted")?.createdAt,
      createdAt,
    );
  } finally {
    f.close();
  }
});
