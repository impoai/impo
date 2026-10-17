import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import {
  localCalendarRevision,
  messageDate,
  messageDay,
  messageDaySeparator,
  nextLocalMidnight,
} from "../src/message-time.ts";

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

const golden = JSON.parse(
  readFileSync(
    new URL(
      "../../contracts/fixtures/chat-day-separators.json",
      import.meta.url,
    ),
    "utf8",
  ),
);
for (const scenario of golden.scenarios) {
  test(`shared contract: ${scenario.name}`, () => {
    const previous = process.env.TZ;
    process.env.TZ = scenario.timeZone;
    try {
      const before = JSON.stringify(scenario.messages);
      const headers = scenario.messages.flatMap(
        (message: { id: string; createdAt: string | null }, index: number) => {
          const header = messageDaySeparator(
            scenario.messages,
            index,
            new Date(scenario.now),
          );
          return header ? [{ beforeMessageId: message.id, ...header }] : [];
        },
      );
      assert.deepEqual(headers, scenario.headers);
      assert.equal(JSON.stringify(scenario.messages), before);
    } finally {
      if (previous === undefined) delete process.env.TZ;
      else process.env.TZ = previous;
    }
  });
}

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
    const revision = localCalendarRevision(now);
    assert.equal(
      localCalendarRevision(new Date("2026-10-17T02:00:00Z")),
      revision,
    );
    assert.notEqual(
      localCalendarRevision(new Date("2026-10-17T07:00:00Z")),
      revision,
    );
    process.env.TZ = "Asia/Tokyo";
    assert.notEqual(localCalendarRevision(now), revision);
    assert.equal(messageDay("2026-10-17T00:00:00Z", now)?.key, "2026-10-17");
  } finally {
    if (previous === undefined) delete process.env.TZ;
    else process.env.TZ = previous;
  }
});
