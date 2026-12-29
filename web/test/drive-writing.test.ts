import assert from "node:assert/strict";
import test from "node:test";
import type { DriveVersion } from "../src/api/drive";
import {
  acceptDriveSave, discardDriveDraft, driveDraftDue, driveTextHash, finishDriveDraft, keepDriveDraft,
  readDriveText, recreateDriveSave, refuseDriveSave, validDriveText, type DriveWriting,
} from "../src/drive-writing";

const seed: DriveWriting = { account: "alice", owner: "group", itemId: "item", id: "item", parentId: "folder", name: "Story.md" };

function version(id: string, sha256: string): DriveVersion {
  return {
    id, sha256, fileId: "upload_" + id, number: 2,
    name: "Story.md", sizeBytes: 7, mediaType: "text/markdown", baseVersionId: "other",
    author: null, impo: false, requestedBy: null, createdAt: "2026-12-09T00:00:00Z",
    merged: { fromVersionId: "initial", keptBoth: 1 },
  };
}

test("keep the first draft immediately and preserve exact Markdown through the next save", async () => {
  assert.equal(driveDraftDue(-Infinity, 0), true);
  assert.equal(driveDraftDue(0, 299), false);
  assert.equal(driveDraftDue(0, 300), true);
  const text = "---\ndescription: \"Quoted\"\n---\n";
  const hash = await driveTextHash(text);
  const drafted = keepDriveDraft(undefined, { entry: seed, text: "" }, text);
  assert.equal(JSON.parse(JSON.stringify(drafted)).draft, text);
  const first = finishDriveDraft(drafted, { id: "first", text }, hash);
  assert.deepEqual(first.pending, { id: "first", text });
  assert.equal(first.draft, undefined);

  const nextText = text + "Next paragraph.";
  const waiting = finishDriveDraft(first, { id: "second", text: nextText }, await driveTextHash(nextText));
  assert.equal(waiting.pending?.id, "first");
  assert.equal(waiting.waiting?.id, "second");
  const combined = "Earlier save\n" + text;
  const answer = version("answered", await driveTextHash(combined));
  const accepted = acceptDriveSave(waiting, answer, hash, combined);
  assert.equal(accepted.pending?.text, nextText);
  assert.deepEqual(accepted.base, { versionId: "answered", sha256: hash });
  assert.equal(accepted.saved?.text, combined);
  assert.notEqual(accepted.base?.sha256, accepted.saved?.version.sha256);
  assert.equal(validDriveText("\0"), false);
  assert.equal(validDriveText("\ud800"), false);
});

test("an edit started before a combined receipt keeps its original base and survives refusal or hide", () => {
  const sending = { ...seed, base: { versionId: "initial", sha256: "base" }, pending: { id: "first", text: "Mine" } };
  const accepted = acceptDriveSave(sending, version("answered", "combined"), "mine", "Theirs\nMine");
  const editing = keepDriveDraft(accepted, { entry: sending, after: "first", text: "Mine" }, "Mine again");
  assert.deepEqual(editing.base, { versionId: "answered", sha256: "mine" });
  const saving = finishDriveDraft(editing, { id: "second", text: "Mine again" }, "second-hash");
  assert.equal(discardDriveDraft(saving, true).pending?.id, "second");
  assert.equal(discardDriveDraft(refuseDriveSave(saving, { kind: "conflict" }), true).pending, undefined);
  const replaced = recreateDriveSave(saving, "replacement");
  assert.equal(replaced.itemId, "replacement");
  assert.equal(replaced.parentId, "folder");
  assert.equal(replaced.base, undefined);
  assert.equal(replaced.pending?.text, "Mine again");
  assert.equal(recreateDriveSave(replaced, "root-replacement").parentId, null);
});

test("editing requires a whole UTF-8 file with a matching version hash", async () => {
  const encoder = new TextEncoder();
  const text = "---\nLiteral \"quotes\"\n---\n";
  const hash = await driveTextHash(text);
  assert.deepEqual(await readDriveText(encoder.encode(text).buffer, hash), { text, hash });
  assert.deepEqual(await readDriveText(encoder.encode(text).buffer, "wrong-hash"), { text });
  assert.equal((await readDriveText(new Uint8Array([0xff]).buffer, await driveTextHash("\ufffd"))).hash, undefined);
  const long = "a".repeat(200_001);
  assert.equal((await readDriveText(encoder.encode(long).buffer, await driveTextHash(long))).hash, undefined);
});
