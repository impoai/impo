import { sha256 } from "@noble/hashes/sha2.js";
import { debugFetch } from "./network-debug";
import { t } from "./i18n/runtime";
import { ApiError, type ImpoClient } from "./api/client";
import type { PendingUpload } from "./api/outbox";
import type { Part } from "./api/types";
import { isComposerImage, makePreview, makeSendCopy, needsSendCopy, type PreparedPreview } from "./composer-thumbnails";
import { videoRules, type AttachmentVideo } from "./video-rules";
import { videoPoster } from "./video-send";
import { keepSentFile } from "./sent-files";
import { downloadRevision, outgoingUpload, rememberDownload } from "./api/download-cache";
export interface Attachment {
  id: string;
  file: File;
  previewId: string;
  preview?: AttachmentPreview;
  status: "preparing" | "uploading" | "ready" | "failed";
  error?: string;
  refused?: boolean;
  progress?: number;
  video?: AttachmentVideo;
  poster?: PreparedPreview;
  copied?: { mediaType: string; sizeBytes: number };
}
export interface AttachmentPreview {
  width: number;
  height: number;
}
// Any file type (contracts/attachments.md); the browser's type when it has a usable one.
const mediaType = (file: File) =>
  /^[\w!#$&^.+-]+\/[\w!#$&^.+-]+$/.test(file.type) ? file.type : "application/octet-stream";

const sizeLimit = (video: AttachmentVideo | undefined) => video ? videoRules.maxVideoBytes : videoRules.maxOtherBytes;

export function pendingUpload({ id, file, previewId, video }: Attachment): PendingUpload {
  if (!file.size || file.size > sizeLimit(video)) throw new Error(t("attachments.eachFileMustBeBetween"));
  return { id, previewId, name: file.name, mediaType: mediaType(file), size: file.size, ...(video ? { video } : {}) };
}

export async function prepareComposerImage(attachment: Attachment): Promise<Attachment> {
  const file = needsSendCopy(attachment.file) ? await makeSendCopy(attachment.file).catch(() => undefined) : undefined;
  if (!file || file.size > videoRules.maxOtherBytes) throw new Error(t("attachments.eachFileMustBeBetween"));
  return { id: attachment.id, previewId: attachment.previewId, file, status: "uploading" };
}

type ChatFlight = { controller: AbortController; ready: Promise<AttachmentPreview | undefined> };
const chatFlights = new WeakMap<ImpoClient, Map<string, ChatFlight>>();

export function uploadChatAttachment(api: ImpoClient, attachment: Attachment) {
  let flights = chatFlights.get(api);
  if (!flights) { flights = new Map(); chatFlights.set(api, flights); }
  const existing = flights.get(attachment.id);
  if (existing) return existing.ready;
  const controller = new AbortController();
  const stop = () => controller.abort();
  if (api.controller.signal.aborted) stop();
  else api.controller.signal.addEventListener("abort", stop, { once: true });
  const ready = uploadAttachment(api, attachment, api.account, undefined, controller.signal).finally(() => {
    api.controller.signal.removeEventListener("abort", stop);
    if (flights.get(attachment.id)?.controller === controller) flights.delete(attachment.id);
  });
  flights.set(attachment.id, { controller, ready });
  return ready;
}

export function cancelChatUpload(api: ImpoClient, id: string) {
  const flights = chatFlights.get(api);
  const flight = flights?.get(id);
  if (!flight) return;
  flights?.delete(id);
  flight.controller.abort();
}

export async function uploadSavedChatFiles(api: ImpoClient, uploads: readonly PendingUpload[]) {
  for (const upload of uploads) {
    const active = chatFlights.get(api)?.get(upload.id);
    if (active) {
      await active.ready;
      continue;
    }
    const source = await outgoingUpload(api.scope, upload.id, upload.size);
    api.controller.signal.throwIfAborted();
    if (!source) throw new ApiError(t("outgoingMessages.fileNoLongerOnDevice"), 422, "local_upload_missing", false);
    const file = new File([source], upload.name, { type: upload.mediaType });
    await uploadChatAttachment(api, {
      id: upload.id, previewId: upload.previewId, file, status: "uploading", ...(upload.video ? { video: upload.video } : {}),
    });
  }
}
export function attachmentPart({ id, file, previewId, preview, video, copied }: Attachment): Part {
  return {
    type: "data-instant-file",
    data: {
      schemaVersion: 1, fileId: `upload_${id}`, name: file.name, mediaType: copied?.mediaType ?? mediaType(file), sizeBytes: copied?.sizeBytes ?? file.size,
      ...(preview ? { preview: { fileId: `upload_${previewId}`, width: preview.width, height: preview.height } } : {}),
      ...(video ? { video } : {}),
    },
  };
}
export async function uploadAttachment(
  api: ImpoClient,
  attachment: Attachment,
  account: string,
  purpose?: "drive",
  signal = api.controller.signal,
): Promise<AttachmentPreview | undefined> {
  const { file, id, previewId, video } = attachment;
  const storageRevision = downloadRevision();
  if (!file.size || file.size > sizeLimit(video))
    throw new Error(t("attachments.eachFileMustBeBetween"));
  const preview = video ? attachment.poster ?? await videoPoster(file).catch(() => undefined)
    : isComposerImage(file) ? await makePreview(file) : undefined;
  if (preview)
    await uploadFile(api, { id: previewId, name: "preview.jpg", mediaType: "image/jpeg", bytes: await preview.blob.arrayBuffer(), purpose: "preview", signal });
  await uploadFile(api, {
    id, name: file.name, mediaType: mediaType(file), bytes: video ? file : await file.arrayBuffer(), purpose, signal,
    complete: {
      ...(preview ? { preview: { id: previewId, width: preview.width, height: preview.height } } : {}),
      ...(video ? { video } : {}),
    },
    ...(video ? { maxBytes: videoRules.maxVideoBytes } : {}),
  });
  api.controller.signal.throwIfAborted();
  keepSentFile(account, `upload_${id}`, file);
  void rememberDownload(api.scope, `upload_${id}`, file, storageRevision);
  if (!preview) return undefined;
  keepSentFile(account, `upload_${previewId}`, preview.blob);
  void rememberDownload(api.scope, `upload_${previewId}`, preview.blob, storageRevision);
  return { width: preview.width, height: preview.height };
}
async function fileDigest(bytes: ArrayBuffer | Blob, signal: AbortSignal) {
  let digest: Uint8Array;
  if (bytes instanceof Blob) {
    const hash = sha256.create();
    const reader = bytes.stream().getReader();
    try {
      for (let chunk = await reader.read(); !chunk.done; chunk = await reader.read()) {
        signal.throwIfAborted();
        hash.update(chunk.value);
      }
    } finally {
      void reader.cancel().catch(() => undefined);
    }
    digest = hash.digest();
  } else digest = new Uint8Array(await crypto.subtle.digest("SHA-256", bytes));
  return [...digest].map((x) => x.toString(16).padStart(2, "0")).join("");
}
/**
 * Prepares, uploads and completes one file. `purpose: "familyPhoto"` stages a photo for a Family album:
 * nobody sees it until an album publishes it (contracts/attachments.md).
 */
export async function uploadFile(
  api: ImpoClient,
  upload: {
    id: string; name: string; mediaType: string; bytes: ArrayBuffer | Blob; purpose?: "familyPhoto" | "preview" | "drive"; complete?: object;
    maxBytes?: number; signal?: AbortSignal;
  },
) {
  const { id, name, bytes } = upload;
  const sizeBytes = bytes instanceof Blob ? bytes.size : bytes.byteLength;
  if (!sizeBytes || sizeBytes > (upload.maxBytes ?? videoRules.maxOtherBytes))
    throw new Error(t("attachments.eachFileMustBeBetween"));
  const signal = upload.signal ?? api.controller.signal;
  const digest = await fileDigest(bytes, signal);
  signal.throwIfAborted();
  const ticket = await api.mutate<{
    status: string;
    url?: string;
    headers?: Record<string, string>;
  }>(`/attachments/prepare`, {
    id,
    name,
    mediaType: upload.mediaType,
    sizeBytes,
    sha256: digest,
    ...(upload.purpose ? { purpose: upload.purpose } : {}),
  });
  signal.throwIfAborted();
  if (ticket.status === "upload") {
    if (!ticket.url) throw new Error(t("attachments.uploadUrlMissing"));
    const url = new URL(ticket.url);
    const local =
      import.meta.env.DEV && ["127.0.0.1", "localhost"].includes(url.hostname);
    if (
      !local &&
      (url.protocol !== "https:" ||
        !(url.hostname.endsWith(".amazonaws.com") || /^[a-f\d]{32}\.r2\.cloudflarestorage\.com$/.test(url.hostname)) ||
        url.username ||
        url.password)
    )
      throw new Error(t("attachments.uploadUrlInvalid"));
    const headers = new Headers(ticket.headers);
    for (const name of headers.keys())
      if (["authorization", "cookie", "host"].includes(name.toLowerCase()))
        throw new Error(t("attachments.invalidUploadHeaders"));
    if (headers.has("Content-Length") && headers.get("Content-Length") !== String(sizeBytes))
      throw new Error(t("attachments.invalidUploadHeaders"));
    headers.delete("Content-Length");
    const response = await debugFetch(url, {
      method: "PUT",
      body: bytes,
      headers,
      credentials: "omit",
      redirect: "error",
      signal,
    }, fetch, "/attachments/{id}/upload");
    if (!response.ok) throw new Error(t("attachments.uploadFailedRetryThisFile"));
  } else if (ticket.status !== "uploaded" && ticket.status !== "ready") {
    throw new Error(t("attachments.uploadUrlMissing"));
  }
  signal.throwIfAborted();
  if (ticket.status !== "ready")
    await api.mutate(`/attachments/${id}/complete`, upload.complete ?? {});
}
