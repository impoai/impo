import test from "node:test";
import assert from "node:assert/strict";
import {
  gadgetsHint,
  matchingTasks,
  moreLabel,
  moreMark,
  rewindRow,
  goesBack,
  settlesOpen,
  swipeDecision,
} from "../src/sidebar-model";

test("the Gadgets row's hint counts online gadgets, then all of them, and waits for the list", () => {
  assert.equal(gadgetsHint(undefined), undefined);
  assert.equal(gadgetsHint([]), "Set up a gadget");
  assert.equal(gadgetsHint([{ online: false }]), "1 gadget");
  assert.equal(gadgetsHint([{ online: false }, { online: false }]), "2 gadgets");
  assert.equal(gadgetsHint([{ online: true }, { online: false }, { online: true }]), "2 online");
});

test("the Rewind row has a control only where this client can record", () => {
  assert.deepEqual(rewindRow(undefined, false), { hint: "Record a conversation", busy: false });
  assert.deepEqual(rewindRow(undefined, true), { hint: "Record a conversation", busy: false });
  assert.deepEqual(rewindRow({ available: false, status: "idle" }, true), {
    hint: "Record a conversation",
    busy: false,
  });
  assert.deepEqual(rewindRow({ available: true, status: "idle" }, true), {
    hint: "Record a conversation",
    control: "start",
    busy: false,
  });
  assert.deepEqual(rewindRow({ available: true, status: "starting" }, true), {
    hint: "Record a conversation",
    control: "start",
    busy: true,
  });
  assert.deepEqual(rewindRow({ available: true, status: "recording" }, true), {
    hint: "Recording",
    control: "stop",
    busy: false,
  });
  assert.deepEqual(rewindRow({ available: true, status: "ending" }, true), {
    hint: "Recording",
    control: "stop",
    busy: true,
  });
});

test("More carries a dot for new Moments posts or a connection to reconnect, and its label says which", () => {
  assert.equal(moreMark(false, 0), false);
  assert.equal(moreMark(true, 0), true);
  assert.equal(moreMark(false, 2), true);
  assert.equal(moreLabel(false, 0), "More");
  assert.equal(moreLabel(true, 0), "More, New posts");
  assert.equal(moreLabel(false, 1), "More, 1 connection needs reconnecting");
  assert.equal(moreLabel(true, 2), "More, New posts, 2 connections need reconnecting");
});

test("Search tasks filters by title, ignoring case and outer spaces, and keeps the order", () => {
  const tasks = [{ title: "Plan the trip" }, { title: "FDE notes" }, { title: "Trip budget" }];
  assert.deepEqual(matchingTasks(tasks, ""), tasks);
  assert.deepEqual(matchingTasks(tasks, "   "), tasks);
  assert.deepEqual(matchingTasks(tasks, " TRIP "), [tasks[0], tasks[2]]);
  assert.deepEqual(matchingTasks(tasks, "nothing"), []);
  assert.notEqual(matchingTasks(tasks, ""), tasks);
});

test("a swipe is decided once, at 10px: rightward from the leading edge opens, leftward from anywhere closes", () => {
  assert.equal(swipeDecision("fromEdge", 12, 0, 0), "wait");
  assert.equal(swipeDecision("fromEdge", 40, 0, 0), "leave");
  assert.equal(swipeDecision("fromEdge", 40, 60, 0), "leave");
  assert.equal(swipeDecision("fromEdge", 12, 9, 2), "wait");
  assert.equal(swipeDecision("fromEdge", 12, 12, 3), "take");
  assert.equal(swipeDecision("fromEdge", 28, 12, 3), "take");
  assert.equal(swipeDecision("fromEdge", 12, -12, 3), "leave");
  assert.equal(swipeDecision("fromEdge", 12, 12, 12), "leave");
  assert.equal(swipeDecision("leftward", 200, -12, 3), "take");
  assert.equal(swipeDecision("leftward", 200, 12, 3), "leave");
  assert.equal(swipeDecision("leftward", 200, -4, 30), "leave");
  assert.equal(swipeDecision("leftward", 200, -6, 2), "wait");
});

test("a released drag closes past half the width at its expected stop; More goes back past 110px or a flick to 260px", () => {
  assert.equal(settlesOpen(390, -100, 0), true);
  assert.equal(settlesOpen(390, -200, 0), false);
  assert.equal(settlesOpen(390, -60, -800), false);
  assert.equal(settlesOpen(390, -150, 400), true);
  assert.equal(goesBack(120, 0), true);
  assert.equal(goesBack(80, 0), false);
  assert.equal(goesBack(80, 800), true);
  assert.equal(goesBack(-40, 0), false);
});
