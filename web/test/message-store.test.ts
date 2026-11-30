import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import test from "node:test";
import { MessageStore } from "../src/api/message-store.ts";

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
