import assert from "node:assert/strict";
import test from "node:test";
import { setTimeout as delay } from "node:timers/promises";
import { ImpoClient } from "../src/api/client.ts";
import { ConversationController } from "../src/api/conversation.ts";
import type { OutgoingCommand } from "../src/api/outgoing-commands.ts";
import type { ActiveSubmission, GroupMessageReceipt, Message, Receipt } from "../src/api/types.ts";
import { historyRows } from "../src/timeline-rows.ts";

const at = "2026-12-08T00:00:00Z";
const message = (id: string, role: string, sequence: number, text: string, more: Partial<Message> = {}): Message =>
  ({ id, role, sequence, text, status: "completed", createdAt: at, ...more });

function fixture(initial: Message[]) {
  const server = { messages: initial, active: [] as ActiveSubmission[] };
  const api = new ImpoClient("alice", async () => "test", async (path) => {
    const url = new URL(String(path), "http://fixture");
    const before = Number(url.searchParams.get("beforeSequence"));
    const after = Number(url.searchParams.get("afterSequence"));
    const page = server.messages.filter((item) => url.searchParams.has("beforeSequence") ? item.sequence < before : item.sequence > after);
    return Response.json({
      conversationId: "main", messages: page, activeSubmissions: server.active, hasMore: false,
      nextAfterSequence: page.at(-1)?.sequence ?? after, nextBeforeSequence: page[0]?.sequence ?? before,
    });
  });
  const controller = new ConversationController(api, "/conversation", () => {});
  controller.detach();
  return {
    server, controller,
    keys: () => controller.state.entries.map((entry) => entry.key),
    entry: (index: number) => controller.state.entries[index],
    close: () => { controller.close(); api.close(); },
  };
}

const command = (phase: OutgoingCommand["delivery"]["phase"], path = "/conversation/messages", receipt?: Receipt | GroupMessageReceipt): OutgoingCommand => ({
  command: { path, body: { clientMessageId: "c1", text: "Hi" }, createdAt: at, ...(receipt ? { receipt } : {}) },
  delivery: {
    scope: "s", clientId: "c1", text: "Hi", phase, attempt: 1, receiptKey: null, serverMessageId: receipt?.messageId ?? null,
    failureCode: phase === "failed" ? "admission_unconfirmed" : null, retryable: phase === "failed",
  },
});

test("an ask is one row from the tap; its reply row comes with the receipt and is one row to its end", async () => {
  const f = fixture([message("m1", "assistant", 1, "Earlier")]);
  try {
    await f.controller.refresh();
    assert.deepEqual(f.keys(), ["m1"]);
    f.controller.outgoing([command("sending")]);
    assert.deepEqual(f.keys(), ["m1", "c1"]);
    f.controller.outgoing([command("failed")]);
    assert.deepEqual(f.keys(), ["m1", "c1"], "a failed send has no reply row to take back");
    assert.equal(f.entry(1).phase, "failed");
    const receipt = { submissionId: "run", messageId: "u1" };
    f.controller.outgoing([command("accepted", "/conversation/messages", receipt)]);
    assert.deepEqual(f.keys(), ["m1", "c1"]);
    f.controller.admitted(receipt);
    assert.deepEqual(f.keys(), ["m1", "c1", "reply:c1"], "Thinking shows from the receipt");
    assert.equal(f.entry(2).open, true);
    f.server.messages = [...f.server.messages, message("u1", "user", 2, "Hi", { clientMessageId: "c1" }), message("a1", "assistant", 3, "Hel", { status: "streaming" })];
    f.server.active = [{ submissionId: "run", messageId: "a1", status: "running" }];
    await f.controller.refresh();
    assert.deepEqual(f.keys(), ["m1", "c1", "reply:c1"]);
    assert.equal(f.entry(2).server?.text, "Hel");
    f.controller.outgoing([]);
    assert.equal(f.controller.state.event, "send", "a delivered send that leaves the saved sends removes no row");
    assert.equal(f.entry(1).local, undefined, "the server copy has the message, so the saved send is dropped");
    assert.equal(f.entry(1).server?.id, "u1");
    f.server.messages = f.server.messages.map((item) => item.id === "a1" ? { ...item, text: "Hello.", status: "completed" } : item);
    f.server.active = [];
    await f.controller.refresh();
    assert.deepEqual(f.keys(), ["m1", "c1", "reply:c1"]);
    assert.deepEqual([f.entry(2).server?.text, f.entry(2).open], ["Hello.", false]);
  } finally {
    f.close();
  }
});

