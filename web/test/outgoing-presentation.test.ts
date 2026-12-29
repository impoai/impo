import assert from "node:assert/strict";
import test from "node:test";
import { deliveryPresentation, startsReply } from "../src/outgoing-presentation";

test("the one mark place beside an own bubble: the indicator while it is sent, the failure mark when it failed, nothing once accepted", () => {
  assert.deepEqual((["preparing", "sending", "failed", "accepted"] as const).map((phase) => deliveryPresentation({ phase })),
    ["indicator", "indicator", "failed", "none"]);
  assert.equal(deliveryPresentation(undefined), "none", "a message with no local delivery shows nothing");
});

test("only agent commands start a reply", () => {
  for (const path of ["/family/main-chat/messages", "/family/main-chat/voice-messages"])
    assert.equal(startsReply(path), false, path);
  for (const path of ["/conversation/messages", "/tasks/t1/messages", "/tasks", "/family/main-chat/agent"])
    assert.equal(startsReply(path), true, path);
});
