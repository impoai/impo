import assert from "node:assert/strict";
import test from "node:test";
import type { Message } from "./api/types";
import { GROUP_ASK_IDLE_MS, groupAgentIntroSeenAfter, groupAskAfterSend, groupDestination, isGroupAskOn, isGroupQuestion, showsGroupAgentIntro } from "./group-ask";

test("Summon mode stays on after sending and expires at ten idle minutes", () => {
  assert.equal(isGroupAskOn(null, 0), false);
  const deadline = GROUP_ASK_IDLE_MS;
  const sentAt = deadline - 1;
  assert.equal(isGroupAskOn(deadline, sentAt), true);
  const extended = groupAskAfterSend(deadline, sentAt, GROUP_ASK_IDLE_MS);
  assert.equal(isGroupAskOn(extended, deadline), true);
  assert.equal(isGroupAskOn(extended, sentAt + GROUP_ASK_IDLE_MS), false);
  assert.equal(groupAskAfterSend(deadline, deadline, GROUP_ASK_IDLE_MS), null);
  assert.equal(groupAskAfterSend(null, 0, GROUP_ASK_IDLE_MS), null);
});

test("text stays plain when sent to Impo and the once action leaves the switch off", () => {
  const deadline = null;
  const text = "What should we bring?";
  assert.equal(groupDestination(true, text, false), "agent");
  assert.equal(groupAskAfterSend(deadline, 0, GROUP_ASK_IDLE_MS), null);
  assert.equal(groupDestination(isGroupAskOn(deadline, 0), text, false), "members");
  assert.equal(groupDestination(false, "@impo What should we bring?", false), "legacy-agent");
  assert.equal(groupDestination(false, "> @impo\n\nJust replying", false), "members");
  assert.equal(groupDestination(false, "Turn on the light", true), "legacy-agent");
});

test("a group question can be identified from anyone's history", () => {
  const message: Message = { id: "question", sequence: 10, role: "user", text: "What should we bring?", status: "completed",
    createdAt: "2026-12-05T00:00:00Z", addressedTo: "agent", author: { name: "Isa", self: false } };
  assert.equal(isGroupQuestion(message), true);
  assert.equal(isGroupQuestion({ role: "user", text: "@ENO What should we bring?" }), true);
  assert.equal(isGroupQuestion({ role: "user", text: "> @ENO What should we bring?\n\nI have a bag" }), false);
  assert.equal(isGroupQuestion({ ...message, role: "assistant" }), false);
});

test("the group agent introduction stays hidden on this device after acknowledgment or switch-on", () => {
  assert.equal(showsGroupAgentIntro(true, false, false), true);
  assert.equal(showsGroupAgentIntro(false, false, false), false);
  assert.equal(showsGroupAgentIntro(true, true, false), false);
  assert.equal(showsGroupAgentIntro(true, false, groupAgentIntroSeenAfter(false, "dismiss")), false);
  assert.equal(showsGroupAgentIntro(true, false, groupAgentIntroSeenAfter(false, "switch-on")), false);
  assert.equal(groupAgentIntroSeenAfter(false, "switch-off"), false);
  assert.equal(groupAgentIntroSeenAfter(true, "switch-off"), true);
});
