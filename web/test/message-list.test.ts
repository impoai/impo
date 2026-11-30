import test from "node:test";
import assert from "node:assert/strict";
import { countsAsUnread } from "../src/conversation-view.ts";
import type { Message } from "../src/api/types.ts";
import {
  isAtConversationBottom,
  appendItems,
  createInitialState,
  prependItems,
  replaceMappedItems,
  setAtBottom,
} from "../src/chat-message-list/messageListLogic.ts";

test("user messages never increase the badge, including mixed incoming batches", () => {
  const message = (id: string, role: string, sequence: number): Message => ({
    id,
    role,
    sequence,
    text: id,
    status: "completed",
    createdAt: "2026-10-29T00:00:00Z",
  });
  let state = setAtBottom(
    createInitialState([message("seen", "user", 1)]),
    false,
  );
  state = appendItems(
    state,
    [message("sent", "user", 2)],
    false,
    countsAsUnread,
  );
  assert.equal(state.unreadCount, 0);
  state = appendItems(
    state,
    [message("reply", "assistant", 3), message("other-device", "user", 4)],
    false,
    countsAsUnread,
  );
  assert.equal(state.unreadCount, 1);
  state = replaceMappedItems(
    state,
    state.items.map((m) => ({ ...m, text: m.text + " more" })),
  );
  assert.equal(state.unreadCount, 1);
  state = prependItems(state, [message("older", "assistant", 0)]);
  assert.equal(state.unreadCount, 1);
  state = setAtBottom(state, true);
  assert.equal(state.unreadCount, 0);
});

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

test("a small upward scroll stays in history when new messages arrive", () => {
  for (const distance of [2, 10, 23, 24, 39, 80]) {
    const atBottom = isAtConversationBottom(distance);
    assert.equal(atBottom, false);
    let state = setAtBottom(createInitialState([{ id: "seen" }]), atBottom);
    state = appendItems(state, [{ id: "new" }], ({ atBottom }) =>
      atBottom ? "auto" : false,
    );
    assert.equal(state.atBottom, false);
    assert.equal(state.unreadCount, 1);
  }
  for (const distance of [-20, 0, 0.5, 1]) {
    assert.equal(isAtConversationBottom(distance), true);
  }
});
