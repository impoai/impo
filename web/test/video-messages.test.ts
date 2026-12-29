import test from "node:test";
import assert from "node:assert/strict";
import { attachmentPart, pendingUpload, type Attachment } from "../src/attachments";
import { isComposerVideo, needsVideoPreparation } from "../src/composer-video";
import { chatAttachmentPart, chatFileCardPart, deliveredImages, deliveredMedia, hasVideoFile, isDeliveredVideo } from "../src/delivered-images";
import { loadsWholeStill, streamsVideo } from "../src/file-stills";
import { SharedWork } from "../src/shared-work";
import { isVideoFile } from "../src/video-rules";
import { isPendingCommand, type PendingCommand } from "../src/api/outbox";
import { decodeLastMessage, projectSyncedMessage, spaceMessagePreview, withOwnSpaceMessages, type LastMessage } from "../src/space-last-message";
import { newDelivery } from "../src/api/outgoing-delivery";
import type { SyncMessage } from "../src/api/message-sync-types";
import type { Message, Part } from "../src/api/types";

const description = { durationMs: 12_000, width: 1280, height: 720 };
const filePart = (fileId: string, data: Record<string, unknown> = {}): Part => ({
  type: "data-instant-file",
  data: { schemaVersion: 1, fileId, name: `${fileId}.mp4`, mediaType: "video/mp4", sizeBytes: 2_000_000, video: description, ...data },
});

test("every video joins the media grid in order, with or without a valid description", () => {
  const parts = [
    filePart("photo", { name: "photo.jpg", mediaType: "image/jpeg", video: undefined }),
    filePart("clip", { preview: { fileId: "upload_poster", width: 640, height: 360 } }),
    filePart("broken", { video: { durationMs: "12000", width: 1280, height: 720 } }),
    filePart("plain", { video: undefined }),
    filePart("labelled", { mediaType: "application/pdf" }),
  ];
  const media = deliveredMedia({ parts } as Message);
  assert.deepEqual(media.map((file) => file.fileId), ["photo", "clip", "broken", "plain"]);
  assert.equal(media[2].video, undefined);
  assert.deepEqual(media[1].video, description);
  assert.deepEqual(media[1].preview, { fileId: "upload_poster", width: 640, height: 360 });
  assert.equal(isDeliveredVideo(media[1]), true);
  assert.equal(isDeliveredVideo(media[0]), false);
  assert.deepEqual(deliveredImages({ parts } as Message).map((file) => file.fileId), ["photo"]);
  assert.deepEqual(parts.map((part) => chatFileCardPart(part)?.fileId), [undefined, undefined, undefined, undefined, "labelled"]);
  assert.deepEqual(parts.map((part) => chatAttachmentPart(part)?.fileId), [undefined, "clip", "broken", "plain", "labelled"]);
});

test("a video is known by its type, or by its name when the type is generic", () => {
  for (const [name, mediaType, expected] of [
    ["clip.mp4", "application/octet-stream", true], ["clip.M4V", "", true], ["clip.webm", "application/octet-stream", true],
    ["clip", "video/mp4", true], ["clip.avi", "video/x-msvideo", true], ["clip.mp4", "application/pdf", false],
    ["clip", "application/octet-stream", false], ["index.ts", "video/mp2t", false], ["notes.txt", "text/plain", false],
  ] as const) assert.equal(isVideoFile({ name, mediaType }), expected, `${name} ${mediaType}`);
});

test("a first frame streams for a video upload and loads a delivery whole up to the product limit", () => {
  const file = (fileId: string, name: string, mediaType: string, sizeBytes: number) => ({ fileId, name, mediaType, sizeBytes });
  assert.equal(streamsVideo(file("upload_a", "clip.mp4", "video/mp4", 1)), true);
  assert.equal(streamsVideo(file("upload_a", "clip.mp4", "application/octet-stream", 1)), false);
  assert.equal(streamsVideo(file("binding_artifact_1", "clip.mp4", "video/mp4", 1)), false);
  assert.equal(loadsWholeStill(file("binding_artifact_1", "clip.mp4", "video/mp4", 104_857_600)), true);
  assert.equal(loadsWholeStill(file("binding_artifact_1", "clip.mp4", "video/mp4", 104_857_601)), false);
  assert.equal(loadsWholeStill(file("binding_artifact_1", "plan", "application/pdf", 1_000)), true);
  assert.equal(loadsWholeStill(file("binding_artifact_1", "report.docx", "application/octet-stream", 1_000)), false);
});

test("two readers share one load, one leaving keeps it, and a failure can be retried", async () => {
  const work = new SharedWork<string>();
  let starts = 0;
  let finish = (_: string) => {};
  const load = () => { starts++; return new Promise<string>((resolve) => { finish = resolve; }); };
  const leaving = new AbortController();
  const thumbnail = work.run("file", leaving.signal, load);
  const viewer = work.run("file", undefined, load);
  leaving.abort();
  await assert.rejects(thumbnail);
  finish("bytes");
  assert.equal(await viewer, "bytes");
  assert.equal(starts, 1);
  await assert.rejects(work.run("failed", undefined, async () => { throw new Error("offline"); }));
  assert.equal(await work.run("failed", undefined, async () => "again"), "again");
});

