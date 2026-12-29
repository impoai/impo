import test from "node:test";
import assert from "node:assert/strict";
import { ImpoClient } from "../src/api/client.ts";
import { ConversationController } from "../src/api/conversation.ts";
import {
  MemoryConversationCache,
  PAGE_SIZE,
  TolerantConversationCache,
  type ConversationCache,
} from "../src/api/conversation-cache.ts";
import { MessageSync } from "../src/api/message-sync.ts";
import { MainChatWindow } from "../src/api/main-chat-window.ts";
import type { StoredSpace } from "../src/api/message-sync-types.ts";
import { awaitingOpeningHistory, ConversationFeed } from "../src/conversation-view.ts";
import { openingAnchor } from "../src/read-state-logic.ts";
import type { Message, MessageAuthor } from "../src/api/types.ts";

const message = (sequence: number, status = "completed"): Message => ({
  id: `m${sequence}`,
  sequence,
  role: "assistant",
  text: `Message ${sequence}`,
  status,
  createdAt: "2026-10-08T00:00:00Z",
});
test("older terminal cache rows gain client identity without rewriting content or losing it on an older-server read", async () => {
  const cache = new MemoryConversationCache();
  const original = { ...message(7), role: "user", parts: [{ type: "data-original", data: "immutable" }] };
  await cache.store([original]);
  await cache.store([{ ...original, text: "Changed", parts: [], status: "failed", clientMessageId: "original-intent" }]);
  assert.deepEqual((await cache.latest())[0], { ...original, clientMessageId: "original-intent" });
  await cache.store([{ ...original, clientMessageId: "conflicting-intent" }]);
  await cache.store([original]);
  assert.equal((await cache.latest())[0].clientMessageId, "original-intent");
  const other = new MemoryConversationCache(); await other.store([original]);
  await other.store([{ ...original, id: "different-server-row", clientMessageId: "foreign-intent" }]);
  assert.equal((await other.latest())[0].clientMessageId, undefined);
});

