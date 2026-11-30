import assert from "node:assert/strict";
import test from "node:test";
import type { DeliveryPhase } from "../src/api/outgoing-delivery";
import { deliveryPresentation, replyAwaited, startsReply } from "../src/outgoing-presentation";

const local = (phase: DeliveryPhase, path = "/conversation/messages") => ({ delivery: { phase }, command: { path } });

test("a message being sent shows only the indicator beside its bubble; only a failed one adds a line", () => {
  assert.deepEqual((["preparing", "sending", "failed", "accepted"] as const).map((phase) => deliveryPresentation({ phase })),
    ["indicator", "indicator", "line", "none"]);
  assert.equal(deliveryPresentation(undefined), "none", "a message with no local delivery shows nothing");
});

test("Thinking… shows from the moment a message that starts a reply is sending, so acceptance only removes the indicator", () => {
  for (const path of ["/conversation/messages", "/tasks/t1/messages", "/tasks", "/family/main-chat/agent"])
    assert.equal(replyAwaited(false, [local("sending", path)]), true, path);
  assert.equal(replyAwaited(false, [local("preparing")]), true);
  assert.equal(replyAwaited(true, [local("accepted")]), true, "after acceptance the run keeps it");
  assert.equal(replyAwaited(false, [local("failed")]), false, "a failed message waits for no reply");
  assert.equal(replyAwaited(false, [local("accepted")]), false);
  assert.equal(replyAwaited(false, []), false);
});

test("a member's message to the Group starts no reply, so it shows no Thinking…", () => {
  assert.equal(startsReply("/family/main-chat/messages"), false);
  assert.equal(replyAwaited(false, [local("sending", "/family/main-chat/messages")]), false);
  assert.equal(startsReply("/family/main-chat/agent"), true);
});
