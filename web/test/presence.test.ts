import test from "node:test";
import assert from "node:assert/strict";
import {
  LatestSender,
  PRESENCE_IDLE_MS,
  PresenceTracker,
  REPORT_ATTEMPTS,
  REPORT_RETRY_MS,
  ViewingSessions,
  presenceBody,
  samePresence,
  type Presence,
} from "../src/presence-logic.ts";

function world() {
  let now = 0;
  let next = 1;
  const timers = new Map<number, { run: () => void; at: number }>();
  const reports: Presence[] = [];
  const tracker = new PresenceTracker({
    report: (presence) => reports.push(presence),
    now: () => now,
    setTimer: (run, ms) => {
      const id = next++;
      timers.set(id, { run, at: now + ms });
      return id;
    },
    clearTimer: (id) => void timers.delete(id as number),
  });
  const advance = (ms: number) => {
    const end = now + ms;
    for (;;) {
      const due = [...timers.entries()]
        .filter(([, timer]) => timer.at <= end)
        .sort((a, b) => a[1].at - b[1].at)[0];
      if (!due) break;
      timers.delete(due[0]);
      now = due[1].at;
      due[1].run();
    }
    now = end;
  };
  return { tracker, reports, advance, timers };
}
const flush = () => new Promise((resolve) => setImmediate(resolve));

test("active is a visible page with input in the last 60 seconds", () => {
  const { tracker, reports, advance } = world();
  assert.equal(PRESENCE_IDLE_MS, 60_000);
  tracker.start();
  tracker.setVisible(true);
  assert.deepEqual(reports, [{ active: false, viewing: null }]);
  tracker.input();
  advance(59_999);
  tracker.input();
  advance(59_999);
  assert.deepEqual(
    reports.map((presence) => presence.active),
    [false, true],
  );
  advance(1);
  assert.deepEqual(
    reports.map((presence) => presence.active),
    [false, true, false],
  );
  tracker.input();
  assert.deepEqual(
    reports.map((presence) => presence.active),
    [false, true, false, true],
  );
});

test("a hidden page is not active, and showing it again with recent input is", () => {
  const { tracker, reports, advance, timers } = world();
  tracker.start();
  tracker.setVisible(true);
  tracker.input();
  tracker.setVisible(false);
  assert.equal(timers.size, 0);
  advance(10_000);
  tracker.setVisible(true);
  assert.deepEqual(
    reports.map((presence) => presence.active),
    [false, true, false, true],
  );
  advance(49_999);
  assert.equal(reports.length, 4);
  advance(1);
  assert.equal(reports.at(-1)?.active, false);
});

test("only changes are reported, and the session on screen only while active", () => {
  const { tracker, reports } = world();
  tracker.start();
  tracker.setViewing("s1");
  tracker.setVisible(true);
  tracker.input();
  tracker.input();
  tracker.setViewing("s1");
  tracker.setViewing("s2");
  tracker.setViewing(null);
  tracker.setVisible(false);
  assert.deepEqual(reports, [
    { active: false, viewing: null },
    { active: true, viewing: "s1" },
    { active: true, viewing: "s2" },
    { active: true, viewing: null },
    { active: false, viewing: null },
  ]);
  assert.deepEqual(presenceBody({ active: true, viewing: "s1" }), {
    active: true,
    viewing: { sessionId: "s1" },
  });
  assert.deepEqual(presenceBody({ active: false, viewing: null }), {
    active: false,
    viewing: null,
  });
  assert.equal(samePresence(reports[1]!, { active: true, viewing: "s1" }), true);
  assert.equal(samePresence(reports[1]!, reports[2]!), false);
});

test("a new stream connection reports the state again; a forgotten report is sent with the next input", () => {
  const { tracker, reports } = world();
  tracker.start();
  tracker.announce();
  assert.equal(reports.length, 2);
  tracker.forget();
  assert.equal(reports.length, 2);
  tracker.input();
  assert.deepEqual(reports.at(-1), { active: false, viewing: null });
  assert.equal(reports.length, 3);
});

test("on Desktop the system's value decides and no idle timer runs", () => {
  const { tracker, reports, timers } = world();
  tracker.start();
  tracker.setViewing("s1");
  tracker.setSystemActive(true);
  assert.deepEqual(reports.at(-1), { active: true, viewing: "s1" });
  assert.equal(timers.size, 0);
  tracker.setSystemActive(true);
  tracker.setSystemActive(false);
  assert.deepEqual(reports, [
    { active: false, viewing: null },
    { active: true, viewing: "s1" },
    { active: false, viewing: null },
  ]);
});

test("stopping disarms the idle timer and starting arms it again", () => {
  const { tracker, reports, advance, timers } = world();
  tracker.start();
  tracker.setVisible(true);
  tracker.input();
  tracker.stop();
  assert.equal(timers.size, 0);
  tracker.start();
  assert.equal(timers.size, 1);
  advance(PRESENCE_IDLE_MS);
  assert.equal(reports.at(-1)?.active, false);
});