test("a read that started while the run was active does not settle: the body of the reply fills the same row", async () => {
  const f = fixture([message("m1", "assistant", 1, "Earlier")]);
  try {
    await f.controller.refresh();
    const receipt = { submissionId: "run", messageId: "u1" };
    f.controller.outgoing([command("accepted", "/conversation/messages", receipt)]);
    f.controller.admitted(receipt);
    const tool = { type: "dynamic-tool", toolName: "search", state: "output-available", output: {} };
    f.server.messages = [...f.server.messages, message("u1", "user", 2, "Hi", { clientMessageId: "c1" }), message("a1", "assistant", 3, "", { parts: [tool] })];
    await f.controller.refresh();
    assert.deepEqual(f.keys(), ["m1", "c1", "reply:c1"]);
    assert.equal(f.entry(2).server?.id, "a1", "the reply after the question takes the slot");
    assert.equal(f.entry(2).open, true, "this read may be older than the end of the run");
    assert.equal(historyRows(f.controller.state.entries)[2].replyOpen, true);
    f.server.messages = f.server.messages.map((item) => item.id === "a1" ? { ...item, text: "Done." } : item);
    await f.controller.refresh();
    assert.deepEqual(f.keys(), ["m1", "c1", "reply:c1"]);
    assert.deepEqual([f.entry(2).server?.text, f.entry(2).open], ["Done.", false]);
  } finally {
    f.close();
  }
});

test("settle: a read that started after the run ended and still has nothing to show removes the reply row, and only that row", async () => {
  const f = fixture([message("m1", "assistant", 1, "Earlier")]);
  try {
    await f.controller.refresh();
    const receipt = { submissionId: "run", messageId: "u1" };
    f.controller.outgoing([command("accepted", "/conversation/messages", receipt)]);
    f.controller.admitted(receipt);
    f.server.messages = [...f.server.messages, message("u1", "user", 2, "Hi", { clientMessageId: "c1" }), message("a1", "assistant", 3, "")];
    await f.controller.refresh();
    assert.deepEqual(f.keys(), ["m1", "c1", "reply:c1"]);
    await f.controller.refresh();
    assert.deepEqual(f.keys(), ["m1", "c1"]);
    assert.equal(f.controller.state.event, "settle");
  } finally {
    f.close();
  }
});

async function until(check: () => boolean) {
  for (let n = 0; n < 100 && !check(); n++) await delay(10);
  assert.ok(check(), "Expected conversation state did not arrive");
}

test("a read that was already going when the ask was accepted does not settle its reply: a reply with only a file fills the Thinking row", async () => {
  const server = { messages: [message("m1", "assistant", 1, "Earlier")], reads: 0, hold: undefined as Promise<void> | undefined };
  const stream = [
    { type: "start", messageId: "a1" },
    { type: "data-instant-submission", data: { schemaVersion: 1, submissionId: "run", status: "completed" } },
    { type: "finish" },
  ].map((event) => `data: ${JSON.stringify(event)}\n\n`).join("") + "data: [DONE]\n\n";
  const api = new ImpoClient("alice", async () => "test", async (path) => {
    const url = new URL(String(path), "http://fixture");
    if (url.pathname.endsWith("/stream")) return new Response(stream, { headers: { "Content-Type": "text/event-stream" } });
    server.reads++;
    const after = Number(url.searchParams.get("afterSequence"));
    const page = server.messages.filter((item) => item.sequence > after);
    await server.hold;
    return Response.json({
      conversationId: "main", messages: page, activeSubmissions: [], hasMore: false,
      nextAfterSequence: page.at(-1)?.sequence ?? after, nextBeforeSequence: page[0]?.sequence ?? 0,
    });
  });
  const controller = new ConversationController(api, "/conversation", () => {});
  const keys = () => controller.state.entries.map((entry) => entry.key);
  const reply = () => controller.state.entries[2];
  try {
    await controller.refresh();
    assert.deepEqual(keys(), ["m1"]);
    let release!: () => void;
    server.hold = new Promise<void>((resolve) => { release = resolve; });
    const before = server.reads;
    const held = controller.refresh();
    await until(() => server.reads > before);

    const receipt = { submissionId: "run", messageId: "u1" };
    controller.outgoing([command("sending")]);
    controller.outgoing([command("accepted", "/conversation/messages", receipt)]);
    controller.admitted(receipt);
    await until(() => reply()?.server?.id === "a1" && !controller.state.active.length);
    assert.deepEqual(keys(), ["m1", "c1", "reply:c1"], "the run ended with no words: Thinking stays in the reply row");
    assert.equal(reply().open, true);

    const file = { type: "data-instant-file", data: { schemaVersion: 1, fileId: "f1", name: "card.jpg", mediaType: "image/jpeg", sizeBytes: 10 } };
    server.messages = [...server.messages, message("u1", "user", 2, "Hi", { clientMessageId: "c1" }), message("a1", "assistant", 3, "", { parts: [file] })];
    server.hold = undefined;
    release();
    await held;
    assert.deepEqual(keys(), ["m1", "c1", "reply:c1"], "a read from before the receipt says nothing about this reply");
    assert.equal(reply().open, true);

    await until(() => reply()?.open === false);
    assert.deepEqual(keys(), ["m1", "c1", "reply:c1"], "the reply takes the row Thinking had");
    assert.deepEqual([reply().server?.id, reply().server?.parts?.length], ["a1", 1]);
  } finally {
    controller.close();
    api.close();
  }
});

