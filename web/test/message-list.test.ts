import test from "node:test";
import assert from "node:assert/strict";
import {
  appendItems,
  createInitialState,
  prependItems,
  replaceMappedItems,
  setAtBottom,
} from "../src/chat-message-list/messageListLogic.ts";

test("new message counts exclude older pages and repeated streaming changes, and clear at the bottom", () => {
  let state = setAtBottom(
    createInitialState([{ id: "seen", text: "Earlier reply" }]),
    false,
  );
  state = appendItems(state, [{ id: "new", text: "H" }], false);
  assert.equal(state.unreadCount, 1);
  state = replaceMappedItems(state, [
    { id: "seen", text: "Earlier reply" },
    { id: "new", text: "Hello" },
  ]);
  assert.equal(state.unreadCount, 1);
  state = prependItems(state, [{ id: "older", text: "Loaded earlier" }]);
  assert.equal(state.unreadCount, 1);
  state = appendItems(state, [{ id: "next", text: "Another reply" }], false);
  assert.equal(state.unreadCount, 2);
  state = setAtBottom(state, true);
  assert.equal(state.unreadCount, 0);
});
