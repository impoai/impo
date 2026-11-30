import test from "node:test";
import assert from "node:assert/strict";
import {
  CURSOR_REPORT_DELAY_MS,
  CursorReporter,
  type CursorWrite,
} from "../src/read-cursor.ts";

function clock() {
  let next = 1;
  const timers = new Map<number, { run: () => void; ms: number }>();
  return {
    setTimer: (run: () => void, ms: number) => {
      const id = next++;
      timers.set(id, { run, ms });
      return id;
    },
    clearTimer: (id: unknown) => void timers.delete(id as number),
    pending: () => [...timers.values()].map((timer) => timer.ms),
    fire: () => {
      const due = [...timers.values()];
      timers.clear();
      for (const timer of due) timer.run();
    },
  };
}
const flush = () => new Promise((resolve) => setImmediate(resolve));

function reporterWith(
  send: (write: CursorWrite) => Promise<number>,
  visible: () => boolean = () => true,
) {
  const time = clock();
  const sent: CursorWrite[] = [];
  const reporter = new CursorReporter({
    send: (write) => {
      sent.push(write);
      return send(write);
    },
    visible,
    setTimer: time.setTimer,
    clearTimer: time.clearTimer,
  });
  return { reporter, sent, time };
}

test("a report waits about one second and sends the highest sequence once", async () => {
  const { reporter, sent, time } = reporterWith(async (write) => write.seq);
  reporter.learn("s", 5);
  reporter.report("s", 7, false);
  reporter.report("S", 9, true);
  reporter.report("s", 8, false);
  assert.equal(CURSOR_REPORT_DELAY_MS, 1000);
  assert.deepEqual(time.pending(), [CURSOR_REPORT_DELAY_MS]);
  assert.deepEqual(sent, []);
  time.fire();
  await flush();
  assert.deepEqual(sent, [{ sessionId: "S", seq: 9, coversNewest: true }]);
  assert.equal(reporter.cursor("s"), 9);
  assert.deepEqual(time.pending(), []);
});

test("the cursor only moves forward: a sequence at or below the known one is never sent", async () => {
  const { reporter, sent, time } = reporterWith(async (write) => write.seq);
  reporter.learn("s", 9);
  reporter.report("s", 9, true);
  reporter.report("s", 4, true);
  reporter.report("s", -1, true);
  reporter.report("s", 1.5, true);
  assert.deepEqual(time.pending(), []);
  reporter.learn("s", 3);
  assert.equal(reporter.cursor("s"), 9);
  reporter.report("s", 10, true);
  time.fire();
  await flush();
  assert.deepEqual(
    sent.map((write) => write.seq),
    [10],
  );
});

test("a hidden page sends nothing, and the position waits until the page is shown", async () => {
  let visible = false;
  const { reporter, sent, time } = reporterWith(
    async (write) => write.seq,
    () => visible,
  );
  reporter.report("s", 3, true);
  assert.deepEqual(time.pending(), []);
  visible = true;
  reporter.report("s", 3, true);
  visible = false;
  time.fire();
  await flush();
  assert.deepEqual(sent, []);
  visible = true;
  reporter.report("s", 3, true);
  time.fire();
  await flush();
  assert.deepEqual(sent, [{ sessionId: "s", seq: 3, coversNewest: true }]);
});

test("a session without a known cursor sends once, 0 for an empty session", async () => {
  const { reporter, sent, time } = reporterWith(async (write) => write.seq);
  assert.equal(reporter.cursor("empty"), undefined);
  reporter.report("empty", 0, true);
  time.fire();
  await flush();
  assert.deepEqual(sent, [{ sessionId: "empty", seq: 0, coversNewest: true }]);
  assert.equal(reporter.cursor("empty"), 0);
  reporter.report("empty", 0, true);
  assert.deepEqual(time.pending(), []);
});

test("leaving within the delay still sends what was on screen", async () => {
  let visible = true;
  const { reporter, sent, time } = reporterWith(
    async (write) => write.seq,
    () => visible,
  );
  reporter.report("s", 6, true);
  visible = false;
  reporter.leave("s");
  await flush();
  assert.deepEqual(sent, [{ sessionId: "s", seq: 6, coversNewest: true }]);
  assert.deepEqual(time.pending(), []);
  reporter.leave("s");
  await flush();
  assert.equal(sent.length, 1);
});

test("one session writes one at a time, and the newer position follows the answer", async () => {
  const answers: Array<(seq: number) => void> = [];
  const { reporter, sent, time } = reporterWith(
    () => new Promise<number>((resolve) => answers.push(resolve)),
  );
  reporter.report("s", 5, false);
  time.fire();
  reporter.report("s", 8, true);
  time.fire();
  assert.deepEqual(
    sent.map((write) => write.seq),
    [5],
  );
  answers[0]!(5);
  await flush();
  assert.deepEqual(
    sent.map((write) => write.seq),
    [5, 8],
  );
  answers[1]!(8);
  await flush();
  assert.equal(reporter.cursor("s"), 8);
});

test("the answer is the stored cursor: lower for the cap, higher from another device", async () => {
  const { reporter, time } = reporterWith(async (write) =>
    write.seq === 6 ? 4 : 20,
  );
  reporter.report("s", 6, true);
  time.fire();
  await flush();
  assert.equal(reporter.cursor("s"), 4);
  reporter.report("s", 7, true);
  time.fire();
  await flush();
  assert.equal(reporter.cursor("s"), 20);
  reporter.report("s", 15, true);
  assert.deepEqual(time.pending(), []);
});

test("a failed write restores the known cursor, so the next report tries again", async () => {
  let fail = true;
  const { reporter, sent, time } = reporterWith(async (write) => {
    if (fail) throw new Error("offline");
    return write.seq;
  });
  reporter.learn("s", 2);
  reporter.report("s", 5, true);
  reporter.report("new", 1, true);
  time.fire();
  await flush();
  assert.equal(reporter.cursor("s"), 2);
  assert.equal(reporter.cursor("new"), undefined);
  fail = false;
  reporter.report("s", 5, true);
  time.fire();
  await flush();
  assert.equal(reporter.cursor("s"), 5);
  assert.equal(sent.length, 3);
});

test("closing drops what waits", async () => {
  const { reporter, sent, time } = reporterWith(async (write) => write.seq);
  reporter.report("s", 5, true);
  reporter.close();
  assert.deepEqual(time.pending(), []);
  time.fire();
  await flush();
  assert.deepEqual(sent, []);
});
