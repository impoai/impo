import test from "node:test";
import assert from "node:assert/strict";
import { ApiError, ImpoClient } from "../src/api/client.ts";
import { ConversationController } from "../src/api/conversation.ts";
import { queryKeysFor } from "../src/api/sync-logic.ts";
import { conversationSummary } from "../src/conversation-view.ts";
import type { Gadget, GadgetMember, Message } from "../src/api/types.ts";
import { othersAuthor } from "../src/family.ts";
import {
  canAttachIn,
  gadgetShareLabel,
  inviteBody,
  inviteErrorMessage,
  inviteLine,
  isGadgetMember,
  leaveDescription,
  leaveTitle,
  memberAction,
  memberTitle,
  removeMemberDescription,
  removeMemberTitle,
  shareHelp,
  shareTitle,
} from "../src/gadget-sharing.ts";

// contracts/gadget-sharing.md. An older server's gadget has no `share`.
const desk: Gadget = {
  pairingId: "p1",
  nodeId: "desk",
  name: "Desk",
  online: true,
  platform: null,
  version: null,
  capabilities: null,
  events: [],
  instructions: null,
};
const owned = (members: number, pending = 0): Gadget => ({
  ...desk,
  share: { role: "owner", members, pending },
});
const shared: Gadget = {
  ...desk,
  share: { role: "member", owner: { name: "Ann" }, membershipId: "m1" },
};

const member = (patch: Partial<GadgetMember> = {}): GadgetMember => ({
  id: "m1",
  status: "active",
  name: "Bo",
  contact: "b•••@example.com",
  invitedAt: "2026-11-01T00:00:00Z",
  acceptedAt: "2026-11-01T01:00:00Z",
  ...patch,
});

test("the list says who shared a member's gadget and how many people use an owner's", () => {
  assert.equal(gadgetShareLabel(shared), "Shared by Ann");
  assert.equal(gadgetShareLabel(owned(1)), "Shared with 1 person");
  assert.equal(gadgetShareLabel(owned(3, 2)), "Shared with 3 people");
  // Pending invites alone do not share the gadget yet.
  assert.equal(gadgetShareLabel(owned(0, 2)), undefined);
  assert.equal(gadgetShareLabel(desk), undefined);
  assert.equal(isGadgetMember(shared), true);
  assert.equal(isGadgetMember(owned(2)), false);
  assert.equal(isGadgetMember(desk), false);
  assert.equal(isGadgetMember(undefined), false);
});

test("an invite names who shared which gadget", () => {
  assert.equal(
    inviteLine({
      id: "i1",
      gadget: { name: "Desk" },
      from: { name: "Ann" },
      invitedAt: "2026-11-01T00:00:00Z",
      expiresAt: "2026-11-15T00:00:00Z",
    }),
    "Ann shared Desk with you",
  );
});

test("members show their name, else their contact; invites show Invited and the contact", () => {
  assert.equal(memberTitle(member()), "Bo");
  assert.equal(memberTitle(member({ name: null })), "b•••@example.com");
  assert.equal(memberTitle(member({ name: "  " })), "b•••@example.com");
  assert.equal(
    memberTitle(member({ status: "pending", name: null, acceptedAt: null })),
    "Invited · b•••@example.com",
  );
  assert.equal(memberAction(member()), "Remove");
  assert.equal(memberAction(member({ status: "pending" })), "Cancel invite");
  assert.equal(
    `${removeMemberTitle(member())} ${removeMemberDescription("Desk")}`,
    "Remove Bo? They lose access to Desk and its conversation.",
  );
  assert.equal(
    removeMemberTitle(member({ status: "pending", name: null })),
    "Remove b•••@example.com?",
  );
});

test("leaving and sharing use the shared copy", () => {
  assert.equal(
    `${leaveTitle("Desk")} ${leaveDescription}`,
    "Leave Desk? You lose access to it and its conversation.",
  );
  assert.equal(shareTitle("Desk"), "Share Desk");
  assert.equal(
    shareHelp("Desk"),
    "They can talk to Desk, use Live and control it. Only you can rename, share or remove it.",
  );
});

test("an invite with @ goes as an email, anything else as a phone number without spaces", () => {
  assert.deepEqual(inviteBody(" ann@example.com "), {
    email: "ann@example.com",
  });
  assert.deepEqual(inviteBody("+1 415 555 0100"), { phone: "+14155550100" });
  // The server checks E.164; the client only removes spaces.
  assert.deepEqual(inviteBody("415-555"), { phone: "415-555" });
  assert.equal(inviteBody(""), undefined);
  assert.equal(inviteBody("   "), undefined);
});