test("a retained hidden chat catches up once on visible reattachment without losing loaded history", async () => {
  const f = fixture(3);
  try {
    await f.controller.refresh();
    const reads = f.requests.length;
    f.controller.detach();
    f.messages.push(message(4), message(5));
    for (let n = 0; n < 4; n++) f.controller.changed();
    assert.equal(f.requests.length, reads, "hidden notices do not fetch");
    assert.equal(f.controller.state.messages.length, 3);
    f.controller.attach(() => {});
    // Chat's visible effect reconnects the observer, then explicitly refreshes.
    await f.controller.refresh();
    assert.equal(f.requests.length, reads + 1);
    assert.deepEqual(
      f.controller.state.messages.map((item) => item.sequence),
      [1, 2, 3, 4, 5],
    );
    // The newest stored page (1-3) is read again with what is new.
    assert.equal(f.requests.at(-1)!.searchParams.get("afterSequence"), "0");
  } finally {
    f.close();
  }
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
          toolName: "impo_remember",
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
  let readGate: Promise<void> | undefined;
  let failReads = false;
  const api = new ImpoClient(
    "alice",
    async () => "test",
    async (path) => {
      const url = new URL(String(path), "http://fixture");
      requests.push(url);
      const before = Number(url.searchParams.get("beforeSequence"));
      const after = Number(url.searchParams.get("afterSequence"));
      const backward = url.searchParams.has("beforeSequence");
      await readGate;
      if (failReads)
        return Response.json(
          { error: { message: "Offline", code: "offline" } },
          { status: 503 },
        );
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
    delayReads: (gate: Promise<void>) => {
      readGate = gate;
    },
    failReads: (value: boolean) => {
      failReads = value;
    },
    close: () => {
      controller.close();
      api.close();
    },
  };
}

test("a first group message remains visible when the initial history read is still pending", async () => {
  const f = fixture(0);
  let release!: () => void;
  f.delayReads(new Promise<void>((resolve) => { release = resolve; }));
  try {
    const initial = f.controller.refresh();
    assert.equal(f.controller.state.loading, true);
    f.controller.acceptedGroupMessage({ messageId: "m1", sequence: 1, text: "Hello" }, message(1).createdAt);
    assert.deepEqual(f.controller.state.messages.map((row) => row.text), ["Hello"]);
    release();
    await initial;
    assert.deepEqual(f.controller.state.messages.map((row) => row.text), ["Hello"]);
  } finally {
    release();
    f.close();
  }
});

test("group receipts appear during a stale history read and merge by server sequence", async () => {
  const f = fixture(1);
  try {
    await f.controller.refresh();
    const staleRead = f.controller.refresh();
    const createdAt = "2026-10-08T01:00:00Z";
    const parts = [{ type: "data-instant-file", data: { fileId: "upload_photo" } }];
    f.controller.acceptedGroupMessage(
      { messageId: "m2", sequence: 2, text: "Transcribed group message" },
      createdAt,
      parts,
      undefined,
      "client-photo",
    );
    assert.deepEqual(f.controller.state.messages.at(-1), {
      id: "m2", sequence: 2, role: "user", text: "Transcribed group message",
      status: "completed", createdAt, parts, clientMessageId: "client-photo",
    });
    assert.deepEqual(f.controller.state.active, []);

    f.controller.acceptedGroupMessage({ messageId: "m4", sequence: 4, text: "Next" }, createdAt);
    await staleRead;
    assert.deepEqual(f.controller.state.messages.map((m) => m.id), ["m1", "m2", "m4"]);

    const first = { ...f.controller.state.messages[1], author: { name: "Bob", self: true } };
    const peer = { ...message(3), role: "user", author: { name: "Alice", self: false } };
    f.messages.push(first, peer, { ...message(4), role: "user", text: "Next" });
    await f.controller.refresh();
    assert.deepEqual(f.controller.state.messages.map((m) => m.id), ["m1", "m2", "m3", "m4"]);
    assert.deepEqual(f.controller.state.messages[1], first);
    assert.equal(f.requests.at(-1)?.searchParams.get("afterSequence"), "0");
  } finally {
    f.close();
  }
});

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
    assert.equal(f.requests.at(-1)!.searchParams.get("afterSequence"), "590");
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
      ["590", "640", "690"],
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
    assert.equal(f.requests[2].searchParams.get("afterSequence"), "10");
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
    // Attach reports the empty controller, the cache restores a page, then the sync adds two.
    assert.deepEqual(states.slice(0, 2), [0, PAGE_SIZE]);
    assert.equal(f.requests.length, 1);
    assert.equal(f.requests[0].searchParams.get("afterSequence"), "590");
    assert.equal(f.controller.state.loading, false);
    assert.equal(f.controller.state.messages.length, PAGE_SIZE + 2);
    assert.equal(f.controller.state.hasOlder, true);
  } finally {
    f.close();
  }
});

test("a confirmed empty chat is visible on reopen while the newest page is pending", async () => {
  const cache = new MemoryConversationCache();
  const first = fixture(0, cache);
  try {
    await first.controller.refresh();
    assert.equal(await cache.confirmedEmpty(), true);
  } finally {
    first.close();
  }
  const reopened = fixture(0, cache);
  const other = fixture(0);
  let release!: () => void;
  const gate = new Promise<void>((resolve) => { release = resolve; });
  try {
    reopened.delayReads(gate);
    other.delayReads(gate);
    reopened.messages.push(message(1));
    const reads = [reopened.controller.refresh(), other.controller.refresh()];
    await new Promise<void>((resolve) => setImmediate(resolve));
    assert.equal(reopened.requests.length, 1);
    assert.equal(reopened.requests[0].searchParams.has("afterSequence"), false);
    assert.equal(reopened.controller.state.loading, false);
    assert.equal(reopened.controller.state.conversationId, "main");
    assert.deepEqual(reopened.controller.state.messages, []);
    assert.equal(other.controller.state.loading, true);
    release();
    await Promise.all(reads);
    assert.deepEqual(reopened.controller.state.messages, [message(1)]);
    assert.equal(await cache.confirmedEmpty(), false);
  } finally {
    release();
    reopened.close();
    other.close();
  }
});

test("a history with an unstorable message does not become a kept empty chat", async () => {
  const cache = new MemoryConversationCache();
  const f = fixture(1, cache);
  try {
    f.messages[0] = message(1, "in_progress");
    await f.controller.refresh();
    assert.deepEqual(await cache.latest(), []);
    assert.equal(await cache.reachedStart(), true);
    assert.equal(await cache.confirmedEmpty(), false);
  } finally {
    f.close();
  }
});

