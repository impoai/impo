import { t } from "./i18n/runtime";
import { ApiError } from "./api/client";
import type { Outbox, PendingCommand } from "./api/outbox";
import { toBase64 } from "./base64";
import { voiceMessagePath, voicePart } from "./voice-message";
import { voiceMediaType } from "./voice-encode";
import { voiceRecordings } from "./voice-recordings";
import { driveFileIds, driveFilePart, type DriveFileReference } from "./drive-chat";
import { attachmentPart, type Attachment } from "./attachments";
import type { ChatDraft } from "./chat-draft";

export interface PressedFiles {
  files: readonly Attachment[];
  file?: DriveFileReference;
}

export function pressedFilesLeft(pressed: PressedFiles, waiting: readonly Attachment[], draft: ChatDraft): PressedFiles {
  const ids = new Set(waiting.map(({ id }) => id));
  return {
    files: pressed.files.filter(({ id }) => ids.has(id)),
    file: pressed.file && draft.file === pressed.file ? pressed.file : undefined,
  };
}

export function draftWithoutFile(draft: ChatDraft, sent: DriveFileReference | undefined): ChatDraft {
  if (!sent || draft.file !== sent) return draft;
  const { file: _file, fileAsk: _ask, ...kept } = draft;
  return kept;
}

export function voiceCommand({ clip, durationMs, text, files, file, createdAt, awaitingAuthorization }: {
  clip: { id: string; size: number };
  durationMs: number;
  text?: string;
  files: readonly Attachment[];
  file?: DriveFileReference;
  createdAt: string;
  awaitingAuthorization?: boolean;
}): PendingCommand {
  return {
    path: voiceMessagePath,
    body: {
      clientMessageId: crypto.randomUUID(),
      keepAudio: true,
      durationMs,
      mimeType: voiceMediaType,
      ...(text ? { text } : {}),
      ...(files.length ? { attachmentIds: files.map(({ id }) => id) } : {}),
      ...(file ? { driveFile: driveFileIds(file) } : {}),
    },
    createdAt,
    parts: [
      voicePart({ fileId: `upload_${clip.id}`, durationMs, mediaType: voiceMediaType, sizeBytes: clip.size }),
      ...files.map(attachmentPart),
      ...(file ? [driveFilePart(file)] : []),
    ],
    voice: { id: clip.id },
    preserveComposer: true,
    ...(awaitingAuthorization ? { awaitingAuthorization: true } : {}),
  };
}

export async function commandBody({ outbox }: { outbox: Outbox }, command: PendingCommand, signal: AbortSignal): Promise<Record<string, unknown>> {
  if (!command.voice) return command.body;
  const clip = await voiceRecordings.clip(outbox.account, command.voice.id,
    { outboxKey: outbox.key, clientId: String(command.body.clientMessageId), signal });
  if (!clip) throw new ApiError(t("outgoingMessages.fileNoLongerOnDevice"), 422, "local_upload_missing", false);
  return { ...command.body, audio: toBase64(await clip.arrayBuffer()) };
}
