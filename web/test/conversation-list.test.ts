import test from "node:test";
import assert from "node:assert/strict";
import {
  lastModifiedLabel,
  listedConversations,
} from "../src/conversation-list.ts";
import type { Task } from "../src/api/types.ts";

const task = (taskId: string, extra: Partial<Task> = {}): Task => ({
  taskId,
  conversationId: `c-${taskId}`,
  title: taskId,
  status: "completed",
  createdAt: "2026-10-01T00:00:00Z",
  ...extra,
});

test("listed conversations keep page order without idle, gadget or repeated rows", () => {
  const pages = [
    { tasks: [task("a"), task("b", { status: "idle" }), task("g")], nextCursor: "x" },
    { tasks: [task("a"), task("c")], nextCursor: null },
  ];
  assert.deepEqual(
    listedConversations(pages, [{ conversation: { taskId: "g" } }]).map((t) => t.taskId),
    ["a", "c"],
  );
});

test("task pages supply rows before there is a gadget list", () => {
  const pages = [{ tasks: [task("task"), task("gadget-task")] }];
  assert.deepEqual(listedConversations(pages).map((row) => row.taskId), ["task", "gadget-task"]);
  assert.deepEqual(
    listedConversations(pages, [{ conversation: { taskId: "gadget-task" } }]).map((row) => row.taskId),
    ["task"],
  );
});

test("the time label matches iOS for the first week", () => {
  const now = Date.parse("2026-10-27T12:00:00Z");
  const at = (iso: string) => lastModifiedLabel(task("t", { updatedAt: iso }), now);
  assert.equal(at("2026-10-27T11:59:30Z"), "Just now");
  assert.equal(at("2026-10-27T11:55:00Z"), "5m ago");
  assert.equal(at("2026-10-27T09:00:00Z"), "3h ago");
  assert.equal(at("2026-10-25T12:00:00Z"), "2d ago");
  assert.match(at("2026-10-13T12:00:00Z"), /week/);
  // Without updatedAt the latest run time counts.
  assert.equal(
    lastModifiedLabel(task("t", { lastRunCompletedAt: "2026-10-27T11:00:00Z" }), now),
    "1h ago",
  );
});
