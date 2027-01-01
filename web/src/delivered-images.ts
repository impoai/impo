import { record, type DeliveredFile, type Message, type Part } from "./api/types";
import { parsePreview } from "./image-preview";
import { isVideoFile, isVideoType, parseVideo, maxFileBytes } from "./video-rules";
import type { SyncGap } from "./api/message-sync-types";

export function deliveredFileIds(message: Pick<Message, "parts">): string[] {
  return (message.parts ?? []).flatMap((part) => {
    const data = record(part.data);
    if (part.type !== "data-instant-file" || data?.schemaVersion !== 1 || typeof data.fileId !== "string") return [];
    const preview = parsePreview(data.preview);
    return preview ? [data.fileId, preview.fileId] : [data.fileId];
  });
}

export function deliveredFileNames(message: Pick<Message, "parts">): string {
  return (message.parts ?? []).flatMap((part) => {
    const file = record(part.data);
    return part.type === "data-instant-file" && file?.schemaVersion === 1 &&
      typeof file.fileId === "string" && typeof file.name === "string" ? [file.name] : [];
  }).join("\n");
}

export function inChatImageOrder<T extends { sequence: number; unplaced?: true }>(messages: readonly T[]): T[] {
  let latest = 0;
  return messages.map((message) => {
    if (!message.unplaced) latest = Math.max(latest, message.sequence);
    return { message, sequence: message.unplaced ? latest : message.sequence };
  }).sort((a, b) => a.sequence - b.sequence).map(({ message }) => message);
}

export function imageGapBetween(gaps: readonly SyncGap[], from: number | undefined, to: number | undefined) {
  if (from === undefined || to === undefined || from === to) return undefined;
  const low = Math.min(from, to);
  const high = Math.max(from, to);
  const ordered = from < to ? gaps : [...gaps].reverse();
  return ordered.find((gap) => gap.beforeSequence > low && gap.beforeSequence <= high);
}

export function uniqueFileParts(parts: readonly Part[]): Part[] {
  const seen = new Set<string>();
  return parts.filter((part) => {
    const file = record(part.data);
    if (part.type !== "data-instant-file" || file?.schemaVersion !== 1 ||
        typeof file.fileId !== "string" || typeof file.name !== "string") return true;
    if (seen.has(file.fileId)) return false;
    seen.add(file.fileId);
    return true;
  });
}

export function isDeliveredImage(file: Pick<DeliveredFile, "mediaType" | "name">): boolean {
  const type = file.mediaType.split(";")[0].trim().toLowerCase();
  if (type.startsWith("image/")) return true;
  return (!type || type === "application/octet-stream") &&
    /\.(jpe?g|png|gif|webp|heic|heif|avif|bmp|tiff?|svg)$/i.test(file.name);
}

export function chatFileCardPart(part: Part): DeliveredFile | undefined {
  const data = record(part.data);
  if (part.type !== "data-instant-file" || data?.schemaVersion !== 1 ||
      typeof data.fileId !== "string" || typeof data.name !== "string") return;
  if (typeof data.mediaType === "string" && isDeliveredImage({ name: data.name, mediaType: data.mediaType })) return;
  if (typeof data.mediaType === "string" && isDeliveredVideo({ name: data.name, mediaType: data.mediaType, video: parseVideo(data.video) }) &&
      deliveredMedia({ parts: [part] }).length) return;
  return { ...data, mediaType: typeof data.mediaType === "string" ? data.mediaType : "" } as unknown as DeliveredFile;
}

export const isDeliveredVideo = (file: Pick<DeliveredFile, "name" | "mediaType" | "video">) =>
  (!!file.video && isVideoType(file.mediaType)) || isVideoFile(file);

export function chatAttachmentPart(part: Part): DeliveredFile | undefined {
  return chatFileCardPart(part) ?? deliveredMedia({ parts: [part] }).find(isDeliveredVideo);
}

export const hasVideoFile = (message: Pick<Message, "parts">) => (message.parts ?? []).some((part) => {
  const data = record(part.data);
  return part.type === "data-instant-file" && data?.schemaVersion === 1 && typeof data.mediaType === "string" && isVideoType(data.mediaType);
});

/** Keep immutable image IDs in message order, including input attachments. */
export function deliveredImages(message: Pick<Message, "parts">): DeliveredFile[] {
  return deliveredFiles(message);
}

export function deliveredMedia(message: Pick<Message, "parts">): DeliveredFile[] {
  return deliveredFiles(message, true);
}

function deliveredFiles(message: Pick<Message, "parts">, videos = false): DeliveredFile[] {
  const seen = new Set<string>();
  return (message.parts ?? []).flatMap((part) => {
    const data = record(part.data);
    if (part.type !== "data-instant-file" || data?.schemaVersion !== 1 ||
        typeof data.fileId !== "string" || typeof data.name !== "string" ||
        typeof data.mediaType !== "string" || typeof data.sizeBytes !== "number" ||
        !Number.isSafeInteger(data.sizeBytes) || data.sizeBytes < 0 ||
        data.sizeBytes > (data.fileId.startsWith("upload_") || isVideoType(data.mediaType) ? maxFileBytes : 104_857_600) || seen.has(data.fileId)) return [];
    const preview = parsePreview(data.preview);
    const video = videos && isVideoType(data.mediaType) ? parseVideo(data.video) : undefined;
    const file: DeliveredFile = {
      schemaVersion: 1, fileId: data.fileId, name: data.name, mediaType: data.mediaType, sizeBytes: data.sizeBytes,
      ...(preview ? { preview } : {}), ...(video ? { video } : {}),
    };
    if (!(videos && isDeliveredVideo(file)) && !isDeliveredImage(file)) return [];
    seen.add(file.fileId);
    return [file];
  });
}
