import assert from "node:assert/strict";
import test from "node:test";
import { renderToStaticMarkup } from "react-dom/server";
import { createElement } from "react";
import { memberMentionChoices, sentMentions } from "../../contracts/main-chat-mentions";
import { editChatDraft, readChatDraft, writeChatDraft } from "../src/chat-draft";
import { mentionCandidates, mentionTargets } from "../src/ChatMentions";
import { groupMuted, settleGroupMutes, showGroupMuted, withGroupMutes } from "../src/group-mute";
import { draftLine, groupRowPreview, insertMention, keptMentions, unreadMention } from "../src/member-mentions";
import { MessageText } from "../src/MessageText";
import type { FamilyPerson } from "../src/family";
import type { Gadget, Message } from "../src/api/types";

const ana = { userId: "u-ana", name: "Ana Lee" };
const wang = { userId: "u-wang", name: "王芳" };
const person = (userId: string, name: string): FamilyPerson => ({ userId, name, imageUrl: null, self: false });

test("the @ list holds Impo, then the members in match order, then the gadgets, with no row limit", () => {
  const odie = { pairingId: "p-1", name: "odie" } as Gadget;
  const people = [person("u-ana", "Ana Lee"), person("u-wang", "王芳"), person("u-dan", "Dan Ana"),
    ...Array.from({ length: 8 }, (_, index) => person(`u-${index}`, `Member ${index}`))];
  const targets = mentionTargets("impo", [odie], true, people);
  assert.deepEqual(mentionCandidates(targets, "").map((target) => target.label).slice(0, 4), ["impo", "Ana Lee", "王芳", "Dan Ana"]);
  assert.equal(mentionCandidates(targets, "").length, 13, "the menu scrolls instead of cutting off");
  assert.equal(mentionCandidates(targets, "").at(-1)?.label, "odie");
  assert.deepEqual(mentionCandidates(targets, "an").map((target) => target.label), ["Ana Lee", "Dan Ana"]);
  assert.deepEqual(mentionCandidates(targets, "王").map((target) => target.label), ["王芳"]);
  assert.deepEqual(mentionTargets("impo", [odie], false, people).map((target) => target.label), ["odie"], "Personal has no members");
});

test("a name splits into words at every Unicode space, as on Android", () => {
  const members = ["Kalee", "Ana\u1680Lee", "Bo\u3000Lee", "Cy\u00A0Lee", "Di\u2028Lee", "Ed\uFEFFLee", "Fy\tLee"].map((name) => ({ name }));
  assert.deepEqual(memberMentionChoices(members, "lee").map((member) => member.name), [...members.slice(1), members[0]].map((member) => member.name));
});

test("holding a picture adds the name, or completes a lone @", () => {
  assert.equal(insertMention("", "Ana Lee"), "@Ana Lee ");
  assert.equal(insertMention("hi", "Ana Lee"), "hi @Ana Lee ");
  assert.equal(insertMention("hi ", "Ana Lee"), "hi @Ana Lee ");
  assert.equal(insertMention("hi @", "王芳"), "hi @王芳 ");
  assert.equal(insertMention("mail@", "王芳"), "mail@ @王芳 ");
});

test("a draft keeps the people it still names, survives a reload and sends only them", () => {
  let draft = editChatDraft({ text: "" }, "@Ana Lee ", undefined, ana);
  draft = editChatDraft(draft, "@Ana Lee @王芳 ", undefined, wang);
  assert.deepEqual(draft.members, [ana, wang]);
  assert.equal(editChatDraft(draft, draft.text), draft, "an unchanged edit keeps the same draft");
  const reloaded = readChatDraft(writeChatDraft(draft));
  assert.deepEqual(reloaded, { text: "@Ana Lee @王芳 ", members: [ana, wang] });
  const edited = editChatDraft(draft, "@王芳 ");
  assert.deepEqual(edited.members, [wang]);
  assert.equal(editChatDraft(edited, "hello").members, undefined);
  assert.deepEqual(sentMentions("> @Ana Lee said\n\n@王芳 ok", [ana, wang]), ["u-wang"]);
  assert.equal(keptMentions("no names", [ana]), undefined);
  assert.equal(readChatDraft("plain").members, undefined);
});

test("the Mentioned button leads to the oldest unseen mention after the read position", () => {
  const message = (id: string, sequence: number, self: boolean, author = false) => ({
    id, sequence, role: "user", author: { name: "Ana", self: author }, mentions: [{ userId: "u", name: "Me", self }],
  } as Pick<Message, "id" | "sequence" | "role" | "author" | "mentions">);
  const messages = [message("a", 3, true), message("b", 6, false), message("c", 7, true, true), message("d", 8, true), message("e", 9, true)];
  assert.equal(unreadMention(messages, 4, new Set())?.id, "d");
  assert.equal(unreadMention(messages, 4, new Set(["d"]))?.id, "e");
  assert.equal(unreadMention(messages, 9, new Set()), undefined);
  assert.equal(unreadMention(messages, undefined, new Set()), undefined);
});

test("a row shows [Mentioned] first, then [Draft] with the draft's first line", () => {
  assert.deepEqual(groupRowPreview(true, "hello"), { kind: "mentioned" });
  assert.deepEqual(groupRowPreview(false, "> quoted\n\n  first line\nsecond"), { kind: "draft", text: "first line" });
  assert.deepEqual(groupRowPreview(false, "   \n"), { kind: "message" });
  assert.deepEqual(groupRowPreview(false, undefined), { kind: "message" });
  assert.equal(draftLine("> only a quote"), undefined);
});

test("a mute shows at once, stays until a read lists it, and a Group's own value counts otherwise", () => {
  const spaces = [{ ownerId: "P" }, { ownerId: "F" }, { ownerId: "G", muted: true }];
  assert.equal(groupMuted(spaces[2]), true);
  showGroupMuted("f", true);
  const shown = withGroupMutes(spaces, { overrides: new Map([["f", true]]) });
  assert.deepEqual(shown.map((space) => space.muted === true), [false, true, true]);
  assert.equal(groupMuted({ ownerId: "F" }), true);
  settleGroupMutes([{ ownerId: "F" }]);
  assert.equal(groupMuted({ ownerId: "F" }), true, "a read before the save keeps the change");
  settleGroupMutes([{ ownerId: "F", muted: true }]);
  assert.equal(groupMuted({ ownerId: "F" }), false, "once a read lists it, the Group's own value counts");
  showGroupMuted("f", undefined);
});

test("a bubble draws mentions bold and keeps the text as typed", () => {
  const html = renderToStaticMarkup(createElement(MessageText, { text: "@王芳 see https://impo.ai/@王芳 and @Ana Lee!", mentions: ["王芳", "Ana Lee"] }));
  assert.equal((html.match(/class="message-mention"/g) ?? []).length, 2, "the mention inside the link stays part of the link");
  assert.match(html, /<strong class="message-mention">@王芳<\/strong>/);
  assert.match(html, /<strong class="message-mention">@Ana Lee<\/strong>!/);
  const plain = renderToStaticMarkup(createElement(MessageText, { text: "@王芳 hi" }));
  assert.doesNotMatch(plain, /message-mention/, "a message without mentions reads as plain text");
});
