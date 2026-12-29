import assert from "node:assert/strict";
import test from "node:test";
import { appendHomeQuestion, draftDestination, editChatDraft, readChatDraft, reconcileDraftGadget, writeChatDraft } from "../src/chat-draft";

const selected = { text: "@Kitchen lamp check the light", gadget: { pairingId: "lamp-1", label: "Kitchen lamp" } };
const kitchenLamp = { pairingId: "lamp-1", name: "Kitchen lamp" };

test("a Home question appends to the existing draft and keeps its Files reference for Ask Impo", () => {
  const question = "Where is everyone now?";
  const file = { itemId: "21dc9d52-58af-4fd1-ab26-8bbc687c5386", name: "Plan.md" };
  const result = appendHomeQuestion({ text: "> earlier\n\nExisting text\n", file, fileAsk: false }, question);
  assert.equal(result.text, "> earlier\n\nExisting text\n\n" + question);
  assert.equal(result.file, file);
  assert.equal(result.fileAsk, true);
  assert.equal(appendHomeQuestion({ text: " " }, question).text, question);
  const addressed = appendHomeQuestion(selected, question);
  assert.equal(addressed.text, selected.text + "\n\n" + question);
  assert.deepEqual(draftDestination(addressed, true, "family"), { kind: "default" });
});

test("chat drafts restore legacy strings as text and keep new gadget selections in the same record", () => {
  for (const text of ["draft", "@Kitchen lamp", '{"text":"literal JSON"}', "\0impo-chat-draft:1:literal"]) {
    assert.deepEqual(readChatDraft(text), { text });
    assert.deepEqual(readChatDraft(writeChatDraft({ text })), { text });
  }
  assert.deepEqual(readChatDraft(writeChatDraft(selected)), selected);
});

test("a restored selection waits for the active space's gadget list before it can send", () => {
  const restored = readChatDraft(writeChatDraft(selected));
  const pending = reconcileDraftGadget(restored, undefined);
  assert.equal(pending, restored);
  assert.deepEqual(draftDestination(pending, false, "family"), { kind: "checking" });

  const valid = reconcileDraftGadget(restored, [kitchenLamp]);
  assert.deepEqual(draftDestination(valid, true, "family"), {
    kind: "gadget", target: { pairingId: "lamp-1", scope: "family" },
  });
  assert.deepEqual(draftDestination(valid, true, "personal"), {
    kind: "gadget", target: { pairingId: "lamp-1", scope: "personal" },
  });
});

test("a missing pairing keeps draft text and cannot silently fall back or pick a device with the same name", () => {
  const missing = reconcileDraftGadget(selected, [{ ...kitchenLamp, pairingId: "different-lamp" }]);
  assert.deepEqual(missing, { text: selected.text, gadget: { label: "Kitchen lamp", pairingId: null } });
  assert.deepEqual(readChatDraft(writeChatDraft(missing)), missing);
  assert.deepEqual(draftDestination(missing, true, "family"), { kind: "missing" });
  const mentionDeleted = editChatDraft(missing, "check the light");
  assert.deepEqual(draftDestination(mentionDeleted, true, "family"), { kind: "default" });
  assert.deepEqual(readChatDraft(writeChatDraft(mentionDeleted)), { text: "check the light" });
  assert.deepEqual(draftDestination(editChatDraft(missing, missing.text, { pairingId: "different-lamp", label: "Kitchen lamp" }), true, "family"), {
    kind: "gadget", target: { pairingId: "different-lamp", scope: "family" },
  });
});

test("the same pairing renamed in the active space updates the addressed words and keeps quoted words intact", () => {
  const draft = { ...selected, text: "> @Kitchen lamp earlier\n\n" + selected.text };
  const renamed = reconcileDraftGadget(draft, [{ ...kitchenLamp, name: "Hall lamp" }]);
  assert.equal(renamed.text, "> @Kitchen lamp earlier\n\n@Hall lamp check the light");
  assert.deepEqual(renamed.gadget, { pairingId: "lamp-1", label: "Hall lamp" });
  assert.equal(editChatDraft(renamed, "> @Hall lamp quote\n\ncheck the light").gadget, undefined);
  assert.equal(editChatDraft(renamed, "@impo " + renamed.text, null).gadget, undefined);
});
