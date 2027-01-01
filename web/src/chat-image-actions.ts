import { t } from "./i18n/runtime";
import type { ImpoClient } from "./api/client";
import { sentFile } from "./sent-files";
import type { DesktopChatImages } from "./desktop-chat-images";
import { SharedWork } from "./shared-work";
import { downloadRevision, keptDownload, outgoingUpload, rememberDownload } from "./api/download-cache";

type FileReference = { fileId: string; sizeBytes?: number };
const desktopImages = () => window.impoDesktop as (Partial<DesktopChatImages> | undefined);
const desktopImageBytes = 100 * 1024 * 1024;

const loads = new WeakMap<ImpoClient, SharedWork<Blob>>();

function sharedLoads(api: ImpoClient) {
  const known = loads.get(api);
  if (known) return known;
  const made = new SharedWork<Blob>();
  loads.set(api, made);
  return made;
}

export async function keptDeliveredFile(api: ImpoClient, file: FileReference): Promise<Blob | undefined> {
  const local = sentFile(api.account, file.fileId);
  if (local && (file.sizeBytes === undefined || local.size === file.sizeBytes)) return local;
  return await keptDownload(api.scope, file.fileId, file.sizeBytes) ?? (file.fileId.startsWith("upload_")
    ? await outgoingUpload(api.scope, file.fileId.slice("upload_".length), file.sizeBytes) : undefined);
}

export async function loadDeliveredFile(
  api: ImpoClient, file: FileReference, signal?: AbortSignal, access?: () => Promise<boolean>,
): Promise<Blob> {
  api.controller.signal.throwIfAborted();
  signal?.throwIfAborted();
  if (access && !await access()) throw new DOMException("File access changed", "AbortError");
  const local = sentFile(api.account, file.fileId);
  if (local && (file.sizeBytes === undefined || local.size === file.sizeBytes)) return local;
  const started = downloadRevision();
  const kept = await keptDownload(api.scope, file.fileId, file.sizeBytes) ?? (file.fileId.startsWith("upload_")
    ? await outgoingUpload(api.scope, file.fileId.slice("upload_".length), file.sizeBytes) : undefined);
  signal?.throwIfAborted();
  api.controller.signal.throwIfAborted();
  if (kept) {
    if (access && !await access()) throw new DOMException("File access changed", "AbortError");
    signal?.throwIfAborted();
    api.controller.signal.throwIfAborted();
    return kept;
  }
  const blob = await sharedLoads(api).run(`${file.fileId}\n${file.sizeBytes ?? ""}`, signal, async (shared) =>
    (await api.response(`/files/${encodeURIComponent(file.fileId)}`, { signal: shared, cache: "no-store" })).blob());
  signal?.throwIfAborted();
  api.controller.signal.throwIfAborted();
  if (access && !await access()) throw new DOMException("File access changed", "AbortError");
  signal?.throwIfAborted();
  api.controller.signal.throwIfAborted();
  if (file.sizeBytes !== undefined && blob.size !== file.sizeBytes)
    throw new Error(t("deliveredImageGallery.imageDownloadWasIncompleteTry"));
  void rememberDownload(api.scope, file.fileId, blob, started, access);
  return blob;
}

export function saveDeliveredFile(blob: Blob, name: string) {
  const url = URL.createObjectURL(blob);
  const link = document.createElement("a");
  link.href = url;
  link.download = name;
  link.click();
  window.setTimeout(() => URL.revokeObjectURL(url), 60_000);
}

export async function copyDeliveredImage(original: Promise<Blob>) {
  const desktop = desktopImages();
  const png = original.then(async (blob) => {
    if (blob.type === "image/png") return blob;
    const image = await createImageBitmap(blob);
    try {
      const canvas = document.createElement("canvas");
      canvas.width = image.width;
      canvas.height = image.height;
      canvas.getContext("2d")?.drawImage(image, 0, 0);
      return await new Promise<Blob>((resolve, reject) => canvas.toBlob((value) =>
        value ? resolve(value) : reject(new Error(t("deliveredImageGallery.thisImageFormatCannotBe"))), "image/png"));
    } finally {
      image.close();
    }
  });
  if (desktop?.copyChatImage) {
    const image = await png;
    if (image.size <= desktopImageBytes) return desktop.copyChatImage(await image.arrayBuffer());
  }
  try {
    await navigator.clipboard.write([new ClipboardItem({ "image/png": png })]);
  } catch (error) {
    void png.catch(() => {});
    throw error;
  }
}

export async function shareDeliveredImage(blob: Blob, name: string, mediaType = blob.type) {
  const desktop = desktopImages();
  const type = blob.type.startsWith("image/") ? blob.type : mediaType;
  if (desktop?.shareChatImage && type.startsWith("image/") && blob.size <= desktopImageBytes)
    return desktop.shareChatImage({ bytes: await blob.arrayBuffer(), name, mediaType: type });
  const file = new File([blob], name, { type });
  if (navigator.share && navigator.canShare?.({ files: [file] })) {
    try {
      await navigator.share({ files: [file] });
      return;
    } catch (error) {
      if (error instanceof DOMException && error.name === "AbortError") return;
      if (!(error instanceof DOMException) || error.name !== "NotAllowedError") throw error;
    }
  }
  saveDeliveredFile(blob, name);
}

export function canShareDeliveredImage(blob: Blob, name: string, mediaType = blob.type) {
  const type = blob.type.startsWith("image/") ? blob.type : mediaType;
  return !!(desktopImages()?.shareChatImage && type.startsWith("image/") && blob.size <= desktopImageBytes) ||
    (typeof navigator.share === "function" && !!navigator.canShare?.({ files: [new File([blob], name, { type })] }));
}
