import test from "node:test";
import assert from "node:assert/strict";
import {
  NoticeBatch,
  SseParser,
  applyNotice,
  backoffDelay,
  conversationPathFor,
  eventsPath,
  parseNotice,
  parsePersonEvent,
  queryKeysFor,
  refetchResources,
  type PersonEvent,
  type Refetch,
} from "../src/api/sync-logic";
import { SyncStream } from "../src/api/sync";
import { ImpoClient } from "../src/api/client";

test("SSE framing joins split chunks, skips keepalive comments and handles CRLF", () => {
  const parser = new SseParser();
  assert.deepEqual(parser.push("event: version\nda"), []);
  assert.deepEqual(parser.push('ta: {"version":124}\n\n: keepalive\n\n'), [
    { event: "version", data: '{"version":124}' },
  ]);
  assert.deepEqual(
    parser.push('event: changed\r\ndata: {"version":125,\r\ndata: "resources":[]}\r'),
    [],
  );
  assert.deepEqual(parser.push("\n\r\n"), [
    { event: "changed", data: '{"version":125,\n"resources":[]}' },
  ]);
});

test("notices parse version and changed events and ignore the rest", () => {
  assert.deepEqual(parseNotice({ event: "version", data: '{"version":3}' }), {
    kind: "version",
    version: 3,
  });
  assert.deepEqual(
    parseNotice({
      event: "changed",
      data: '{"version":4,"resources":["deviceInvocations"],"deviceId":"d1"}',
    }),
    { kind: "changed", version: 4, resources: ["deviceInvocations"], deviceId: "d1" },
  );
  assert.equal(parseNotice({ event: "message", data: '{"version":1}' }), undefined);
  assert.equal(parseNotice({ event: "version", data: "nope" }), undefined);
  assert.equal(parseNotice({ event: "version", data: '{"version":-1}' }), undefined);
  assert.equal(
    parseNotice({ event: "changed", data: '{"version":1,"resources":[1]}' }),
    undefined,
  );
});

test("the version rule refetches only what is newer than the last applied version", () => {
  // First connection: nothing read yet, or every read is at least as new as the stream.
  assert.deepEqual(applyNotice(undefined, { kind: "version", version: 10 }), { last: 10 });
  assert.deepEqual(applyNotice(undefined, { kind: "version", version: 10 }, 10), { last: 10 });
  // A read older than the stream's version: everything shown is refetched.
  assert.deepEqual(applyNotice(undefined, { kind: "version", version: 10 }, 9), {
    last: 10,
    refetch: "all",
  });
  // Reconnect: a newer version realigns everything, the same one does nothing.
  assert.deepEqual(applyNotice(10, { kind: "version", version: 12 }), { last: 12, refetch: "all" });
  assert.deepEqual(applyNotice(12, { kind: "version", version: 12 }), { last: 12 });
  // Changed: named resources, empty = all, old versions dropped.
  assert.deepEqual(
    applyNotice(12, { kind: "changed", version: 13, resources: ["today", "readState"] }),
    { last: 13, refetch: ["today", "readState"] },
  );
  assert.deepEqual(applyNotice(13, { kind: "changed", version: 14, resources: [] }), {
    last: 14,
    refetch: "all",
  });
  assert.deepEqual(applyNotice(14, { kind: "changed", version: 14, resources: ["today"] }), {
    last: 14,
  });
});

test("notices within the window become one refetch, and all absorbs names", () => {
  const flushed: Refetch[] = [];
  const timers: (() => void)[] = [];
  const batch = new NoticeBatch(
    (r) => flushed.push(r),
    250,
    (fn) => timers.push(fn),
    () => {},
  );
  batch.add(["today"]);
  batch.add(["readState", "today"]);
  assert.equal(timers.length, 1);
  timers.shift()!();
  assert.deepEqual(flushed, [["today", "readState"]]);
  batch.add(["tasks"]);
  batch.add("all");
  batch.add(["profile"]);
  timers.shift()!();
  assert.deepEqual(flushed.at(-1), "all");
  assert.equal(timers.length, 0);
});

test("reconnect backoff doubles from one second up to thirty", () => {
  assert.deepEqual(
    [0, 1, 2, 3, 4, 5, 6, 20].map(backoffDelay),
    [1000, 2000, 4000, 8000, 16000, 30000, 30000, 30000],
  );
});

