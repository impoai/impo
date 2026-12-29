import assert from "node:assert/strict";
import test from "node:test";
import { ApiError } from "../src/api/client";
import { Outbox, type PendingCommand, type StorageLike } from "../src/api/outbox";
import { OutgoingCommands, waitsForAuthorization } from "../src/api/outgoing-commands";
import { canRetryDelivery } from "../src/api/outgoing-delivery";
import { driveFileIds, driveFilePart, driveFileUnavailable, messageDriveFile } from "../src/drive-chat";
import { readChatDraft, writeChatDraft } from "../src/chat-draft";

const file = { itemId: "70882b23-d6f4-4dda-a34c-d55b1fb2286d", versionId: "dd69818a-20fc-4a98-a622-57d209e13eed", name: "Story.md" };
const time = "2026-12-09T00:00:00Z";

test("a refused file send can be restored and sent once as a new message without the file", async () => {
  assert.deepEqual(readChatDraft(writeChatDraft({ text: "", file, fileAsk: true })), { text: "", file, fileAsk: true });
  for (const agent of [true, false]) {
    const data = new Map<string, string>();
    const storage: StorageLike = {
      getItem: (key) => data.get(key) ?? null,
      setItem: (key, value) => { data.set(key, value); },
      removeItem: (key) => { data.delete(key); },
    };
    const outbox = new Outbox("alice~group", "main", storage);
    const store = new OutgoingCommands(outbox, "alice~group:main", storage);
    const reference = driveFileIds(file);
    const upload = { id: "upload-1", previewId: "preview-1", name: "notes.txt", mediaType: "text/plain", size: 42 };
    const uploadPart = { type: "data-instant-file", data: {
      schemaVersion: 1, fileId: "upload_" + upload.id, name: upload.name, mediaType: upload.mediaType, sizeBytes: upload.size,
    } };
    const command: PendingCommand = {
      path: agent ? "/family/main-chat/agent" : "/family/main-chat/messages",
      body: {
        clientMessageId: "original", text: "> The story\n\nWhat happens next?", attachmentIds: ["upload-1"],
        ...(agent ? { addressedTo: "agent", clientContext: { language: "en", file: reference } } : { driveFile: reference }),
      },
      parts: [uploadPart, driveFilePart(file)],
      pendingUploads: [upload],
      createdAt: time,
    };
    store.capture(command);
    await assert.rejects(store.dispatch("original", async () => {
      throw new ApiError("File gone", 404, driveFileUnavailable, false);
    }));
    const restored = new OutgoingCommands(outbox, "alice~group:main", storage);
    const [refused] = restored.get();
    assert.equal(refused.delivery.failureCode, driveFileUnavailable);
    assert.equal(canRetryDelivery(refused.delivery), false);
    assert.deepEqual(messageDriveFile(refused.command.parts), file);
    assert.deepEqual(refused.command.pendingUploads, [upload]);
    const replacement = restored.replaceFileRefusal("original", "without-file", time, true);
    assert.equal(restored.get().length, 1);
    assert.equal(outbox.read()?.body.clientMessageId, "without-file");
    assert.equal(replacement?.body.text, command.body.text);
    assert.deepEqual(replacement?.body.attachmentIds, ["upload-1"]);
    assert.equal(replacement?.path, command.path);
    assert.equal(replacement?.body.driveFile, undefined);
    assert.deepEqual(replacement?.body.clientContext, agent ? { language: "en" } : undefined);
    assert.deepEqual(replacement?.parts, [uploadPart]);
    assert.equal(messageDriveFile(replacement?.parts), undefined);
    assert.equal(replacement?.pendingUploads, undefined);
    const reopened = new OutgoingCommands(outbox, "alice~group:main", storage);
    assert.equal(waitsForAuthorization(reopened.get()[0]), true);
    assert.equal(restored.replaceFileRefusal("original", "duplicate", time), undefined);
  }
});
