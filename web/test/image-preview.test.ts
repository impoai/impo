import test from "node:test";
import assert from "node:assert/strict";
import { firstFitting, parsePreview, previewMaxBytes, previewQualities, previewSize, thumbnailSource } from "../src/image-preview";
import { deliveredImages } from "../src/delivered-images";
import { attachmentPart, type Attachment } from "../src/attachments";
import { forgetSentFiles, keepSentFile, sentFile, sentFilesLimitBytes } from "../src/sent-files";
import type { Message } from "../src/api/types";

test("a preview fits 640 px on its longer side, keeps the aspect ratio and is never enlarged", () => {
  assert.deepEqual(previewSize(5712, 4284), { width: 640, height: 480 });
  assert.deepEqual(previewSize(4284, 5712), { width: 480, height: 640 });
  assert.deepEqual(previewSize(640, 640), { width: 640, height: 640 });
  assert.deepEqual(previewSize(300, 200), { width: 300, height: 200 });
  assert.deepEqual(previewSize(1, 10_000), { width: 1, height: 640 });
  assert.deepEqual(previewSize(0, 0), { width: 1, height: 1 });
});

test("the preview quality starts at 0.8 and steps down by 0.15 until the JPEG fits 1 MiB", async () => {
  assert.deepEqual([...previewQualities], [0.8, 0.65, 0.5, 0.35]);
  const tried: number[] = [];
  const fitting = await firstFitting(async (quality) => {
    tried.push(quality);
    return new Blob([new Uint8Array(quality > 0.6 ? previewMaxBytes + 1 : 1_000)]);
  });
  assert.deepEqual(tried, [0.8, 0.65, 0.5]);
  assert.equal(fitting?.size, 1_000);
  const none: number[] = [];
  assert.equal(await firstFitting(async (quality) => { none.push(quality); return new Blob([new Uint8Array(previewMaxBytes + 1)]); }), undefined);
  assert.deepEqual(none, [0.8, 0.65, 0.5, 0.35]);
  assert.equal((await firstFitting(async () => new Blob([new Uint8Array(previewMaxBytes)])))?.size, previewMaxBytes);
});

test("a preview is read only when its file ID and both sides are valid", () => {
  assert.deepEqual(parsePreview({ fileId: "upload_abc-1", width: 640, height: 480 }), { fileId: "upload_abc-1", width: 640, height: 480 });
  for (const value of [
    undefined, null, "upload_abc", [], {},
    { fileId: "upload_abc", width: 640 },
    { fileId: "upload_abc", width: 0, height: 480 },
    { fileId: "upload_abc", width: 641, height: 480 },
    { fileId: "upload_abc", width: 320.5, height: 480 },
    { fileId: "upload_abc", width: "640", height: 480 },
    { fileId: "upload/../x", width: 640, height: 480 },
    { fileId: "", width: 640, height: 480 },
    { fileId: 7, width: 640, height: 480 },
  ]) assert.equal(parsePreview(value), undefined, JSON.stringify(value));
});

test("a thumbnail loads the preview when there is one, else the original with its size", () => {
  assert.deepEqual(thumbnailSource({ fileId: "upload_a", sizeBytes: 900_000, preview: { fileId: "upload_p", width: 640, height: 480 } }), { fileId: "upload_p" });
  assert.deepEqual(thumbnailSource({ fileId: "upload_a", sizeBytes: 900_000 }), { fileId: "upload_a", sizeBytes: 900_000 });
});

test("a gallery keeps a valid preview and drops a malformed one without dropping the image", () => {
  const image = (fileId: string, preview?: unknown) => ({
    type: "data-instant-file",
    data: { schemaVersion: 1, fileId, name: `${fileId}.jpg`, mediaType: "image/jpeg", sizeBytes: 200, ...(preview === undefined ? {} : { preview }) },
  });
  const files = deliveredImages({ parts: [
    image("with", { fileId: "upload_p", width: 480, height: 640, extra: true }),
    image("malformed", { fileId: "upload_q", width: 900, height: 640 }),
    image("without"),
  ] } as Message);
  assert.deepEqual(files.map((file) => [file.fileId, file.preview]), [
    ["with", { fileId: "upload_p", width: 480, height: 640 }],
    ["malformed", undefined],
    ["without", undefined],
  ]);
  assert.equal("preview" in files[1], false);
});

test("a sent image's part names its preview once the preview is uploaded", () => {
  const file = new File([new Uint8Array(12)], "photo.jpg", { type: "image/jpeg" });
  const attachment: Attachment = { id: "a1", previewId: "p1", file, status: "ready" };
  assert.deepEqual(attachmentPart(attachment).data, { schemaVersion: 1, fileId: "upload_a1", name: "photo.jpg", mediaType: "image/jpeg", sizeBytes: 12 });
  assert.deepEqual(attachmentPart({ ...attachment, preview: { width: 640, height: 480 } }).data, {
    schemaVersion: 1, fileId: "upload_a1", name: "photo.jpg", mediaType: "image/jpeg", sizeBytes: 12,
    preview: { fileId: "upload_p1", width: 640, height: 480 },
  });
});

test("sent files stay per account, the oldest leave first beyond the byte limit, and a session end forgets them", () => {
  forgetSentFiles();
  const small = new Blob([new Uint8Array(10)]);
  keepSentFile("alice", "upload_a", small);
  assert.equal(sentFile("alice", "upload_a"), small);
  assert.equal(sentFile("bob", "upload_a"), undefined);
  keepSentFile("alice", "upload_empty", new Blob([]));
  assert.equal(sentFile("alice", "upload_empty"), undefined);
  keepSentFile("alice", "upload_huge", new Blob([new Uint8Array(sentFilesLimitBytes + 1)]));
  assert.equal(sentFile("alice", "upload_huge"), undefined);
  const half = () => new Blob([new Uint8Array(sentFilesLimitBytes / 2)]);
  keepSentFile("alice", "upload_b", half());
  sentFile("alice", "upload_a");
  keepSentFile("alice", "upload_c", half());
  assert.equal(sentFile("alice", "upload_b"), undefined);
  assert.equal(sentFile("alice", "upload_a"), small);
  assert.ok(sentFile("alice", "upload_c"));
  forgetSentFiles();
  assert.equal(sentFile("alice", "upload_a"), undefined);
});