test("invite errors read by their code, and any other error by the server's message", () => {
  const error = (code: string, message = "Server says no.") =>
    new ApiError(message, 400, code, false);
  assert.equal(
    inviteErrorMessage(error("invalid_contact")),
    "Enter an email address or a phone number with its country code.",
  );
  assert.equal(
    inviteErrorMessage(error("account_not_found")),
    "No Impo account uses this phone number yet.",
  );
  assert.equal(
    inviteErrorMessage(error("already_member")),
    "They already use this gadget or have an invite.",
  );
  assert.equal(
    inviteErrorMessage(error("member_limit")),
    "A gadget can be shared with at most 10 people.",
  );
  assert.equal(
    inviteErrorMessage(error("cannot_invite_self")),
    "You already own this gadget.",
  );
  assert.equal(
    inviteErrorMessage(
      error("owner_only", "Only the gadget's owner can do this."),
    ),
    "Only the gadget's owner can do this.",
  );
  assert.equal(inviteErrorMessage(new Error("Offline.")), "Offline.");
});

const typed = (patch: Partial<Message> = {}): Message => ({
  id: "u1",
  role: "user",
  sequence: 1,
  text: "Turn on the lamp",
  status: "completed",
  createdAt: "2026-11-03T09:00:00Z",
  ...patch,
});

test("someone else's typed message is on the left with their initials while the gadget is shared", () => {
  const owner = { role: "owner" } as const;
  assert.deepEqual(
    othersAuthor(typed({ author: { name: "Bo", self: false } }), owner),
    { kind: "member", name: "Bo", imageUrl: null },
  );
  assert.deepEqual(
    othersAuthor(typed({ author: { name: "Ann", self: false } }), {
      role: "member",
    }),
    { kind: "member", name: "Ann", imageUrl: null },
  );
  // Own messages look as before.
  assert.equal(
    othersAuthor(typed({ author: { name: "Ann", self: true } }), owner),
    undefined,
  );
  // Without access the conversation is not shared: authors kept from earlier reads are not shown.
  assert.equal(
    othersAuthor(typed({ author: { name: "Bo", self: false } }), undefined),
    undefined,
  );
  assert.equal(othersAuthor(typed(), owner), undefined);
  // Replies keep their own presentation.
  assert.equal(
    othersAuthor(
      typed({ role: "assistant", author: { name: "Bo", self: false } }),
      owner,
    ),
    undefined,
  );
});

test("a member cannot attach files in a shared gadget's conversation", () => {
  assert.equal(canAttachIn({ role: "member" }, undefined), false);
  assert.equal(canAttachIn(undefined, shared), false);
  assert.equal(canAttachIn({ role: "owner" }, owned(2)), true);
  assert.equal(canAttachIn(undefined, desk), true);
  assert.equal(canAttachIn(undefined, undefined), true);
});

test("a gadgets notice refreshes the gadgets, the invites and the member lists", () => {
  assert.deepEqual(queryKeysFor("gadgets"), [
    ["/gadgets"],
    ["/gadgets/invites"],
    ["gadget-members"],
  ]);
});

function fixture(pages: Array<Record<string, unknown>>) {
  const api = new ImpoClient(
    "ann",
    async () => "test",
    async () =>
      Response.json({
        conversationId: "c1",
        taskId: "t1",
        title: "Desk",
        messages: [],
        activeSubmissions: [],
        hasMore: false,
        nextAfterSequence: 0,
        nextBeforeSequence: 0,
        ...pages.shift(),
      }),
  );
  return api;
}

test("each read sets the conversation's access and keeps message authors", async () => {
  const api = fixture([
    {
      access: { role: "member" },
      messages: [
        typed({ author: { name: "Ann", self: false } }),
        typed({ id: "u2", sequence: 2, author: { name: "Bo", self: true } }),
      ],
      nextAfterSequence: 2,
    },
    { access: { role: "member" } },
    {},
  ]);
  const controller = new ConversationController(
    api,
    "/tasks/t1/conversation",
    () => {},
  );
  try {
    await controller.refresh();
    const first = controller.state.access;
    assert.deepEqual(first, { role: "member" });
    assert.deepEqual(
      controller.state.messages.map((m) => othersAuthor(m, first)?.name),
      ["Ann", undefined],
    );
    assert.equal(conversationSummary(controller.state).access, first);
    // The same role keeps its object, so the page around the list does not redraw.
    await controller.refresh();
    assert.equal(controller.state.access, first);
    // A read without access: the gadget has no members now.
    await controller.refresh();
    assert.equal(controller.state.access, undefined);
  } finally {
    controller.close();
    api.close();
  }
});

test("an unshared conversation has no access", async () => {
  const api = fixture([{ messages: [typed()] }]);
  const controller = new ConversationController(
    api,
    "/tasks/t1/conversation",
    () => {},
  );
  try {
    await controller.refresh();
    assert.equal(controller.state.access, undefined);
    assert.equal(controller.state.messages[0]?.author, undefined);
  } finally {
    controller.close();
    api.close();
  }
});
