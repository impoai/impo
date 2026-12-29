import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import test from "node:test";
import { MessageStore } from "../src/api/message-store.ts";
import { browserCards } from "../src/api/browser.ts";
import { record, replyErrorNotice } from "../src/api/types.ts";

test("a deletion stays hidden when an older history read and a live reply arrive", () => {
  const store = new MessageStore();
  const createdAt = "2026-12-08T00:00:00Z";
  const row = { id: "reply", role: "assistant", sequence: 4, text: "Visible", status: "completed", createdAt };
  store.readStarted("initial");
  store.pageRead("initial", [row], []);
  store.readStarted("older");
  store.remove([row.id]);
  store.pageRead("older", [row], []);
  store.streamOpened("run");
  store.streamUpdated("run", createdAt, { messageId: row.id, text: "Late reply", parts: [], status: "completed", finished: true });
  assert.deepEqual(store.messages, []);
  assert.equal(store.isDeleted(row.id), true);
});

test("a finish with no body cannot replace reply text already received on the stream", () => {
  const store = new MessageStore();
  const createdAt = "2026-12-07T00:00:00Z";
  store.streamOpened("run");
  store.streamUpdated("run", createdAt, { messageId: "reply", text: "Live answer", parts: [], status: "completed", finished: true });
  store.streamEnded("run", "finished");
  store.readStarted("read");
  store.pageRead("read", [{ id: "reply", role: "assistant", sequence: 3, text: "", status: "completed", createdAt }], []);
  assert.equal(store.replyIds.get("run"), "reply");
  assert.equal(store.messages[0].text, "Live answer");
  assert.equal(store.messages[0].sequence, 3);
});

test("usage from history survives a concurrent reply stream without replacing live text", () => {
  const store = new MessageStore();
  const now = "2026-10-29T00:00:00Z";
  const usage = {
    model: "test-model",
    inputTokens: 1200,
    cachedInputTokens: 800,
    outputTokens: 100,
    reasoningTokens: 20,
    credits: 2,
    costUsd: 0.02,
  };
  const snapshot = {
    messageId: "reply",
    text: "Live answer",
    parts: [],
    status: "completed",
    finished: false,
  };
  store.streamOpened("run");
  store.streamUpdated("run", now, snapshot);
  store.readStarted("read");
  store.pageRead(
    "read",
    [
      {
        id: "reply",
        role: "assistant",
        text: "Older snapshot",
        status: "completed",
        sequence: 2,
        createdAt: now,
        usage,
      },
    ],
    [],
  );
  assert.equal(store.messages[0].text, "Live answer");
  assert.deepEqual(store.messages[0].usage, usage);
  store.streamUpdated("run", now, {
    ...snapshot,
    text: "Final answer",
    finished: true,
  });
  assert.equal(store.messages[0].text, "Final answer");
  assert.deepEqual(store.messages[0].usage, usage);
});

test("a stream snapshot changes only what a stream sends", () => {
  const store = new MessageStore();
  const now = "2026-12-08T00:00:00Z";
  const shown = {
    id: "reply",
    role: "assistant",
    sequence: 4,
    text: "Hi",
    status: "streaming",
    createdAt: now,
    author: { name: "Impo", self: false },
    trace: { turnId: "t1", submissionId: "run" },
    usage: {
      model: "test-model",
      inputTokens: 1200,
      cachedInputTokens: 800,
      outputTokens: 100,
      reasoningTokens: 20,
      credits: 2,
      costUsd: 0.02,
    },
    parts: [],
  };
  store.readStarted("read");
  store.pageRead("read", [shown], [{ submissionId: "run", messageId: "ask", status: "running" }]);
  store.streamOpened("run");
  for (const [text, finished] of [["Hi th", false], ["Hi there", true]] as const) {
    store.streamUpdated("run", now, { messageId: "reply", text, parts: [], status: "completed", finished });
    const { text: written, status, parts, ...kept } = store.messages[0];
    const { text: _text, status: _status, parts: _parts, ...before } = shown;
    assert.deepEqual(JSON.parse(JSON.stringify(kept)), before);
    assert.deepEqual([written, status, parts], [text, finished ? "completed" : "streaming", []]);
  }
});

test("a product set without a set id is matched by its first product id", () => {
  const store = new MessageStore();
  const now = "2026-12-08T00:00:00Z";
  const set = (query: string) => ({
    type: "data-impo-products",
    data: { schemaVersion: 1, productIds: ["gid://shopify/Product/9"], query },
  });
  const snapshot = { messageId: "reply", text: "Here", status: "running", finished: false };
  store.readStarted("read");
  store.pageRead(
    "read",
    [{ id: "reply", role: "assistant", sequence: 2, text: "Here", status: "streaming", createdAt: now, parts: [set("read")] }],
    [{ submissionId: "run", messageId: "ask", status: "running" }],
  );
  store.streamOpened("run");
  const queries = () => store.messages[0].parts?.map((part) => record(part.data)?.query);
  store.streamUpdated("run", now, { ...snapshot, parts: [] });
  assert.deepEqual(queries(), ["read"], "the set stays while the replay has not reached it");
  store.streamUpdated("run", now, { ...snapshot, parts: [set("stream")] });
  assert.deepEqual(queries(), ["stream"], "one set, the snapshot's copy");
});