test("resources map to the cached reads and conversation controllers they name", () => {
  assert.deepEqual(queryKeysFor("profile"), [["/profile"], ["personal-profile"], ["/usage"]]);
  assert.deepEqual(queryKeysFor("today"), [["feed"]]);
  assert.deepEqual(queryKeysFor("readState"), [["read-state"]]);
  assert.deepEqual(queryKeysFor("memories"), [["/memories/summary"], ["memories"]]);
  assert.deepEqual(queryKeysFor("rewind"), [["echo-notes"], ["echo-session"], ["echo-note"]]);
  assert.deepEqual(queryKeysFor("deviceRecoveries"), [["/device-recoveries"]]);
  assert.deepEqual(queryKeysFor("deviceInvocations"), []);
  assert.equal(conversationPathFor("mainChat"), "/conversation");
  assert.equal(
    conversationPathFor("conversation:3F2504E0-4F89-11D3-9A0C-0305E82C3301"),
    "/tasks/3f2504e0-4f89-11d3-9a0c-0305e82c3301/conversation",
  );
  assert.equal(conversationPathFor("conversation:../x"), undefined);
  const named = refetchResources(["mainChat", "conversation:abc", "tasks"]);
  assert.equal(named.allConversations, false);
  assert.deepEqual([...named.conversations], ["/conversation", "/tasks/abc/conversation"]);
  const all = refetchResources("all");
  assert.equal(all.allConversations, true);
  assert.ok(all.resources.includes("browser") && all.resources.includes("vault"));
});

/** A fake `/events` server: each connection gets the next script of chunks, then ends. */
function eventsServer(scripts: string[][], version = "7") {
  const requests: string[] = [];
  const fetcher = (async (input: RequestInfo | URL, init?: RequestInit) => {
    const url = String(input);
    requests.push(url);
    assert.equal(new Headers(init?.headers).get("Authorization"), "Bearer t");
    const script = scripts.shift();
    if (!script) return new Promise<Response>(() => {});
    const body = new ReadableStream<Uint8Array>({
      start(controller) {
        for (const chunk of script) controller.enqueue(new TextEncoder().encode(chunk));
        controller.close();
      },
    });
    return new Response(body, {
      headers: { "content-type": "text/event-stream", "Impo-Data-Version": version },
    });
  }) as typeof fetch;
  return { fetcher, requests };
}
const settle = (ms = 20) => new Promise((resolve) => setTimeout(resolve, ms));
/** Waits until `done` holds, up to two seconds, so a busy machine cannot fail a timing-free check. */
const until = async (done: () => boolean) => {
  for (const end = Date.now() + 2000; !done() && Date.now() < end; ) await settle(5);
};

test("the stream applies notices in batches and reconnects with backoff", async () => {
  const server = eventsServer([
    ['event: version\ndata: {"version":7}\n\n', 'event: changed\ndata: {"version":8,"resources":["today"]}\n\n'],
    ['event: version\ndata: {"version":9}\n\n: keepalive\n\n'],
  ]);
  const api = new ImpoClient("a", async () => "t", server.fetcher);
  const waits: number[] = [];
  const refetches: Refetch[] = [];
  const connections: boolean[] = [];
  const stream = new SyncStream(api, (r) => refetches.push(r), {
    coalesceMs: 1,
    onConnected: (connected) => connections.push(connected),
    wait: (ms) => {
      waits.push(ms);
      return new Promise((resolve) => setTimeout(resolve, 10));
    },
  });
  stream.start();
  await until(() => server.requests.length >= 3 && waits.length >= 2);
  assert.deepEqual(server.requests, ["/api/v1/events", "/api/v1/events", "/api/v1/events"]);
  // 8 brought "today"; the reconnect's version 9 > 8 brought everything.
  assert.deepEqual(refetches, [["today"], "all"]);
  assert.equal(stream.version, 9);
  assert.deepEqual(connections, [true, false, true, false]);
  // Each connection that delivered its version resets the backoff to one second.
  assert.deepEqual(waits, [1000, 1000]);
  stream.close();
  api.close();
});

test("the first connection refetches only when a cached read is older than the stream", async () => {
  const server = eventsServer([['event: version\ndata: {"version":7}\n\n']], "5");
  const api = new ImpoClient("a", async () => "t", server.fetcher);
  const refetches: Refetch[] = [];
  const stream = new SyncStream(api, (r) => refetches.push(r), {
    coalesceMs: 1,
    wait: () => new Promise(() => {}),
  });
  stream.start();
  await settle();
  // The events response itself said 5, older than the stream's 7.
  assert.deepEqual(refetches, ["all"]);
  stream.close();
  api.close();
});

