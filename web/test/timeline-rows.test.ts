import test, { mock } from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import type { OutgoingCommand } from "../src/api/outgoing-commands.ts";
import type { ActiveSubmission, Message, Receipt } from "../src/api/types.ts";
import type { HistoryMessage } from "../src/timeline-rows.ts";

process.env.TZ = "UTC";
const language = mock.getter(navigator, "languages", () => ["en-US"]);
const { ImpoClient } = await import("../src/api/client.ts");
const { ConversationController } = await import("../src/api/conversation.ts");
const { groupReplyQuestions, historyRows, timeLabelledRows, timelineRules } = await import("../src/timeline-rows.ts");
const { ChatTimeline } = await import("../src/api/timeline.ts");
const { countsAsUnread } = await import("../src/conversation-view.ts");
const { sessionUnread, unreadAnchor } = await import("../src/read-state-logic.ts");
const { taskResultLink } = await import("../src/api/task-result.ts");
const { offersMainChatLinks, oneShotMessageId } = await import("../src/reply-parts.ts");
language.mock.restore();

const earlier = "2026-12-08T06:00:00Z";
const sent = "2026-12-08T06:13:00Z";
const now = new Date("2026-12-08T06:20:00Z");

const message = (id: string, role: string, sequence: number, text: string, more: Partial<Message> = {}): Message =>
  ({ id, role, sequence, text, status: "completed", createdAt: sent, ...more });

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
  const labelled = timeLabelledRows();
  return {
    server, controller,
    rows: () => labelled(historyRows(controller.state.entries), now, "h23"),
    close: () => { controller.close(); api.close(); },
  };
}

const command = (phase: OutgoingCommand["delivery"]["phase"], receipt?: Receipt): OutgoingCommand => ({
  command: { path: "/conversation/messages", body: { clientMessageId: "c1", text: "Hi" }, createdAt: sent, ...(receipt ? { receipt } : {}) },
  delivery: {
    scope: "s", clientId: "c1", text: "Hi", phase, attempt: 1, receiptKey: null, serverMessageId: receipt?.messageId ?? null,
    failureCode: null, retryable: false,
  },
});

const drawn = (rows: readonly HistoryMessage[]) => rows.map((row) => [row.rowKey, row.id, row.timeLabel]);

test("an ask keeps its time label when the history copy changes the row's id", async () => {
  const f = fixture([message("m1", "assistant", 1, "Earlier", { createdAt: earlier })]);
  try {
    await f.controller.refresh();
    f.controller.outgoing([command("sending")]);
    assert.deepEqual(drawn(f.rows()), [["m1", "m1", "06:00"], ["c1", "c1", "06:13"]]);
    const receipt = { submissionId: "run", messageId: "u1" };
    f.controller.outgoing([command("accepted", receipt)]);
    f.controller.admitted(receipt);
    const before = f.rows();
    assert.deepEqual(drawn(before), [["m1", "m1", "06:00"], ["c1", "c1", "06:13"], ["reply:c1", "reply:c1", undefined]]);
    f.server.messages = [
      ...f.server.messages,
      message("u1", "user", 2, "Hi", { clientMessageId: "c1", createdAt: "2026-12-08T06:13:02Z" }),
      message("a1", "assistant", 3, "Echo", { status: "streaming", createdAt: "2026-12-08T06:13:03Z" }),
    ];
    f.server.active = [{ submissionId: "run", messageId: "a1", status: "running" }];
    await f.controller.refresh();
    const shown = [["m1", "m1", "06:00"], ["c1", "u1", "06:13"], ["reply:c1", "a1", undefined]];
    assert.deepEqual(drawn(f.rows()), shown, "the row has the server's id now and the label it had");
    assert.deepEqual(
      drawn(before),
      [["m1", "m1", "06:00"], ["c1", "c1", "06:13"], ["reply:c1", "reply:c1", undefined]],
      "a commit that still draws the rows from before the history copy draws the same labels",
    );
    f.server.messages = f.server.messages.map((item) => item.id === "a1" ? { ...item, text: "Echo: Hi", status: "completed" } : item);
    f.server.active = [];
    await f.controller.refresh();
    assert.deepEqual(drawn(f.rows()), shown, "the end of the run changes no label");
  } finally {
    f.close();
  }
});

const row = (rowKey: string, createdAt: string, more: Partial<HistoryMessage> = {}): HistoryMessage =>
  ({ id: rowKey, rowKey, role: "user", sequence: 1, text: "x", status: "completed", createdAt, ...more });

