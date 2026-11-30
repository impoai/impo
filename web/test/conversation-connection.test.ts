import assert from "node:assert/strict";
import test from "node:test";
import { setTimeout as delay } from "node:timers/promises";
import { ImpoClient } from "../src/api/client.ts";
import { ConversationController } from "../src/api/conversation.ts";

async function until(check: () => boolean) {
  for (let n = 0; n < 100 && !check(); n++) await delay(10);
  assert.ok(check(), "Expected conversation state did not arrive");
}

test("a hidden receipt updates the retained conversation without reopening its stream until reattachment", async () => {
  const calls: string[] = [];
  const api = new ImpoClient(
    "alice",
    async () => "test",
    async (path) => {
      calls.push(String(path));
      if (String(path).endsWith("/stream"))
        return new Response("data: [DONE]\n\n", {
          headers: { "Content-Type": "text/event-stream" },
        });
      return Response.json({
        conversationId: "main",
        messages: [],
        activeSubmissions: [{ submissionId: "run", status: "running" }],
        hasMore: false,
        nextAfterSequence: 0,
      });
    },
  );
  const controller = new ConversationController(api, "/conversation", () => {});
  try {
    controller.detach();
    controller.accepted(
      { messageId: "message", submissionId: "run" },
      "Accepted while hidden",
      "2026-11-05T20:00:00Z",
    );
    await delay(0);
    assert.equal(controller.state.messages[0]?.text, "Accepted while hidden");
    assert.equal(
      calls.length,
      0,
      "a hidden receipt must not fetch or reconnect",
    );
    controller.attach(() => {});
    await controller.refresh();
    await until(() => calls.some((path) => path.endsWith("/stream")));
    assert.equal(calls.filter((path) => path.endsWith("/stream")).length, 1);
  } finally {
    controller.close();
    api.close();
  }
});

test("a history read finishing after hide cannot reopen subscriptions before the page returns", async () => {
  let finish!: () => void;
  const pending = new Promise<void>((resolve) => {
    finish = resolve;
  });
  let reads = 0,
    streams = 0;
  const api = new ImpoClient(
    "alice",
    async () => "test",
    async (path) => {
      if (String(path).endsWith("/stream")) {
        streams++;
        return new Response("data: [DONE]\n\n", {
          headers: { "Content-Type": "text/event-stream" },
        });
      }
      if (++reads === 1) await pending;
      return Response.json({
        conversationId: "main",
        messages: [],
        activeSubmissions: [{ submissionId: "run", status: "running" }],
        hasMore: false,
        nextAfterSequence: 0,
      });
    },
  );
  const controller = new ConversationController(api, "/conversation", () => {});
  try {
    const refresh = controller.refresh();
    await until(() => reads === 1);
    controller.detach();
    finish();
    await refresh;
    await delay(0);
    assert.equal(
      streams,
      0,
      "a completed hidden read may update state, but cannot start a stream",
    );
    controller.attach(() => {});
    await controller.refresh();
    await until(() => streams === 1);
    assert.equal(reads, 2);
  } finally {
    finish();
    controller.close();
    api.close();
  }
});

test("live text clears a failed history refresh; a truncated stream still recovers the same reply", async () => {
  let failHistory = false;
  let writer: ReadableStreamDefaultController<Uint8Array>;
  let streams = 0;
  const methods: string[] = [];
  const api = new ImpoClient(
    "alice",
    async () => "test",
    async (path, init) => {
      methods.push(init?.method ?? "GET");
      if (String(path).endsWith("/stream")) {
        streams++;
        return new Response(
          new ReadableStream({
            start(value) {
              writer = value;
            },
          }),
          {
            headers: {
              "Content-Type": "text/event-stream",
              "x-vercel-ai-ui-message-stream": "v1",
            },
          },
        );
      }
      if (failHistory)
        return Response.json(
          { error: { message: "Unavailable" } },
          { status: 503 },
        );
      return Response.json({
        conversationId: "main",
        messages: [],
        activeSubmissions: [{ submissionId: "run", status: "running" }],
        hasMore: false,
        nextAfterSequence: 0,
      });
    },
  );
  const controller = new ConversationController(api, "/conversation", () => {});
  const emit = (...events: unknown[]) =>
    writer.enqueue(
      new TextEncoder().encode(
        events
          .map(
            (event) =>
              `data: ${typeof event === "string" ? event : JSON.stringify(event)}\n\n`,
          )
          .join(""),
      ),
    );
  try {
    await controller.refresh();
    await until(() => streams === 1);
    emit(
      { type: "start", messageId: "reply" },
      { type: "text-start", id: "text" },
      { type: "text-delta", id: "text", delta: "First" },
    );
    await until(() => controller.state.messages[0]?.text === "First");
    failHistory = true;
    await controller.refresh();
    assert.equal(controller.state.connection, "reconnecting");
    emit({ type: "text-delta", id: "text", delta: " second" });
    await until(() => controller.state.messages[0]?.text === "First second");
    assert.equal(controller.state.connection, undefined);
    assert.equal(
      streams,
      1,
      "A history error must not replace a healthy stream",
    );
    writer!.close();
    await until(() => controller.state.connection === "reconnecting");
    failHistory = false;
    await controller.refresh();
    await until(() => streams === 2);
    emit(
      { type: "start", messageId: "reply" },
      { type: "text-start", id: "text" },
      { type: "text-delta", id: "text", delta: "First second final" },
      { type: "text-end", id: "text" },
      {
        type: "data-instant-submission",
        data: { schemaVersion: 1, submissionId: "run", status: "completed" },
      },
      { type: "finish" },
      "[DONE]",
    );
    writer!.close();
    await until(() => controller.state.messages[0]?.status === "completed");
    assert.equal(controller.state.connection, undefined);
    assert.equal(controller.state.messages.length, 1);
    assert.equal(controller.state.messages[0].text, "First second final");
    assert.deepEqual(controller.state.active, []);
    assert.ok(
      methods.every((method) => method === "GET"),
      "Recovery must never resend input",
    );
  } finally {
    controller.close();
    api.close();
  }
});
