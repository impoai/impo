import test, { mock } from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import type { HourCycle } from "../src/message-time.ts";

const language = mock.getter(navigator, "languages", () => ["en-US"]);
const {
  localCalendar,
  messageDate,
  messageDay,
  messageTimeLabels,
  nextLocalMidnight,
} = await import("../src/message-time.ts");
language.mock.restore();

function inZone<T>(timeZone: string, run: () => T) {
  const previous = process.env.TZ;
  process.env.TZ = timeZone;
  try {
    return run();
  } finally {
    if (previous === undefined) delete process.env.TZ;
    else process.env.TZ = previous;
  }
}

const labelsOf = (
  messages: { id: string; createdAt?: string | null }[],
  now: string,
  hourCycle: HourCycle = "h23",
) =>
  messageTimeLabels(messages, new Date(now), hourCycle).flatMap(
    (label, index): [string, string][] => (label ? [[messages[index].id, label]] : []),
  );

test("message dates group by the reader's local calendar, not the UTC day", () => {
  const previous = process.env.TZ;
  process.env.TZ = "America/Los_Angeles";
  try {
    const now = new Date("2026-10-09T01:00:00Z");
    assert.deepEqual(messageDay("2026-10-08T18:00:00Z", now), {
      key: "2026-10-08",
      label: "Today",
    });
    assert.deepEqual(messageDay("2026-10-08T06:00:00Z", now), {
      key: "2026-10-07",
      label: "Yesterday",
    });
    assert.deepEqual(messageDay("2026-09-30T12:00:00Z", now), {
      key: "2026-09-30",
      label: "Sep 30, 2026",
    });
    assert.equal(messageDay("invalid", now), undefined);
  } finally {
    if (previous === undefined) delete process.env.TZ;
    else process.env.TZ = previous;
  }
});

test("yesterday survives a 23-hour day and the year boundary", () => {
  const previous = process.env.TZ;
  process.env.TZ = "America/Los_Angeles";
  try {
    assert.equal(
      messageDay("2026-03-08T08:30:00Z", new Date("2026-03-09T07:30:00Z"))
        ?.label,
      "Yesterday",
    );
    assert.equal(
      messageDay("2025-12-31T20:00:00Z", new Date("2026-01-01T10:00:00Z"))
        ?.label,
      "Yesterday",
    );
  } finally {
    if (previous === undefined) delete process.env.TZ;
    else process.env.TZ = previous;
  }
});

test("an older date label follows a change in the local time zone", () => {
  const message = "2026-10-09T01:00:00Z";
  const now = new Date("2026-10-20T12:00:00Z");
  assert.deepEqual(inZone("America/Los_Angeles", () => messageDay(message, now)), {
    key: "2026-10-08",
    label: "Oct 8, 2026",
  });
  assert.deepEqual(inZone("UTC", () => messageDay(message, now)), {
    key: "2026-10-09",
    label: "Oct 9, 2026",
  });
});

const golden = JSON.parse(
  readFileSync(
    new URL(
      "../../contracts/fixtures/chat-day-separators.json",
      import.meta.url,
    ),
    "utf8",
  ),
);
test("the shared fixture is the schema this suite reads", () => {
  assert.equal(golden.schemaVersion, 2);
  assert.ok(golden.scenarios.length > 0);
});

for (const scenario of golden.scenarios) {
  test(`shared contract: ${scenario.name}`, () =>
    inZone(scenario.timeZone, () => {
      const before = JSON.stringify(scenario.messages);
      assert.deepEqual(
        labelsOf(scenario.messages, scenario.now, scenario.hourCycle).map(
          ([beforeMessageId, label]) => ({ beforeMessageId, label }),
        ),
        scenario.labels,
      );
      assert.equal(JSON.stringify(scenario.messages), before);
    }));
}

test("an older message on the label's day adds no label and keeps the label's instant", () =>
  inZone("UTC", () => {
    assert.deepEqual(
      labelsOf(
        [
          { id: "m1", createdAt: "2026-10-16T10:00:00Z" },
          { id: "m2", createdAt: "2026-10-16T09:00:00Z" },
          { id: "m3", createdAt: "2026-10-16T10:04:59Z" },
          { id: "m4", createdAt: "2026-10-16T10:05:00Z" },
        ],
        "2026-10-16T12:00:00Z",
      ),
      [
        ["m1", "10:00"],
        ["m4", "10:05"],
      ],
    );
  }));

test("twelve-hour labels keep the weekday and date forms", () =>
  inZone("Asia/Shanghai", () => {
    const messages = [
      { id: "m1", createdAt: "2025-10-22T23:10:00Z" },
      { id: "m2", createdAt: "2026-10-22T23:10:00Z" },
      { id: "m3", createdAt: "2026-11-24T01:00:00Z" },
      { id: "m4", createdAt: "2026-11-30T04:00:00Z" },
    ];
    for (const hourCycle of ["h12", "h11"] as const)
      assert.deepEqual(labelsOf(messages, "2026-11-30T12:44:00Z", hourCycle), [
        ["m1", "10/23/2025 7:10 AM"],
        ["m2", "10/23 7:10 AM"],
        ["m3", "Tuesday 9:00 AM"],
        ["m4", "12:00 PM"],
      ]);
    assert.deepEqual(
      labelsOf(
        [{ id: "m1", createdAt: "2026-11-29T16:05:00Z" }],
        "2026-11-30T12:44:00Z",
        "h24",
      ),
      [["m1", "00:05"]],
    );
  }));

test("a later local day reads as a time, like today", () =>
  inZone("UTC", () => {
    assert.deepEqual(
      labelsOf(
        [{ id: "m1", createdAt: "2026-10-18T07:05:00Z" }],
        "2026-10-16T12:00:00Z",
      ),
      [["m1", "07:05"]],
    );
  }));

test("missing timestamps never become the epoch or current day", () => {
  for (const missing of [
    undefined,
    null,
    "",
    "  ",
    "invalid",
    0,
    "0",
    "2026-10-16",
    "2026-02-30T09:00:00Z",
    "2026-02-29T09:00:00Z",
    "2026-10-16T12:30:00",
    "2026-10-16T24:00:00Z",
  ])
    assert.equal(messageDate(missing), undefined);
});

test("calendar refresh follows 23/25-hour midnights and detects zone changes", () => {
  const previous = process.env.TZ;
  process.env.TZ = "America/Los_Angeles";
  try {
    assert.equal(
      nextLocalMidnight(new Date("2026-03-08T08:00:00Z")).toISOString(),
      "2026-03-09T07:00:00.000Z",
    );
    assert.equal(
      nextLocalMidnight(new Date("2026-11-01T07:00:00Z")).toISOString(),
      "2026-11-02T08:00:00.000Z",
    );
    const now = new Date("2026-10-17T01:00:00Z");
    const { revision, hourCycle } = localCalendar(now);
    assert.deepEqual(revision.split(":").slice(-2), [hourCycle, "en-US"]);
    assert.equal(
      localCalendar(new Date("2026-10-17T02:00:00Z")).revision,
      revision,
    );
    assert.notEqual(
      localCalendar(new Date("2026-10-17T07:00:00Z")).revision,
      revision,
    );
    process.env.TZ = "Asia/Tokyo";
    assert.notEqual(localCalendar(now).revision, revision);
    assert.equal(messageDay("2026-10-17T00:00:00Z", now)?.key, "2026-10-17");
  } finally {
    if (previous === undefined) delete process.env.TZ;
    else process.env.TZ = previous;
  }
});