test("a plain Group message keeps its row through the receipt and a read that lacks it", async () => {
  const f = fixture([message("m1", "user", 1, "Earlier", { author: { name: "Li", self: false } })]);
  try {
    await f.controller.refresh();
    const path = "/family/main-chat/messages";
    f.controller.outgoing([command("sending", path)]);
    const receipt = { messageId: "m2", sequence: 2, text: "Hi" };
    f.controller.outgoing([command("accepted", path, receipt)]);
    f.controller.acceptedGroupMessage(receipt, at, undefined, undefined, "c1");
    assert.deepEqual(f.keys(), ["m1", "c1"], "no reply row: a plain Group message starts no run");
    await f.controller.refresh();
    assert.deepEqual(f.keys(), ["m1", "c1"], "a read without the message does not remove it");
    f.controller.outgoing([]);
    assert.equal(f.controller.state.event, "send");
    assert.deepEqual(f.keys(), ["m1", "c1"]);
    assert.deepEqual([f.entry(1).server?.id, f.entry(1).sequence, f.entry(1).local, f.entry(1).phase], ["m2", 2, undefined, "sent"]);
  } finally {
    f.close();
  }
});

test("a dismissed failed send leaves and nothing else does, and the change is named delete", async () => {
  const f = fixture([message("m1", "assistant", 1, "Earlier")]);
  try {
    await f.controller.refresh();
    f.controller.outgoing([command("sending")]);
    assert.equal(f.controller.state.event, "send");
    f.controller.outgoing([command("failed")]);
    assert.deepEqual(f.keys(), ["m1", "c1"]);
    assert.equal(f.controller.state.event, "send", "a failed attempt removes nothing");
    f.controller.outgoing([command("sending")]);
    assert.equal(f.controller.state.event, "send", "Retry removes nothing");
    f.controller.outgoing([command("failed")]);
    f.controller.outgoing([]);
    assert.deepEqual(f.keys(), ["m1"]);
    assert.equal(f.controller.state.event, "delete", "the person removed the row");
    await f.controller.refresh();
    assert.deepEqual(f.keys(), ["m1"]);
  } finally {
    f.close();
  }
});

test("a gadget event draws no Thinking row, and words said to the gadget draw one", async () => {
  const origin = (data: Record<string, unknown>) => ({ parts: [{ type: "data-impo-gadget", data }] });
  const running = [{ submissionId: "run", messageId: "a1", status: "running" }];
  const event = message("e1", "user", 1, "Shaken", origin({ origin: "event", name: "shaken", label: "Shaken" }));
  const quiet = fixture([event, message("a1", "assistant", 2, "", { status: "accepted" })]);
  const voice = fixture([message("v1", "user", 1, "Turn on the light", origin({ origin: "voice" })), message("a1", "assistant", 2, "", { status: "accepted" })]);
  try {
    quiet.server.active = running;
    await quiet.controller.refresh();
    assert.deepEqual(quiet.keys(), ["e1"], "the gadget may stay quiet after an event");
    quiet.server.messages = [event, message("a1", "assistant", 2, "Stop that", { status: "streaming" })];
    await quiet.controller.refresh();
    assert.deepEqual(quiet.keys(), ["e1", "a1"], "the reply's row comes with its first words");
    assert.equal(quiet.entry(1).open, true);
    voice.server.active = running;
    await voice.controller.refresh();
    assert.deepEqual(voice.keys(), ["v1", "a1"], "words said to the gadget expect an answer");
    assert.equal(voice.entry(1).open, true);
  } finally {
    quiet.close();
    voice.close();
  }
});
