import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import test from "node:test";
import { fileType, fileTypes, formatChatFileSize } from "../src/file-types";

const sharedFixtures = JSON.parse(readFileSync(new URL("../../contracts/fixtures/file-types.json", import.meta.url), "utf8")) as {
  cases: { name: string; mediaType: string; type: string }[];
  chatSizeCases: { bytes: number; "en-US": string }[];
};

test("file types match the shared table and resolve every shared fixture", () => {
  const { types, fallback } = JSON.parse(readFileSync(new URL("../../contracts/file-types.json", import.meta.url), "utf8"));
  assert.deepEqual(fileTypes, { types, fallback });

  for (const { name, mediaType, type } of sharedFixtures.cases) {
    assert.equal(fileType(name, mediaType).id, type, `${name} (${mediaType})`);
  }
});

test("file size uses locale units and the shared decimal precision", () => {
  for (const { bytes, "en-US": label } of sharedFixtures.chatSizeCases) {
    assert.equal(formatChatFileSize(bytes, "en-US"), label, `${bytes} bytes`);
  }
  assert.equal(formatChatFileSize(1_540, "en-US"), "1.5 kB");
  assert.equal(formatChatFileSize(10_400, "en-US"), "10 kB");
  assert.match(formatChatFileSize(2_500_000, "fr-FR"), /^2,5\s+Mo$/);
});
