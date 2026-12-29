import assert from "node:assert/strict";
import test from "node:test";
import { JSDOM } from "jsdom";
import { HistorySelection, hasHistorySelection, pauseProgrammaticScroll } from "../src/history-selection";
import { createInitialState, resumeMessageList } from "../src/chat-message-list/messageListLogic";

test("selection holds the rendered history and outgoing rows until release takes the latest batch once", () => {
  const selection = new HistorySelection<{ messages: string[]; outgoing: string[] }>();
  const visible = { messages: ["earlier", "streaming"], outgoing: [] };
  const partial = { messages: ["earlier", "streaming more"], outgoing: ["sending"] };
  const latest = { messages: ["older page", "earlier", "complete", "new reply"], outgoing: [] };
  assert.equal(selection.change(true, visible), "held");
  assert.equal(selection.view(partial), visible);
  assert.equal(selection.change(true, partial), undefined);
  assert.equal(selection.view(latest), visible);
  assert.equal(selection.change(false, visible), "released");
  assert.equal(selection.view(latest), latest);
  assert.equal(selection.takeResume(), true);
  assert.equal(selection.takeResume(), false);
});

test("only an actual selection in the conversation holds history", () => {
  const { window } = new JSDOM('<main><article><p class="message-body">Reply</p></article></main><p>Other page</p>');
  const scroller = window.document.querySelector("main")!;
  const selection = window.getSelection()!;
  const message = window.document.querySelector(".message-body")!;
  selection.selectAllChildren(message);
  assert.equal(hasHistorySelection(scroller, selection), true);
  selection.collapseToEnd();
  assert.equal(hasHistorySelection(scroller, selection), false);
  selection.selectAllChildren(window.document.querySelector("body > p")!);
  assert.equal(hasHistorySelection(scroller, selection), false);
  window.close();
});

test("queued follow-to-bottom and anchor scrolling are ignored until selection releases the scroller", () => {
  const calls: string[] = [];
  const scroller: Pick<HTMLElement, "scrollTo" | "scrollBy"> = {
    scrollTo: () => { calls.push("follow"); },
    scrollBy: () => { calls.push("anchor"); },
  };
  const release = pauseProgrammaticScroll(scroller);
  scroller.scrollTo({ top: 700 });
  scroller.scrollBy({ top: 40 });
  assert.deepEqual(calls, []);
  release();
  scroller.scrollBy({ top: 40 });
  assert.deepEqual(calls, ["anchor"]);
});

test("releasing a selection applies replacements and new messages without moving the visible anchor", () => {
  const earlier = { id: "earlier", text: "Earlier" };
  const live = { id: "live", text: "Streaming" };
  const finished = { ...live, text: "Final reply" };
  const inserted = { id: "older", text: "From an older page" };
  const incoming = { id: "new", text: "Another reply" };
  const before = createInitialState([earlier, live]);
  const latest = [inserted, earlier, finished, incoming];
  const result = resumeMessageList(before, latest, [{ index: 1, viewportOffset: 14, rowOffset: -9 }], message => message.id);
  assert.equal(result.state.items, latest);
  assert.equal(result.state.dataVersion, before.dataVersion + 1);
  assert.deepEqual(result.anchor, { index: 2, viewportOffset: 14, rowOffset: -9 });
  assert.equal(result.state.firstItemIndex + 2, before.firstItemIndex + 1);
  assert.equal(result.state.unreadCount, 1);
  assert.equal(result.state.pendingAppendBehavior, false);
});

test("an anchor that disappears gives way to the next surviving visible row", () => {
  const before = createInitialState(["previous", "removed", "next", "last"]);
  const result = resumeMessageList(before, ["previous", "next", "last"], [
    { index: 1, viewportOffset: -15, rowOffset: -20 },
    { index: 2, viewportOffset: 45, rowOffset: 40 },
  ], message => message);
  assert.deepEqual(result.anchor, { index: 1, viewportOffset: 45, rowOffset: 40 });
  assert.equal(result.state.firstItemIndex + 1, before.firstItemIndex + 2);
  assert.equal(result.state.unreadCount, 0);
});