test("one report is sent at a time, then the latest state", async () => {
  const sent: number[] = [];
  const answers: Array<() => void> = [];
  const sender = new LatestSender<number>((value) => {
    sent.push(value);
    return new Promise<void>((resolve) => answers.push(resolve));
  });
  sender.push(1);
  sender.push(2);
  sender.push(3);
  assert.deepEqual(sent, [1]);
  answers[0]!();
  await flush();
  assert.deepEqual(sent, [1, 3]);
  answers[1]!();
  await flush();
  sender.push(4);
  assert.deepEqual(sent, [1, 3, 4]);
});

function failing(failures: number) {
  const sent: number[] = [];
  const waits: Array<{ ms: number; done: () => void }> = [];
  let left = failures;
  const sender = new LatestSender<number>(
    async (value) => {
      sent.push(value);
      if (left-- > 0) throw new Error("offline");
    },
    {
      wait: (ms) =>
        new Promise<void>((done) => {
          waits.push({ ms, done });
        }),
    },
  );
  return { sender, sent, waits };
}

test("a failed report is sent again after 1 and 2 seconds, then given up", async () => {
  assert.equal(REPORT_ATTEMPTS, 3);
  assert.equal(REPORT_RETRY_MS, 1000);
  const { sender, sent, waits } = failing(Infinity);
  sender.push(1);
  await flush();
  assert.deepEqual(sent, [1]);
  assert.deepEqual(
    waits.map((wait) => wait.ms),
    [1000],
  );
  waits[0]!.done();
  await flush();
  assert.deepEqual(sent, [1, 1]);
  assert.deepEqual(
    waits.map((wait) => wait.ms),
    [1000, 2000],
  );
  waits[1]!.done();
  await flush();
  assert.deepEqual(sent, [1, 1, 1]);
  assert.equal(waits.length, 2);
  sender.push(2);
  await flush();
  assert.deepEqual(sent, [1, 1, 1, 2]);
  assert.equal(waits.at(-1)?.ms, 1000);
});

test("a report that lands on the second attempt is not sent again", async () => {
  const { sender, sent, waits } = failing(1);
  sender.push(1);
  await flush();
  waits[0]!.done();
  await flush();
  assert.deepEqual(sent, [1, 1]);
  assert.equal(waits.length, 1);
  sender.push(2);
  await flush();
  assert.deepEqual(sent, [1, 1, 2]);
});

test("a newer state replaces the failed report during the wait", async () => {
  const { sender, sent, waits } = failing(1);
  sender.push(1);
  await flush();
  sender.push(2);
  await flush();
  assert.deepEqual(sent, [1]);
  waits[0]!.done();
  await flush();
  assert.deepEqual(sent, [1, 2]);
  assert.equal(waits.length, 1);
});

test("a failed report with a newer state waiting is skipped at once", async () => {
  const sent: number[] = [];
  const answers: Array<(error?: Error) => void> = [];
  const waits: number[] = [];
  const sender = new LatestSender<number>(
    (value) => {
      sent.push(value);
      return new Promise<void>((resolve, reject) =>
        answers.push((error) => (error ? reject(error) : resolve())),
      );
    },
    {
      wait: async (ms) => {
        waits.push(ms);
      },
    },
  );
  sender.push(1);
  sender.push(2);
  answers[0]!(new Error("offline"));
  await flush();
  assert.deepEqual(sent, [1, 2]);
  assert.deepEqual(waits, []);
  answers[1]!();
  await flush();
  assert.deepEqual(sent, [1, 2]);
});

test("moving from one session to another is one change of the session on screen", () => {
  const runs: Array<() => void> = [];
  const seen: Array<string | null | undefined> = [];
  const viewing = new ViewingSessions((run) => runs.push(run));
  viewing.attach({ setViewing: (sessionId) => seen.push(sessionId) });
  const leaveFirst = viewing.show("a");
  leaveFirst();
  const leaveSecond = viewing.show("b");
  assert.equal(runs.length, 1);
  runs.shift()!();
  assert.deepEqual(seen, [null, "b"]);
  assert.equal(viewing.current(), "b");
  leaveSecond();
  leaveSecond();
  runs.shift()!();
  assert.deepEqual(seen, [null, "b", null]);
  assert.equal(runs.length, 0);
});

test("opening another space reports its chat once when the conversation ID resolves", () => {
  const { tracker, reports } = world();
  const runs: Array<() => void> = [];
  const viewing = new ViewingSessions((run) => runs.push(run));
  viewing.attach(tracker);
  tracker.setVisible(true);
  tracker.input();
  const leavePersonal = viewing.show("personal");
  runs.shift()!();
  reports.length = 0;

  leavePersonal();
  const finishOpening = viewing.show(undefined);
  runs.shift()!();
  tracker.announce();
  tracker.input();
  assert.deepEqual(reports, []);
  assert.equal(viewing.current(), null);

  finishOpening();
  const leaveGroup = viewing.show("group");
  runs.shift()!();
  tracker.input();
  assert.deepEqual(reports, [{ active: true, viewing: "group" }]);

  leaveGroup();
  runs.shift()!();
  assert.deepEqual(reports, [
    { active: true, viewing: "group" },
    { active: true, viewing: null },
  ]);
});