test("Task results open their own Task, keep a row without text and never answer a nearby question", async () => {
  const taskId = crypto.randomUUID(), runId = crypto.randomUUID(), scheduleId = crypto.randomUUID();
  const result = (id: string, sequence: number, scheduleId?: string, followUp?: boolean) => message(id, "assistant", sequence, "", {
    parts: [{ type: "data-impo-task-result", data: { taskId: id, messageId: crypto.randomUUID(), title: "  Report  ", scheduleId, followUp } }],
  });
  const f = fixture([result(taskId, 1), result(runId, 2, scheduleId)]);
  try {
    await f.controller.refresh();
    const rows = f.rows();
    assert.deepEqual(rows.map(taskResultLink), [
      { taskId, title: "Report", scheduled: false },
      { taskId: runId, title: "Report", scheduled: true },
    ]);
    assert.equal(rows.some(row => offersMainChatLinks({ ...row, text: "Report" })), false);
    assert.equal(oneShotMessageId(rows, false), undefined);
    const followUp = { ...result(runId, 3, scheduleId, true), id: crypto.randomUUID() };
    const deliveries = [...rows, followUp];
    assert.deepEqual(deliveries.map(countsAsUnread), [false, true, false]);
    assert.equal(sessionUnread(deliveries, 0), true);
    assert.deepEqual(unreadAnchor(deliveries, 0, false, 0), { kind: "message", id: runId, index: 1 });
    assert.equal(sessionUnread(deliveries, 2), false);
    for (const deliveredFirst of [false, true]) {
      const timeline = new ChatTimeline<string>(timelineRules);
      const posted = { message: rows[1], placed: true };
      if (deliveredFirst) timeline.rows([posted]);
      timeline.send({ clientId: "ask", phase: "sent", wantsReply: true, local: "Question", sequence: 1, submissionId: "pending" });
      timeline.rows([posted]);
      assert.deepEqual(timeline.entries.map(entry => entry.key), ["ask", "reply:ask", runId]);
      assert.equal(timeline.entries.at(-1)?.clientId, undefined);
    }
    const question = row("q", sent, { sequence: 1, addressedTo: "agent" });
    const between = row("pending", sent, { unplaced: true, sequence: 0, outgoing: command("sending") });
    assert.equal(groupReplyQuestions([question, between, rows[1]]).size, 0);
    assert.equal(taskResultLink({ ...rows[0], role: "user" }), undefined);
    assert.equal(taskResultLink({ ...rows[0], body: "unavailable" }), undefined);
    assert.equal(taskResultLink(result("../tasks", 3)), undefined);
  } finally { f.close(); }
});

test("a separated Group reply quotes only its loaded, addressed question", () => {
  const question = row("question", sent, { sequence: 3, addressedTo: "agent", text: "What did we decide?" });
  const between = row("pending", sent, { unplaced: true, sequence: 0, outgoing: command("sending") });
  const reply = row("answer", sent, { sequence: 4, role: "assistant" });
  assert.equal(groupReplyQuestions([question, between, reply]).get("answer"), question.text);
  assert.equal(groupReplyQuestions([question, reply]).size, 0);
  assert.equal(groupReplyQuestions([between, reply]).size, 0);
  assert.equal(groupReplyQuestions([question, between, { ...reply, sequence: 5 }]).size, 0);
  assert.equal(groupReplyQuestions([{ ...question, addressedTo: undefined }, between, reply]).size, 0);
  assert.equal(groupReplyQuestions([{ ...question, text: "> Earlier\n\n" + question.text }, between, reply]).get("answer"), question.text);
});

test("a streamed delta keeps the labels and the unchanged rows; a new time or calendar replaces them", () => {
  const labelled = timeLabelledRows();
  const noon = new Date("2026-10-16T12:00:00Z");
  let rows = [row("m1", "2026-10-16T10:00:00Z"), row("m2", "2026-10-16T10:06:00Z", { text: "" })];
  const first = labelled(rows, noon, "h23");
  assert.deepEqual(drawn(first), [["m1", "m1", "10:00"], ["m2", "m2", "10:06"]]);
  assert.equal(rows[0].timeLabel, undefined, "the Timeline's row is not written to");
  labelled(rows, noon, "h23").forEach((item, index) => assert.equal(item, first[index]));

  rows = [rows[0], { ...rows[1], text: "streamed" }];
  const second = labelled(rows, noon, "h23");
  assert.equal(second[0], first[0]);
  assert.deepEqual([second[1].text, second[1].timeLabel], ["streamed", "10:06"]);

  rows = [rows[0], { ...rows[1], createdAt: "2026-10-16T10:02:00Z" }];
  const third = labelled(rows, noon, "h23");
  assert.deepEqual(drawn(third), [["m1", "m1", "10:00"], ["m2", "m2", undefined]]);
  assert.equal(third[1], rows[1]);

  assert.equal(labelled(rows, noon, "h12")[0].timeLabel, "10:00 AM");
  assert.equal(labelled(rows, new Date("2026-10-17T00:00:00Z"), "h12")[0].timeLabel, "Yesterday 10:00 AM");
});

test("a row that draws nothing takes no label and leaves the label to the next row that draws", () => {
  const labelled = timeLabelledRows();
  const quiet = row("a1", "2026-10-16T10:00:00Z", { role: "assistant", text: "" });
  const rows = [quiet, row("m2", "2026-10-16T10:01:00Z")];
  assert.deepEqual(drawn(labelled(rows, new Date("2026-10-16T12:00:00Z"), "h23")), [["a1", "a1", undefined], ["m2", "m2", "10:01"]]);
});

test("a list row is drawn from its own data and the list context, nothing else", () => {
  const list = readFileSync(new URL("../src/chat-message-list/VirtuosoMessageList.tsx", import.meta.url), "utf8");
  const props = /export interface ItemContentProps<D, C> \{([^}]*)\}/.exec(list)?.[1].trim().split(/\s*;\s*/).filter(Boolean);
  assert.deepEqual(props, ["data: D", "context: C"]);
  const history = readFileSync(new URL("../src/ConversationHistory.tsx", import.meta.url), "utf8");
  assert.doesNotMatch(history, /useVirtuosoMethods|list\.data\.get\(\)\.filter/);
});
