import test from "node:test";
import assert from "node:assert/strict";
import { ImpoClient } from "../src/api/client.ts";
import { reportBody, reportNote, reportNoteLimit, reportReasonLabel, reportReasons, reportableMessage, sendReport } from "../src/content-report.ts";

const id = "6f9619ff-8b86-4d01-b42d-00cf4fc964ff";

test("a report sends a reason, a trimmed note when there is one, and the message for a message report", () => {
  assert.deepEqual(reportReasons, ["harassment", "illegal", "spam", "other"]);
  assert.deepEqual(reportReasons.map(reportReasonLabel), ["Harassment", "Illegal content", "Spam", "Other"]);
  assert.deepEqual(reportBody("spam", "  ", undefined), { reason: "spam" });
  assert.deepEqual(reportBody("other", "  rude \0 ", id), { reason: "other", note: "rude", messageId: id });
  assert.equal(reportNote("a".repeat(1200)).length, reportNoteLimit);
  assert.equal(reportNote("a".repeat(999) + "😀").length, 999);
});

test("only another member's message or a finished Impo reply with its server row can be reported", () => {
  const base = { id, sequence: 4, status: "completed" };
  assert.equal(reportableMessage({ ...base, role: "assistant" }, false), true);
  assert.equal(reportableMessage({ ...base, role: "assistant", status: "streaming" }, false), false);
  assert.equal(reportableMessage({ ...base, role: "assistant", replyOpen: true }, false), false);
  assert.equal(reportableMessage({ ...base, role: "user" }, true), true);
  assert.equal(reportableMessage({ ...base, role: "user" }, false), false);
  assert.equal(reportableMessage({ ...base, role: "system" }, true), false);
  assert.equal(reportableMessage({ ...base, role: "user", unplaced: true }, true), false);
  assert.equal(reportableMessage({ ...base, role: "user", id: "client-1" }, true), false);
  assert.equal(reportableMessage({ ...base, role: "user", sequence: 0 }, true), false);
});

test("the report goes to POST /reports in the space it belongs to", async () => {
  const requests: { path: string; method: string; owner: string | null; body: unknown }[] = [];
  const api = new ImpoClient("alice", async () => "test", async (path, init) => {
    requests.push({ path: String(path), method: init?.method ?? "GET", owner: new Headers(init?.headers).get("Impo-Owner"),
      body: JSON.parse(String(init?.body)) });
    return Response.json({ report: { id: "r1", createdAt: "2026-12-12T10:00:00.000Z" } }, { status: 201 });
  });
  try {
    assert.deepEqual(await sendReport(api, "group-1", "harassment", "", id), { id: "r1", createdAt: "2026-12-12T10:00:00.000Z" });
    await sendReport(api, undefined, "spam", "x");
    assert.deepEqual(requests.map(({ path, method, owner, body }) => [path.endsWith("/reports"), method, owner, body]), [
      [true, "POST", "group-1", { reason: "harassment", messageId: id }],
      [true, "POST", null, { reason: "spam", note: "x" }],
    ]);
  } finally {
    api.close();
  }
});
