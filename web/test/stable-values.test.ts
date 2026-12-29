import assert from "node:assert/strict";
import { test } from "node:test";

const { sameValue } = await import("../src/stable-values.ts");
const { estimatedMessageHeight } = await import("../src/message-height.ts");

test("values with equal content are the same; any difference is not", () => {
  const row = () => ({ owner: "a", people: [{ name: "A" }], message: { text: "hi", date: new Date(5) }, draft: undefined });
  assert.ok(sameValue(row(), row()));
  assert.ok(sameValue({ a: 1 }, { a: 1, b: undefined }));
  assert.ok(!sameValue(row(), { ...row(), draft: "x" }));
  assert.ok(!sameValue(row(), { ...row(), message: { text: "hi", date: new Date(6) } }));
  assert.ok(!sameValue([1, 2], [1]));
  assert.ok(sameValue(new Map([["a", "x"]]), new Map([["a", "x"]])));
  assert.ok(!sameValue(new Map([["a", "x"]]), new Map([["a", "y"]])));
  assert.ok(!sameValue(() => 1, () => 1));
  assert.ok(!sameValue(null, {}));
});

test("a longer message and a message with a file have a larger estimated height", () => {
  const message = (text: string, more = {}) => ({ id: "m", rowKey: "m", role: "user", sequence: 1, status: "completed", createdAt: "", text, ...more });
  const short = estimatedMessageHeight(message("hi"));
  assert.ok(short > 0);
  assert.ok(estimatedMessageHeight(message("long ".repeat(200))) > short * 2);
  assert.ok(estimatedMessageHeight(message("中".repeat(200))) > estimatedMessageHeight(message("a".repeat(200))));
  assert.ok(estimatedMessageHeight(message("hi", { parts: [{ type: "file" }] })) > short);
  assert.ok(Number.isFinite(estimatedMessageHeight(message(""))));
});
