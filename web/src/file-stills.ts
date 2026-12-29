import type { ImpoClient } from "./api/client";
import { downloadRevision, keptDownload, rememberDownload, stillDownloadId } from "./api/download-cache";
import type { DeliveredFile } from "./api/types";
import { keptDeliveredFile, loadDeliveredFile } from "./chat-image-actions";
import { isDeliveredVideo } from "./delivered-images";
import { fileExtension, fileMediaType, fileType } from "./file-types";
import { limiter } from "./shared-work";
import { isVideoType } from "./video-rules";

type StillFile = Pick<DeliveredFile, "fileId" | "name" | "mediaType" | "sizeBytes" | "video">;
export type FileStill = { image: Blob } | { video: Blob };

const documentBytes = 32 * 1024 * 1024;
const wholeVideoBytes = 100 * 1024 * 1024;
const undecodable = new Set(["avi", "wmv", "flv", "mpeg", "mpg"]);
const limited = limiter(2);

export const streamsVideo = (file: { fileId: string; mediaType?: string }) => file.fileId.startsWith("upload_") && isVideoType(file.mediaType);

export function hasPage(file: Pick<StillFile, "name" | "mediaType">) {
  const type = fileMediaType(file.mediaType);
  return type === "application/pdf" || ((!type || type === "application/octet-stream") && fileType(file.name).id === "pdf");
}

export function loadsWholeStill(file: StillFile) {
  if (!Number.isSafeInteger(file.sizeBytes) || file.sizeBytes < 1) return false;
  if (isDeliveredVideo(file)) return file.sizeBytes <= wholeVideoBytes && !undecodable.has(fileExtension(file.name));
  return hasPage(file) && file.sizeBytes <= documentBytes;
}

const browserVideoType: Readonly<Record<string, string>> = {
  mp4: "video/mp4", m4v: "video/mp4", mov: "video/quicktime", qt: "video/quicktime", webm: "video/webm",
  mkv: "video/x-matroska", "3gp": "video/3gpp", "3g2": "video/3gpp2", ogv: "video/ogg",
};

export function playableBlob(blob: Blob, file: { name: string }) {
  const type = browserVideoType[fileExtension(file.name)];
  return type && !isVideoType(blob.type) ? blob.slice(0, blob.size, type) : blob;
}

export async function loadFileStill(api: ImpoClient, file: StillFile, signal: AbortSignal, access?: () => Promise<boolean>): Promise<FileStill> {
  const check = async () => {
    signal.throwIfAborted();
    api.controller.signal.throwIfAborted();
    if (access && !await access()) throw new DOMException("File access changed", "AbortError");
    signal.throwIfAborted();
    api.controller.signal.throwIfAborted();
  };
  await check();
  const started = downloadRevision();
  const id = stillDownloadId(file.fileId);
  const known = await keptDownload(api.scope, id);
  await check();
  if (known) return { image: known };
  return limited(signal, async () => {
    await check();
    const kept = await keptDeliveredFile(api, file);
    if (!kept && (streamsVideo(file) || !loadsWholeStill(file))) throw new Error("No still for this file");
    const blob = kept ?? await loadDeliveredFile(api, file, signal, access);
    await check();
    const video = isDeliveredVideo(file);
    const image = video
      ? await import("./video-send").then(({ videoStill }) => videoStill(blob)).catch(() => undefined)
      : await import("./pdf-page").then(({ pdfStill }) => pdfStill(blob));
    await check();
    if (image) {
      void rememberDownload(api.scope, id, image, started, access);
      return { image };
    }
    if (video) return { video: playableBlob(blob, file) };
    throw new Error("No still for this file");
  });
}
