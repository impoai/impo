import { record, type DeliveredFile, type Message } from "./api/types";
import { parsePreview } from "./image-preview";

export function isDeliveredImage(file: Pick<DeliveredFile, "mediaType" | "name">): boolean {
  const type = file.mediaType.split(";")[0].trim().toLowerCase();
  if (type.startsWith("image/")) return true;
  return (!type || type === "application/octet-stream") &&
    /\.(jpe?g|png|gif|webp|heic|heif|avif|bmp|tiff?|svg)$/i.test(file.name);
}

/** Keep immutable image IDs in message order, including input attachments. */
export function deliveredImages(message: Pick<Message, "parts">): DeliveredFile[] {
  const seen = new Set<string>();
  return (message.parts ?? []).flatMap((part) => {
    const data = record(part.data);
    if (part.type !== "data-instant-file" || data?.schemaVersion !== 1 ||
        typeof data.fileId !== "string" || typeof data.name !== "string" ||
        typeof data.mediaType !== "string" || typeof data.sizeBytes !== "number" ||
        !Number.isSafeInteger(data.sizeBytes) || data.sizeBytes < 0 ||
        data.sizeBytes > 104_857_600 || seen.has(data.fileId)) return [];
    const preview = parsePreview(data.preview);
    const file: DeliveredFile = {
      schemaVersion: 1, fileId: data.fileId, name: data.name, mediaType: data.mediaType, sizeBytes: data.sizeBytes,
      ...(preview ? { preview } : {}),
    };
    if (!isDeliveredImage(file)) return [];
    seen.add(file.fileId);
    return [file];
  });
}