test("a failed reply keeps the codes that have their own notice", () => {
  const now = "2026-12-02T00:00:00Z";
  const failed = (error: string) => {
    const store = new MessageStore();
    store.streamOpened("run");
    store.streamUpdated("run", now, {
      messageId: "reply",
      text: "Partial answer",
      parts: [],
      status: "running",
      finished: true,
      error,
    });
    return store.messages[0];
  };
  for (const code of ["max_steps", "content_policy_violation"]) {
    const message = failed(code);
    assert.equal(message.status, "failed");
    assert.equal(message.text, "Partial answer");
    assert.equal(message.replyError, code);
  }
  assert.equal(failed("rebyte_turn_failed").replyError, undefined);
  assert.equal(
    replyErrorNotice("max_steps"),
    "This reply reached its step limit. Send a message to continue.",
  );
  assert.equal(
    replyErrorNotice("content_policy_violation"),
    "The model blocked this reply after a content safety check.",
  );
  assert.equal(replyErrorNotice("rebyte_turn_failed"), undefined);
  assert.equal(replyErrorNotice(undefined), undefined);
});

// contracts/message-store.md: every client runs these same cases.
const fixture = JSON.parse(
  readFileSync(
    new URL("../../contracts/fixtures/message-store.json", import.meta.url),
    "utf8",
  ),
);

for (const { name, steps } of fixture.cases)
  test(`message store: ${name}`, () => {
    const store = new MessageStore();
    for (const [index, step] of steps.entries()) {
      const at = `${name}, step ${index + 1}`;
      if (step.expect) {
        const e = step.expect;
        if (e.messages)
          assert.deepEqual(
            store.messages.map(({ id, status, text }) => ({
              id,
              status,
              text,
            })),
            e.messages,
            at,
          );
        if (e.active) assert.deepEqual([...store.active].sort(), e.active, at);
        if ("working" in e) assert.equal(store.working, e.working, at);
        if ("connection" in e)
          assert.equal(store.connection ?? null, e.connection, at);
        if (e.syncAfter)
          assert.equal(
            store.syncAfter(e.syncAfter.latest),
            e.syncAfter.value,
            at,
          );
        if (e.parts)
          for (const [id, types] of Object.entries(e.parts))
            assert.deepEqual(
              store.messages
                .find((m) => m.id === id)
                ?.parts?.map((p) => p.type),
              types,
              at,
            );
        for (const [id, names] of Object.entries(e.fields ?? {})) {
          const message = store.messages.find((m) => m.id === id);
          assert.deepEqual(
            (["author", "trace", "usage"] as const).filter((name) => message?.[name] != null),
            names,
            at,
          );
        }
        for (const [id, cards] of Object.entries(e.cards ?? {}))
          assert.deepEqual(
            browserCards(store.messages.find((m) => m.id === id)?.parts).map((card) => card.browserId),
            cards,
            at,
          );
        const held = (id: string, type: string, field: string) =>
          (store.messages.find((m) => m.id === id)?.parts ?? [])
            .filter((part) => part.type === type)
            .map((part) => record(part.data)?.[field]);
        for (const [id, names] of Object.entries(e.files ?? {}))
          assert.deepEqual(held(id, "data-instant-file", "name"), names, at);
        for (const [id, sets] of Object.entries(e.products ?? {}))
          assert.deepEqual(held(id, "data-impo-products", "selectionId"), sets, at);
        continue;
      }
      let effects: unknown = undefined;
      switch (step.event) {
        case "restored":
          store.restored(step.messages);
          break;
        case "readStarted":
          store.readStarted(step.read);
          break;
        case "pageRead":
          effects = store.pageRead(
            step.read,
            step.messages,
            step.activeSubmissions,
          );
          break;
        case "olderRead":
          store.olderRead(step.read, step.messages);
          break;
        case "readFailed":
          store.readFailed(step.read);
          break;
        case "accepted":
          effects = store.accepted(step);
          break;
        case "followed":
          effects = store.followed(step.submissionId);
          break;
        case "streamOpened":
          store.streamOpened(step.submissionId);
          break;
        case "streamUpdated":
          store.streamUpdated(step.submissionId, step.now, step.snapshot);
          break;
        case "streamEnded":
          effects = store.streamEnded(step.submissionId, step.outcome);
          break;
        case "reconnect":
          effects = store.reconnect();
          break;
        default:
          assert.fail(`${at}: unknown event ${step.event}`);
      }
      if (step.effects) assert.deepEqual(effects ?? [], step.effects, at);
    }
  });