test("a Group message receipt clears the kept empty state while history is pending", async () => {
  const cache = new MemoryConversationCache();
  const f = fixture(0, cache);
  let release!: () => void;
  try {
    await f.controller.refresh();
    assert.equal(await cache.confirmedEmpty(), true);
    f.delayReads(new Promise<void>((resolve) => { release = resolve; }));
    const pending = f.controller.refresh();
    f.controller.acceptedGroupMessage({ messageId: "m1", sequence: 1, text: "Hello" }, message(1).createdAt);
    assert.equal(await cache.confirmedEmpty(), false);
    release();
    await pending;
    assert.equal(await cache.confirmedEmpty(), false);
  } finally {
    release?.();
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
    assert.equal(f.controller.state.messages.length, PAGE_SIZE);
    assert.equal(f.controller.state.hasOlder, true);
    const shownAtRead: number[] = [];
    while (f.controller.state.hasOlder) {
      const reads = f.requests.length;
      await f.controller.loadOlder();
      // The page shows from the cache before its one author read answers.
      shownAtRead.push(f.controller.state.messages.length);
      assert.ok(f.requests.length <= reads + 1);
    }
    await settle();
    assert.equal(f.controller.state.messages.length, 120);
    assert.equal(f.controller.state.hasOlder, false);
    assert.deepEqual(shownAtRead.slice(0, 2), [20, 30]);
    // The forward sync from the newest stored page, then one author read per older page opened.
    assert.equal(f.requests[0].searchParams.get("afterSequence"), "110");
    assert.deepEqual(
      f.requests
        .slice(1)
        .map((r) => Number(r.searchParams.get("beforeSequence")))
        .sort((a, b) => b - a),
      Array.from({ length: 11 }, (_, i) => 111 - 10 * i),
    );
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
    assert.equal(f.requests[0].searchParams.get("afterSequence"), "9");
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
      ["after=50", "newest"],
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

const settle = () => new Promise((resolve) => setTimeout(resolve, 20));
const outsider = {
  kind: "member" as const,
  userId: "user-outsider",
  name: "QA Outsider",
  imageUrl: "https://img.example/o",
  self: false,
};
const former = { kind: "member" as const, userId: null, name: "Former member", imageUrl: null, self: false };
const said = (sequence: number, author: MessageAuthor = outsider): Message => ({
  ...message(sequence),
  role: "user",
  text: `Said ${sequence}`,
  author,
});

test("F11: a deleted member's name leaves the newest stored page on the next read and an older cached page when it is opened", async () => {
  const cache = new MemoryConversationCache();
  const first = fixture(30, cache);
  first.messages[14] = said(15);
  first.messages[24] = said(25);
  await first.controller.refresh();
  first.close();
  // contracts/family.md, Account deletion: the server now answers "Former member" for both messages.
  const f = fixture(30, cache);
  f.messages[14] = said(15, former);
  f.messages[24] = said(25, former);
  try {
    await f.controller.refresh();
    assert.equal(f.requests[0].searchParams.get("afterSequence"), "20");
    const shown = (id: string) => f.controller.state.messages.find((m) => m.id === id);
    assert.deepEqual(shown("m25")!.author, former);
    // Below the newest stored page: shown from the cache as stored, then read once.
    await f.controller.loadOlder();
    assert.equal(f.controller.state.messages[0].sequence, 11);
    await settle();
    assert.equal(f.requests[1].searchParams.get("beforeSequence"), "21");
    assert.deepEqual(shown("m15")!.author, former);
    const stored = (await cache.latest(30)).find((m) => m.id === "m15")!;
    assert.deepEqual(stored.author, former);
    assert.equal(stored.text, "Said 15", "stored content is never rewritten");
  } finally {
    f.close();
  }
});

test("a cache rewrite changes only the author, and a failed author read keeps the cached page", async () => {
  const cache = new MemoryConversationCache();
  await cache.store([said(1)]);
  await cache.store([{ ...said(1, former), text: "Changed" }]);
  const [stored] = await cache.latest();
  assert.deepEqual(stored.author, former);
  assert.equal(stored.text, "Said 1");
  const { author: _, ...withoutAuthor } = said(1);
  await cache.store([withoutAuthor]);
  assert.equal((await cache.latest())[0].author, undefined);
  await cache.reset();
  const first = fixture(30, cache);
  await first.controller.refresh();
  first.close();
  const f = fixture(30, cache);
  try {
    await f.controller.refresh();
    f.failOlder(true);
    await f.controller.loadOlder();
    await settle();
    assert.equal(f.requests.at(-1)!.searchParams.get("beforeSequence"), "21");
    assert.equal(f.controller.state.messages.length, 20);
    assert.equal(f.controller.state.olderError, undefined, "a failed author read is not an older-page error");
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

test("a reopened conversation is behind the server until the read after the attach ends", async () => {
  const f = fixture(3);
  try {
    assert.equal(f.controller.state.catchingUp, true);
    await f.controller.refresh();
    assert.equal(f.controller.state.catchingUp, false);
    f.controller.detach();
    assert.equal(f.controller.state.catchingUp, true);
    assert.equal(f.controller.state.messages.length, 3, "the kept history stays");
    f.messages.push(message(4));
    const seen: { catchingUp?: boolean; messages: number }[] = [];
    f.controller.attach((state) =>
      seen.push({
        catchingUp: state.catchingUp,
        messages: state.messages.length,
      }),
    );
    assert.deepEqual(seen, [{ catchingUp: true, messages: 3 }]);
    await f.controller.refresh();
    assert.equal(f.controller.state.catchingUp, false);
    assert.deepEqual(seen.at(-1), { catchingUp: false, messages: 4 });
    assert.equal(
      seen.find((state) => !state.catchingUp)?.messages,
      4,
      "the new message is there when the catch-up ends",
    );
  } finally {
    f.close();
  }
});

test("a read that began before the view left does not end the next view's catch-up", async () => {
  const f = fixture(2);
  try {
    await f.controller.refresh();
    let release = () => {};
    f.delayReads(
      new Promise<void>((resolve) => {
        release = resolve;
      }),
    );
    const early = f.controller.refresh();
    f.controller.detach();
    f.controller.attach(() => {});
    const asked = f.controller.refresh();
    f.messages.push(message(3));
    release();
    await early;
    await asked;
    assert.equal(f.controller.state.catchingUp, true);
    await settle();
    assert.equal(f.controller.state.catchingUp, false);
    assert.equal(f.controller.state.messages.length, 3);
  } finally {
    f.close();
  }
});

test("a failed read leaves a reopened conversation behind the server", async () => {
  const f = fixture(2);
  try {
    await f.controller.refresh();
    f.controller.detach();
    f.controller.attach(() => {});
    f.failReads(true);
    await f.controller.refresh();
    assert.equal(f.controller.state.catchingUp, true);
    assert.equal(f.controller.state.messages.length, 2);
    f.failReads(false);
    await f.controller.refresh();
    assert.equal(f.controller.state.catchingUp, false);
  } finally {
    f.close();
  }
});

test("a read that ends after the view left does not mark the kept history as current", async () => {
  const f = fixture(2);
  try {
    let release = () => {};
    f.delayReads(
      new Promise<void>((resolve) => {
        release = resolve;
      }),
    );
    const read = f.controller.refresh();
    f.controller.detach();
    release();
    await read;
    assert.equal(f.controller.state.catchingUp, true);
  } finally {
    f.close();
  }
});

test("a refresh during an unread seek shows the expanded window before the seek finishes", async (t) => {
  const api = new ImpoClient("alice", async () => "test", undefined, "/api/v1", "group");
  const sync = new MessageSync(api, async () => undefined);
  const space: StoredSpace = {
    ownerId: "group", kind: "family", name: "Group", role: "member", membershipId: "grant",
    conversationId: "chat", lastReadSequence: 80, unreadCount: 100, newestUnreadSequence: 500,
    active: [], gaps: [], ready: true, imported: true,
  };
  let revision = 1;
  let publish = () => {};
  let first = 0;
  let releaseRefresh!: () => void;
  const blocked = new Promise<void>((resolve) => { releaseRefresh = resolve; });
  let starting!: () => void;
  const seeking = new Promise<void>((resolve) => { starting = resolve; });
  t.mock.method(sync, "subscribe", (listener: () => void) => {
    publish = listener;
    return () => { publish = () => {}; };
  });
  t.mock.method(sync, "getSnapshot", () => ({
    phase: "syncing", revision, spaces: revision > 1 ? [space] : [], complete: revision > 1, confirmed: false,
  }));
  t.mock.method(sync, "space", () => revision > 1 ? space : undefined);
  t.mock.method(sync, "wakeIfIdle", () => {});
  t.mock.method(sync, "refreshAuthors", () => Promise.resolve());
  t.mock.method(sync, "omittedHistory", async () => ({ afterSequence: 130, beforeSequence: 451 }));
  t.mock.method(sync, "read", async (_owner: string, from?: number) => {
    if (from === 81) {
      if (revision === 2) starting();
      else await blocked;
    }
    return { space, messages: [message(from ?? 451), message(500)], deleted: [], hasOlder: true };
  });
  const view = new MainChatWindow(sync, "group", ({ window }) => {
    if (window) first = window.messages[0].sequence;
  });
  try {
    view.attach();
    assert.equal(view.local, true);
    revision++;
    publish();
    await new Promise<void>((resolve) => setImmediate(resolve));
    assert.equal(first, 451);
    const opened = view.openUnread(80).then(() => first);
    await seeking;
    revision++;
    publish();
    await new Promise<void>((resolve) => setImmediate(resolve));
    releaseRefresh();
    assert.equal(await opened, 81);
  } finally {
    view.detach();
    sync.close();
  }
});

test("the kept Group window opens before network reconciliation and clears on revocation", async (t) => {
  const api = new ImpoClient("alice", async () => "test", undefined, "/api/v1", "group");
  const sync = new MessageSync(api, async () => undefined);
  const space: StoredSpace = {
    ownerId: "group", kind: "family", name: "Group", role: "member", membershipId: "grant",
    conversationId: "chat", lastReadSequence: 3, unreadCount: 0,
    active: [], gaps: [], ready: true, imported: true,
  };
  const messages = [message(2), message(3)];
  let finishLocal!: () => void;
  const local = new Promise<void>((resolve) => { finishLocal = resolve; });
  let finishSync!: () => void;
  const fetched = new Promise<void>((resolve) => { finishSync = resolve; });
  let confirmed = false;
  let publish = () => {};
  t.mock.method(sync, "subscribe", (listener: () => void) => {
    publish = listener;
    return () => { publish = () => {}; };
  });
  t.mock.method(sync, "getSnapshot", () => ({
    phase: confirmed ? "current" : "syncing",
    revision: confirmed ? 2 : 1,
    spaces: confirmed ? [] : [space],
    complete: true,
    confirmed,
  }));
  t.mock.method(sync, "space", () => confirmed ? undefined : space);
  t.mock.method(sync, "revoked", () => confirmed);
  t.mock.method(sync, "read", async () => {
    await local;
    return { space, messages, deleted: [], hasOlder: false };
  });
  t.mock.method(sync, "wakeIfIdle", () => {});
  t.mock.method(sync, "refreshAuthors", () => Promise.resolve());
  const controller = new ConversationController(api, "/conversation", () => {});
  const feed = new ConversationFeed(controller.state);
  let showKept!: () => void;
  const ready = new Promise<void>((resolve) => { showKept = resolve; });
  const stop = feed.subscribeSummary(() => {
    if (feed.getSummary().hasMessages) showKept();
  });
  try {
    controller.useMainChatSync(sync);
    controller.attach(feed.set);
    assert.equal(feed.getSummary().loading, true);
    void fetched.then(() => {
      confirmed = true;
      publish();
    });

    finishLocal();
    await ready;
    const opening = feed.get();
    assert.equal(opening.catchingUp, true);
    assert.equal(feed.getSummary().loading, false);
    assert.equal(feed.getSummary().keptReadSequence, 3);
    assert.deepEqual(opening.entries.map((entry) => entry.server?.id), ["m2", "m3"]);
    assert.deepEqual(openingAnchor(opening.messages, 3, false, 0, awaitingOpeningHistory(opening)), { kind: "bottom" });
    assert.deepEqual(openingAnchor(opening.messages, 2, false, 0, awaitingOpeningHistory(opening)),
      { kind: "message", id: "m3", index: 1 });

    finishSync();
    await fetched;
    assert.deepEqual(feed.get().messages, []);
    assert.equal(feed.getSummary().keptReadSequence, undefined);
  } finally {
    stop();
    controller.close();
    sync.close();
  }
});
