import test from "node:test";
import assert from "node:assert/strict";
import {
  conversationCallTarget,
  callReturnPath,
} from "../src/conversation-call.ts";

test("existing conversation pages offer Call with their own binding", () => {
  const main = conversationCallTarget({ mainChat: true, name: "Momo" });
  assert.ok(main);
  assert.equal(main.taskId, undefined);
  for (const name of ["Task", "Branch", "Trigger run", "Desk Buddy"]) {
    const target = conversationCallTarget({ taskId: "task-1", name });
    const query = new URL(target!.path, "https://example.test").searchParams;
    assert.equal(target?.taskId, "task-1");
    assert.equal(query.get("taskId"), "task-1");
    assert.equal(query.get("name"), name);
  }
  assert.equal(conversationCallTarget({ name: "New conversation" }), undefined);
  assert.equal(
    conversationCallTarget({ name: "Gadget without conversation" }),
    undefined,
  );
  assert.equal(
    conversationCallTarget({ mainChat: true, name: "Family", family: true }),
    undefined,
  );
  assert.equal(
    conversationCallTarget({
      taskId: "task-1",
      name: "Family task",
      family: true,
    }),
    undefined,
  );
});

test("Call returns to its conversation, including encoded gadget and Task ids", () => {
  assert.equal(callReturnPath(null, null), "/");
  assert.equal(callReturnPath("task-1", null), "/tasks/task-1");
  const target = conversationCallTarget({
    taskId: "task-1",
    name: "Desk & light",
    gadgetId: "desk/1",
  });
  const query = new URL(target!.path, "https://example.test").searchParams;
  assert.equal(
    callReturnPath(query.get("taskId"), query.get("gadget")),
    "/gadgets/desk%2F1",
  );
});

test("a Call opened from a gadget Device tab returns to that tab", () => {
  const target = conversationCallTarget({
    taskId: "task-1",
    name: "Desk",
    gadgetId: "desk",
    gadgetView: "device",
  });
  const query = new URL(target!.path, "https://example.test").searchParams;
  assert.equal(
    callReturnPath(query.get("taskId"), query.get("gadget"), query.get("view")),
    "/gadgets/desk?view=device",
  );
  assert.equal(
    callReturnPath("task-1", "desk", "anything-else"),
    "/gadgets/desk",
  );
});
