import test from "node:test";
import assert from "node:assert/strict";
import { briefPublishedAt } from "../src/feed-time.ts";
import { relativeTimeLabel } from "../src/conversation-list.ts";

test("Today card age uses publication and preserves explicit timezone offsets", () => {
  const now = Date.parse("2026-11-06T17:00:00Z");
  const at = briefPublishedAt({
    createdAt: "2026-11-06T10:00:00Z",
    completedAt: "2026-11-06T11:00:00-05:00",
  });
  assert.equal(relativeTimeLabel(at!, now), "1h ago");
  assert.equal(relativeTimeLabel("2026-11-06T16:00:00Z", now), "1h ago");
});

test("older and malformed completion dates fall back to creation without inventing a time", () => {
  const createdAt = "2026-11-06T10:00:00Z";
  assert.equal(briefPublishedAt({ createdAt }), createdAt);
  assert.equal(
    briefPublishedAt({ createdAt, completedAt: "invalid" }),
    createdAt,
  );
  assert.equal(
    briefPublishedAt({ createdAt: "invalid", completedAt: null }),
    undefined,
  );
});

test("relative labels advance from minutes to hours and clamp future clock skew", () => {
  const now = Date.parse("2026-11-06T17:00:00Z");
  assert.equal(
    relativeTimeLabel(new Date(now - 59_000).toISOString(), now),
    "Just now",
  );
  assert.equal(
    relativeTimeLabel(new Date(now - 300_000).toISOString(), now),
    "5m ago",
  );
  assert.equal(
    relativeTimeLabel(new Date(now - 3_600_000).toISOString(), now),
    "1h ago",
  );
  assert.equal(
    relativeTimeLabel(new Date(now + 30_000).toISOString(), now),
    "Just now",
  );
});
