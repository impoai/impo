import type { ImpoClient } from "./api/client";
import type { Part } from "./api/types";
import { isComposerImage, makePreview } from "./composer-thumbnails";
import { keepSentFile } from "./sent-files";
export interface Attachment {
  id: string;
  file: File;
  previewId: string;
  preview?: AttachmentPreview;
  status: "uploading" | "ready" | "failed";
  error?: string;
}
export interface AttachmentPreview {
  width: number;
  height: number;
}
// Any file type (contracts/attachments.md); the browser's type when it has a usable one.
const mediaType = (file: File) =>
  /^[\w!#$&^.+-]+\/[\w!#$&^.+-]+$/.test(file.type) ? file.type : "application/octet-stream";
export function attachmentPart({ id, file, previewId, preview }: Attachment): Part {
  return {
    type: "data-instant-file",
    data: {
      schemaVersion: 1, fileId: `upload_${id}`, name: file.name, mediaType: mediaType(file), sizeBytes: file.size,
      ...(preview ? { preview: { fileId: `upload_${previewId}`, width: preview.width, height: preview.height } } : {}),
    },
  };
}
export async function uploadAttachment(
  api: ImpoClient,
  attachment: Attachment,
  account: string,
): Promise<AttachmentPreview | undefined> {
  const { file, id, previewId } = attachment;
  if (!file.size || file.size > 10 * 1024 * 1024)
    throw new Error("Each file must be between 1 byte and 10 MB.");
  const preview = isComposerImage(file) ? await makePreview(file) : undefined;
  if (preview)
    await uploadFile(api, { id: previewId, name: "preview.jpg", mediaType: "image/jpeg", bytes: await preview.blob.arrayBuffer(), purpose: "preview" });
  await uploadFile(api, {
    id, name: file.name, mediaType: mediaType(file), bytes: await file.arrayBuffer(),
    complete: preview ? { preview: { id: previewId, width: preview.width, height: preview.height } } : {},
  });
  keepSentFile(account, `upload_${id}`, file);
  if (!preview) return undefined;
  keepSentFile(account, `upload_${previewId}`, preview.blob);
  return { width: preview.width, height: preview.height };
}
/**
 * Prepares, uploads and completes one file. `purpose: "familyPhoto"` stages a photo for a Family album:
 * nobody sees it until an album publishes it (contracts/attachments.md).
 */
export async function uploadFile(
  api: ImpoClient,
  upload: { id: string; name: string; mediaType: string; bytes: ArrayBuffer; purpose?: "familyPhoto" | "preview"; complete?: object },
) {
  const { id, name, bytes } = upload;
  if (!bytes.byteLength || bytes.byteLength > 10 * 1024 * 1024)
    throw new Error("Each file must be between 1 byte and 10 MB.");
  const digest = await crypto.subtle.digest("SHA-256", bytes);
  const sha256 = [...new Uint8Array(digest)]
    .map((x) => x.toString(16).padStart(2, "0"))
    .join("");
  const ticket = await api.mutate<{
    status: string;
    url?: string;
    headers?: Record<string, string>;
  }>(`/attachments/prepare`, {
    id,
    name,
    mediaType: upload.mediaType,
    sizeBytes: bytes.byteLength,
    sha256,
    ...(upload.purpose ? { purpose: upload.purpose } : {}),
  });
  if (ticket.status === "upload") {
    if (!ticket.url) throw new Error("Upload URL is missing.");
    const url = new URL(ticket.url);
    const local =
      import.meta.env.DEV && ["127.0.0.1", "localhost"].includes(url.hostname);
    if (
      !local &&
      (url.protocol !== "https:" ||
        !url.hostname.endsWith(".amazonaws.com") ||
        url.username ||
        url.password)
    )
      throw new Error("Upload URL is invalid.");
    const headers = new Headers(ticket.headers);
    for (const name of headers.keys())
      if (["authorization", "cookie", "host"].includes(name.toLowerCase()))
        throw new Error("Invalid upload headers.");
    const response = await fetch(url, {
      method: "PUT",
      body: bytes,
      headers,
      credentials: "omit",
      redirect: "error",
      signal: api.controller.signal,
    });
    if (!response.ok) throw new Error("Upload failed. Retry this file.");
  }
  if (ticket.status !== "ready")
    await api.mutate(`/attachments/${id}/complete`, upload.complete ?? {});
}