test("a stream that does not open with its version is dropped and retried", async () => {
  const server = eventsServer([['event: changed\ndata: {"version":8,"resources":[]}\n\n']]);
  const api = new ImpoClient("a", async () => "t", server.fetcher);
  const waits: number[] = [];
  const refetches: Refetch[] = [];
  const stream = new SyncStream(api, (r) => refetches.push(r), {
    coalesceMs: 1,
    wait: async (ms) => void waits.push(ms),
  });
  stream.start();
  await settle();
  assert.deepEqual(refetches, []);
  assert.deepEqual(waits, [1000]);
  stream.close();
  api.close();
});

test("person events parse readState and notice, and ignore what is unreadable", () => {
  assert.deepEqual(
    parsePersonEvent({
      event: "readState",
      data: '{"sessionId":"s1","ownerId":"o1","lastReadSeq":41}',
    }),
    { kind: "readState", sessionId: "s1", ownerId: "o1", lastReadSeq: 41 },
  );
  assert.deepEqual(
    parsePersonEvent({
      event: "readState",
      data: '{"sessionId":"s1","ownerId":"o1"}',
    }),
    { kind: "readState", sessionId: "s1", ownerId: "o1" },
  );
  assert.equal(
    parsePersonEvent({
      event: "readState",
      data: '{"sessionId":"s1","ownerId":"o1","lastReadSeq":-1}',
    }),
    undefined,
  );
  assert.equal(
    parsePersonEvent({ event: "readState", data: '{"ownerId":"o1"}' }),
    undefined,
  );
  const notice = {
    eventId: "e1",
    sessionId: "s1",
    ownerId: "o1",
    category: "tasks",
    targetId: "t1",
    title: "Research today's AI news",
    body: "The result.",
    failed: false,
  };
  assert.deepEqual(
    parsePersonEvent({ event: "notice", data: JSON.stringify(notice) }),
    { kind: "notice", notice },
  );
  for (const broken of [
    { ...notice, category: "brief" },
    { ...notice, title: " " },
    { ...notice, failed: "no" },
    { ...notice, targetId: "../x" },
    { ...notice, eventId: undefined },
  ])
    assert.equal(
      parsePersonEvent({ event: "notice", data: JSON.stringify(broken) }),
      undefined,
    );
  assert.equal(parsePersonEvent({ event: "notice", data: "nope" }), undefined);
  assert.equal(
    parsePersonEvent({ event: "changed", data: '{"version":1}' }),
    undefined,
  );
});

test("the stream is opened with this device's id and the client kind", () => {
  assert.equal(eventsPath("d-1", "web"), "/events?device=d-1&client=web");
  assert.equal(
    eventsPath("a b", "desktop"),
    "/events?device=a%20b&client=desktop",
  );
  assert.equal(eventsPath(undefined, "web"), "/events");
});

test("the stream hands person events over and reads the read state again on readState", async () => {
  const server = eventsServer([
    [
      'event: version\ndata: {"version":7}\n\n',
      'event: readState\ndata: {"sessionId":"s1","ownerId":"o1","lastReadSeq":41}\n\n',
      'event: notice\ndata: {"eventId":"e1","sessionId":"s1","ownerId":"o1","category":"chat","targetId":"s1","title":"Review","body":"Ready.","failed":false}\n\n',
    ],
  ]);
  const api = new ImpoClient("a", async () => "t", server.fetcher);
  const refetches: Refetch[] = [];
  const people: PersonEvent[] = [];
  const stream = new SyncStream(api, (r) => refetches.push(r), {
    coalesceMs: 1,
    device: "0f8fad5b-d9cb-469f-a165-70867728950e",
    client: "desktop",
    onPersonEvent: (event) => people.push(event),
    wait: () => new Promise(() => {}),
  });
  stream.start();
  await until(() => people.length >= 2 && refetches.length >= 1);
  assert.deepEqual(server.requests, [
    "/api/v1/events?device=0f8fad5b-d9cb-469f-a165-70867728950e&client=desktop",
  ]);
  assert.deepEqual(
    people.map((event) => event.kind),
    ["readState", "notice"],
  );
  assert.deepEqual(refetches, [["readState"]]);
  stream.close();
  api.close();
});