test("any video/* file makes a message a video message, as the server's LastMessage does", () => {
  assert.equal(hasVideoFile({ parts: [filePart("plain", { video: undefined })] }), true);
  assert.equal(hasVideoFile({ parts: [filePart("photo", { mediaType: "image/png" })] }), false);
  assert.equal(hasVideoFile({ parts: [] }), false);
});

test("the composer prepares a picked video before upload and recognises generic types by extension", () => {
  assert.equal(isComposerVideo({ name: "IMG_0001.MOV", type: "video/quicktime" }), true);
  assert.equal(isComposerVideo({ name: "clip.webm", type: "" }), true);
  assert.equal(isComposerVideo({ name: "clip.mkv", type: "application/octet-stream" }), true);
  assert.equal(isComposerVideo({ name: "clip.mp4", type: "application/pdf" }), false);
  assert.equal(isComposerVideo({ name: "photo.jpg", type: "image/jpeg" }), false);
  const picked: Attachment = { id: "a", previewId: "p", file: new File([new Uint8Array(4)], "IMG_0001.MOV", { type: "video/quicktime" }), status: "preparing" };
  assert.equal(needsVideoPreparation(picked), true);
  assert.equal(needsVideoPreparation({ ...picked, video: description }), false);
});

test("a prepared video sends its description in the part and may be up to 200 MiB; anything else stays at 10 MiB", () => {
  const big = new File([new Uint8Array(20 * 1024 * 1024)], "Video-0f1e2d3c.mp4", { type: "video/mp4" });
  const prepared: Attachment = { id: "a", previewId: "p", file: big, status: "uploading", video: description };
  assert.deepEqual(attachmentPart({ ...prepared, preview: { width: 640, height: 360 } }).data, {
    schemaVersion: 1, fileId: "upload_a", name: "Video-0f1e2d3c.mp4", mediaType: "video/mp4", sizeBytes: big.size,
    preview: { fileId: "upload_p", width: 640, height: 360 }, video: description,
  });
  assert.deepEqual(pendingUpload(prepared), {
    id: "a", previewId: "p", name: "Video-0f1e2d3c.mp4", mediaType: "video/mp4", size: big.size, video: description,
  });
  assert.throws(() => pendingUpload({ ...prepared, video: undefined }));
  const photo = new File([new Uint8Array(3)], "photo.jpg", { type: "image/jpeg" });
  assert.equal("video" in (attachmentPart({ id: "b", previewId: "q", file: photo, status: "ready" }).data as object), false);
});

test("a saved command keeps a prepared video upload up to 200 MiB and drops an undescribed large one", () => {
  const command = (upload: Record<string, unknown>): PendingCommand => ({
    path: "/family/main-chat/messages", createdAt: "2026-12-12T10:00:00Z",
    body: { clientMessageId: "intent", text: "", attachmentIds: ["a"] },
    pendingUploads: [{ id: "a", previewId: "p", name: "Video-0f1e2d3c.mp4", mediaType: "video/mp4", size: 60 * 1024 * 1024, ...upload } as never],
  });
  assert.equal(isPendingCommand(command({ video: description })), true);
  assert.equal(isPendingCommand(command({})), false);
  assert.equal(isPendingCommand(command({ video: { durationMs: 0, width: 1, height: 1 } })), false);
  assert.equal(isPendingCommand(command({ video: description, size: 209_715_200 })), true);
  assert.equal(isPendingCommand(command({ video: description, size: 209_715_201 })), false);
  assert.equal(isPendingCommand(command({ size: 1024 })), true);
});

test("the Group list reads Video for a server preview, a synced message and this device's own send", () => {
  const server: LastMessage = { id: "m", seq: 3, kind: "video", text: "", createdAt: "2026-12-12T10:00:00Z",
    sender: { kind: "person", id: "bob", name: "Bob" } };
  assert.deepEqual(decodeLastMessage(server), server);
  assert.equal(spaceMessagePreview({ lastMessage: server }, true, "alice")?.text, "Bob: [Video]");
  const synced = { id: "m", role: "user", sequence: 3, text: "", status: "completed", createdAt: "2026-12-12T10:00:00Z",
    author: { name: "Bob", userId: "bob", self: false }, parts: [filePart("upload_v")] } as unknown as SyncMessage;
  assert.equal(projectSyncedMessage(synced, "alice", "Impo", "Alice", false)?.kind, "video");
  const command = { path: "/family/main-chat/messages", createdAt: "2026-12-12T10:01:00Z", body: { text: "" }, parts: [filePart("upload_v")] };
  const delivery = newDelivery("alice~cedar:main", "local", "");
  const own = withOwnSpaceMessages({ lastMessage: server }, [{ command, delivery }], []);
  assert.equal(own.pending?.kind, "video");
  assert.equal(spaceMessagePreview(own, true)?.text, "You: [Video]");
});
