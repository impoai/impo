import assert from "node:assert/strict";
import test from "node:test";
import { runInNewContext } from "node:vm";
import { readFileSync } from "node:fs";
import {
  widgetActivityScript,
  widgetActivityRelay,
  widgetPausedStyle,
} from "../src/generated-widget-activity";

test("hidden widget timers and animation frames pause without resetting model state or replaying a burst", () => {
  let now = 0,
    next = 0;
  const native = new Map<
    number,
    { at: number; callback: (time: number) => void }
  >();
  const later = (callback: (time: number) => void, delay = 0) => {
    const id = ++next;
    native.set(id, { at: now + delay, callback });
    return id;
  };
  let message!: (event: { source: object; data: object }) => void;
  const owner = { postMessage() {} },
    attributes = new Set<string>();
  const window = {
    setTimeout: later,
    clearTimeout: (id: number) => native.delete(id),
    requestAnimationFrame: (callback: (time: number) => void) =>
      later(callback, 16),
    cancelAnimationFrame: (id: number) => native.delete(id),
    setInterval: later,
    clearInterval: (id: number) => native.delete(id),
    addEventListener: (_name: string, listener: typeof message) => {
      message = listener;
    },
  };
  const document = {
    documentElement: {
      setAttribute: (name: string) => attributes.add(name),
      toggleAttribute: (name: string, value: boolean) =>
        value ? attributes.add(name) : attributes.delete(name),
    },
    getAnimations: () => [],
  };
  runInNewContext(widgetActivityScript, {
    window,
    document,
    parent: owner,
    Date: { now: () => now },
  });
  const visible = (value: boolean, source = owner) =>
    message({
      source,
      data: { type: "impo:widget-visibility", visible: value },
    });
  const advance = (elapsed: number) => {
    const end = now + elapsed;
    for (let guard = 0; guard < 100; guard++) {
      const entry = [...native].sort((a, b) => a[1].at - b[1].at)[0];
      if (!entry || entry[1].at > end) {
        now = end;
        return;
      }
      const [id, task] = entry;
      native.delete(id);
      now = task.at;
      task.callback(now);
    }
    assert.fail("unexpected timer burst");
  };
  let ticks = 0,
    once = 0,
    frames = 0;
  const interval = window.setInterval(() => {
    ticks++;
  }, 100);
  window.setTimeout(() => {
    once++;
  }, 50);
  window.requestAnimationFrame(() => {
    frames++;
  });
  assert.equal(native.size, 0, "new hidden widgets start paused");
  visible(true, { postMessage() {} });
  assert.equal(native.size, 0, "foreign frame cannot resume this widget");
  visible(true);
  assert.equal(native.size, 3);
  advance(40);
  assert.equal(frames, 1);
  visible(false);
  assert.equal(native.size, 0);
  assert.ok(attributes.has("data-impo-paused"));
  advance(5_000);
  assert.equal(ticks, 0);
  assert.equal(once, 0);
  visible(true);
  assert.ok(!attributes.has("data-impo-paused"));
  advance(10);
  assert.equal(once, 1);
  assert.equal(ticks, 0);
  advance(50);
  assert.equal(ticks, 1, "resumes the remaining delay without catch-up burst");
  visible(false);
  window.clearInterval(interval);
  const removed = window.setTimeout(
    () => assert.fail("cancelled hidden timer fired"),
    20,
  );
  window.clearTimeout(removed);
  visible(true);
  advance(1_000);
  assert.equal(ticks, 1);
  assert.equal(native.size, 0);
});

test("Android and Web inject equivalent scoped widget lifecycle scripts", () => {
  const android = readFileSync(
    new URL(
      "../../android/app/src/main/java/ai/impo/ui/GeneratedWidgetActivity.kt",
      import.meta.url,
    ),
    "utf8",
  );
  assert.equal(
    android.match(/val script = """([\s\S]*?)"""/)?.[1],
    widgetActivityScript,
  );
  assert.equal(
    android.match(/val relay = """([\s\S]*?)"""/)?.[1],
    widgetActivityRelay,
  );
  assert.ok(android.includes(widgetPausedStyle));
});

test("trusted widget relay forwards only parent visibility and initializes a late inner frame", () => {
  const received: unknown[] = [];
  const frame = { postMessage: (value: unknown) => received.push(value) },
    parent = {};
  let message!: (event: { source: object; data: object }) => void;
  const window = {
    addEventListener: (_type: string, listener: typeof message) => {
      message = listener;
    },
  };
  runInNewContext(widgetActivityRelay, {
    window,
    parent,
    document: { querySelector: () => ({ contentWindow: frame }) },
  });
  message({
    source: {},
    data: { type: "impo:widget-visibility", visible: true },
  });
  assert.equal(received.length, 0);
  message({ source: frame, data: { type: "impo:widget-ready" } });
  assert.equal(
    JSON.stringify(received.pop()),
    JSON.stringify({ type: "impo:widget-visibility", visible: false }),
  );
  message({
    source: parent,
    data: { type: "impo:widget-visibility", visible: true },
  });
  message({ source: frame, data: { type: "impo:widget-ready" } });
  assert.ok(
    received.every(
      (value) =>
        JSON.stringify(value) ===
        JSON.stringify({ type: "impo:widget-visibility", visible: true }),
    ),
  );
});
