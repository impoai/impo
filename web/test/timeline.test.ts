import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import test from "node:test";
import { ChatTimeline, forwardCopy, type TimelineEntry, type TimelineRow } from "../src/api/timeline.ts";
import { terminal, type Message } from "../src/api/types.ts";

type FixtureEvent = Record<string, unknown> & { id?: string; after?: string[]; event: string };
type FixtureCase = { name: string; setup?: FixtureEvent[]; events: FixtureEvent[]; expect: { key: string; text?: string; open?: boolean; phase?: string }[] };
type Shown = { key: string; text: string; open: boolean; phase?: string; sequence?: number; server?: string; ended: boolean };

const fixture = JSON.parse(readFileSync(new URL("../../contracts/fixtures/timeline.json", import.meta.url), "utf8")) as { cases: FixtureCase[] };
const rules = {
  listed: (message: Message) => message.role !== "assistant" || !!message.text || message.status === "failed" || message.status === "cancelled",
  clientId: (message: Message) => message.clientMessageId,
};
const timeline = () => new ChatTimeline<string>(rules);

const shown = (entries: readonly TimelineEntry<string>[]): Shown[] => entries.map((entry) => ({
  key: entry.key, text: entry.server?.text ?? entry.local ?? "", open: entry.open, phase: entry.phase,
  sequence: entry.sequence, server: entry.server?.id, ended: !!entry.server && terminal(entry.server.status),
}));

function row(value: Record<string, unknown>): TimelineRow {
  const sequence = value.sequence as number | undefined;
  return {
    message: {
      id: value.id as string, role: value.role as string, sequence: sequence ?? 1_000_000, text: (value.text as string) ?? "",
      status: (value.status as string) ?? "completed", createdAt: "", clientMessageId: value.clientMessageId as string | undefined,
    },
    placed: sequence !== undefined, submissionId: value.submissionId as string | undefined, quiet: value.quiet === true,
  };
}

function apply(event: FixtureEvent, to: ChatTimeline<string>) {
  switch (event.event) {
    case "send":
      return to.send({
        clientId: event.clientId as string, phase: event.phase as "sending" | "sent" | "failed", wantsReply: event.wantsReply === true,
        local: (event.local as string) ?? "", serverMessageId: event.serverMessageId as string | undefined, sequence: event.sequence as number | undefined,
        submissionId: event.submissionId as string | undefined, replyMessageId: event.replyMessageId as string | undefined,
      });
    case "rows": return to.rows(((event.rows as Record<string, unknown>[]) ?? []).map(row));
    case "runs": return to.runs((event.active as string[]) ?? []);
    case "settle": return to.settle();
    case "delivered": return to.delivered(event.clientId as string);
    case "discard": return to.discard(event.clientId as string);
    case "remove": return to.remove((event.ids as string[]) ?? []);
    case "reset": return to.reset();
    default: assert.fail(`unknown event ${event.event}`);
  }
}

function check(before: Shown[], after: Shown[], event: FixtureEvent, at: string) {
  const keys = after.map((entry) => entry.key);
  assert.equal(new Set(keys).size, keys.length, `${at}: a key shows twice`);
  const servers = after.flatMap((entry) => entry.server ?? []);
  assert.equal(new Set(servers).size, servers.length, `${at}: one server message shows twice`);
  const mayRemove = ["discard", "remove", "reset", "settle"].includes(event.event);
  for (const entry of before) if (!keys.includes(entry.key)) assert.ok(mayRemove, `${at}: ${entry.key} left the list`);
  const was = before.map((entry) => entry.key);
  assert.deepEqual(was.filter((key) => keys.includes(key)), keys.filter((key) => was.includes(key)), `${at}: entries changed order`);
  const placed = after.flatMap((entry) => entry.sequence ?? []);
  assert.deepEqual(placed, [...placed].sort((a, b) => a - b), `${at}: sequences are out of order`);
  after.forEach((entry, index) => {
    if (entry.key.startsWith("reply:")) assert.equal(after[index - 1]?.key, entry.key.slice("reply:".length), `${at}: ${entry.key} is not under its question`);
    const old = before.find((value) => value.key === entry.key);
    if (old && !entry.ended) assert.ok(entry.text.length >= old.text.length, `${at}: ${entry.key} got shorter`);
  });
}

