import type { Attachment } from "./attachments";
import { isVideoType } from "./video-rules";
import { prepareVideo, VideoRefusal } from "./video-send";

const videoNames = /\.(mp4|m4v|mov|qt|webm|mkv|avi|3gp|3g2|mpe?g|ogv)$/i;
const flights = new Map<string, { controller: AbortController; ready: Promise<Attachment> }>();

export function isComposerVideo(file: { name: string; type: string }): boolean {
  const type = file.type.split(";")[0].trim().toLowerCase();
  return isVideoType(type) || ((!type || type === "application/octet-stream") && videoNames.test(file.name));
}

export const needsVideoPreparation = (attachment: Attachment) => isComposerVideo(attachment.file) && !attachment.video;

export function prepareComposerVideo(attachment: Attachment, progress: (share: number) => void): Promise<Attachment> {
  const existing = flights.get(attachment.id);
  if (existing) return existing.ready;
  const controller = new AbortController();
  let shown = -1;
  const ready = prepareVideo(attachment.file, (share) => {
    const step = Math.floor(share * 100);
    if (step === shown) return;
    shown = step;
    progress(share);
  }, controller.signal).then(({ file, video, poster }): Attachment => ({
    id: attachment.id, previewId: attachment.previewId, file, video, ...(poster ? { poster } : {}), status: "uploading",
  })).finally(() => {
    if (flights.get(attachment.id)?.controller === controller) flights.delete(attachment.id);
  });
  flights.set(attachment.id, { controller, ready });
  return ready;
}

export function cancelComposerVideo(id: string) {
  const flight = flights.get(id);
  if (!flight) return;
  flights.delete(id);
  flight.controller.abort();
}

export const videoRefusal = (error: unknown) => error instanceof VideoRefusal ? error : undefined;