function orders(events: FixtureEvent[]): number[][] {
  const ids = events.map((event) => event.id);
  const needs = events.map((event) => (event.after ?? []).map((id) => ids.indexOf(id)));
  const result: number[][] = [];
  const extend = (order: number[]) => {
    if (order.length === events.length) return void result.push(order);
    events.forEach((_, index) => {
      if (!order.includes(index) && needs[index].every((need) => order.includes(need))) extend([...order, index]);
    });
  };
  extend([]);
  return result;
}

test("contracts/fixtures/timeline.json: every case in every order its events allow", () => {
  assert.ok(fixture.cases.length > 0);
  for (const value of fixture.cases) {
    const all = orders(value.events);
    assert.ok(all.length > 0, `${value.name}: no order satisfies the constraints`);
    for (const order of all) {
      const path = order.map((index) => value.events[index].id).join(" → ");
      const list = timeline();
      for (const event of value.setup ?? []) apply(event, list);
      for (const index of order) {
        const before = shown(list.entries);
        apply(value.events[index], list);
        check(before, shown(list.entries), value.events[index], `${value.name} [${path}] at ${value.events[index].id}`);
      }
      const result = shown(list.entries);
      assert.deepEqual(result.map((entry) => entry.key), value.expect.map((entry) => entry.key), `${value.name} [${path}]: keys`);
      result.forEach((entry, index) => {
        const want = value.expect[index];
        assert.equal(entry.text, want.text ?? "", `${value.name} [${path}]: text of ${entry.key}`);
        assert.equal(entry.open, want.open ?? false, `${value.name} [${path}]: open of ${entry.key}`);
        if (want.phase) assert.equal(entry.phase, want.phase, `${value.name} [${path}]: phase of ${entry.key}`);
      });
    }
  }
});

test("an event that changes nothing keeps the entries array and every entry object", () => {
  const list = timeline();
  const earlier = row({ id: "m1", role: "user", text: "Earlier", sequence: 1 });
  const reply = row({ id: "a1", role: "assistant", text: "Hel", status: "streaming", sequence: 2, submissionId: "s1" });
  list.runs(["s1"]);
  list.rows([earlier, reply]);
  const first = list.entries;
  list.rows([earlier, reply]);
  list.runs(["s1"]);
  assert.equal(list.entries, first, "the list draws nothing again");
  list.rows([earlier, { ...reply, message: { ...reply.message, text: "Hello" } }]);
  assert.notEqual(list.entries, first);
  assert.equal(list.entries[0], first[0], "a delta of one reply leaves the other rows as they were");
  assert.notEqual(list.entries[1], first[1]);
});

test("a user copy without text or files keeps what the row showed, and an equal merge is not a new copy", () => {
  const listed = rules.listed;
  const parts = [{ type: "data-instant-file", data: { fileId: "f" } }];
  const old: Message = { id: "m", role: "user", sequence: 2, text: "Photo", status: "completed", createdAt: "", clientMessageId: "c", parts };
  const bare: Message = { id: "m", role: "user", sequence: 2, text: "", status: "completed", createdAt: "" };
  assert.equal(forwardCopy(old, bare, listed), old);
  const full: Message = { ...bare, text: "Photo!", parts, clientMessageId: "c" };
  assert.equal(forwardCopy(old, full, listed), full);
});

test("another person's message with my client id is not my send", () => {
  const list = new ChatTimeline<string>({ ...rules, clientId: (message) => message.id === "peer" ? undefined : message.clientMessageId });
  list.send({ clientId: "c1", phase: "sending", wantsReply: false, local: "Hi" });
  list.rows([row({ id: "peer", role: "user", text: "Theirs", sequence: 5, clientMessageId: "c1" })]);
  assert.deepEqual(list.entries.map((entry) => entry.key), ["peer", "c1"]);
  list.rows([row({ id: "m6", role: "user", text: "Hi", sequence: 6, clientMessageId: "c1" })]);
  assert.deepEqual(list.entries.map((entry) => [entry.key, entry.server?.id]), [["peer", "peer"], ["c1", "m6"]]);
});
