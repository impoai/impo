import { t } from "./i18n/runtime";
import { isDeliveredImage } from "./delivered-images";
import { firstFitting, previewSize } from "./image-preview";
import { videoRules } from "./video-rules";

export const composerThumbnailSide = 64;

export function isComposerImage(file: { name: string; type: string }): boolean {
  return isDeliveredImage({ name: file.name, mediaType: file.type });
}

export function composerThumbnailSize(width: number, height: number, pixelRatio: number) {
  const target = Math.ceil(composerThumbnailSide * Math.min(Math.max(pixelRatio || 1, 1), 3));
  const shorter = Math.max(1, Math.min(width, height));
  const longer = Math.max(1, width, height);
  const factor = Math.min(shorter > target ? target / shorter : 1, (target * 8) / longer, 1);
  return { width: Math.max(1, Math.round(width * factor)), height: Math.max(1, Math.round(height * factor)) };
}

let queue: Promise<unknown> = Promise.resolve();

function serially<T>(task: () => Promise<T>): Promise<T> {
  const run = queue.then(task);
  queue = run.catch(() => undefined);
  return run;
}

export function composerThumbnail(file: Blob, pixelRatio: number): Promise<Blob> {
  return serially(() => draw(file, pixelRatio));
}

export interface PreparedPreview {
  blob: Blob;
  width: number;
  height: number;
}

export function makePreview(file: Blob): Promise<PreparedPreview | undefined> {
  return serially(() => drawPreview(file)).catch(() => undefined);
}

async function decoded(file: Blob): Promise<{ image: CanvasImageSource; width: number; height: number; close: () => void }> {
  try {
    const bitmap = await createImageBitmap(file, { imageOrientation: "from-image" });
    return { image: bitmap, width: bitmap.width, height: bitmap.height, close: () => bitmap.close() };
  } catch {
    const url = URL.createObjectURL(file);
    try {
      const image = new Image();
      image.src = url;
      await image.decode();
      return { image, width: image.naturalWidth || 300, height: image.naturalHeight || 150, close: () => URL.revokeObjectURL(url) };
    } catch (error) {
      URL.revokeObjectURL(url);
      throw error;
    }
  }
}

const sendCopySide = 2048;
const sendCopyQuality = 0.8;
export const maxImageSourceBytes = 100 * 1024 * 1024;

export function needsSendCopy(file: File): boolean {
  return file.size > videoRules.maxOtherBytes && file.size <= maxImageSourceBytes && isComposerImage(file) &&
    !/^image\/gif/i.test(file.type) && !/\.gif$/i.test(file.name);
}

export function makeSendCopy(file: File): Promise<File> {
  return serially(async () => {
    const source = await decoded(file);
    try {
      const factor = Math.min(1, sendCopySide / Math.max(source.width, source.height, 1));
      const canvas = document.createElement("canvas");
      canvas.width = Math.max(1, Math.round(source.width * factor));
      canvas.height = Math.max(1, Math.round(source.height * factor));
      const context = canvas.getContext("2d");
      if (!context) throw new Error(t("composerThumbnails.thisBrowserCannotDrawPreview"));
      context.fillStyle = "#fff";
      context.fillRect(0, 0, canvas.width, canvas.height);
      context.drawImage(source.image, 0, 0, canvas.width, canvas.height);
      const blob = await new Promise<Blob | null>((resolve) => canvas.toBlob(resolve, "image/jpeg", sendCopyQuality));
      if (blob?.type !== "image/jpeg") throw new Error(t("composerThumbnails.thisBrowserCannotDrawPreview"));
      return new File([blob], `${file.name.replace(/\.[^.]*$/, "") || "image"}.jpg`, { type: "image/jpeg", lastModified: file.lastModified });
    } finally {
      source.close();
    }
  });
}

async function drawPreview(file: Blob): Promise<PreparedPreview | undefined> {
  const source = await decoded(file);
  try {
    const size = previewSize(source.width, source.height);
    const canvas = document.createElement("canvas");
    canvas.width = size.width;
    canvas.height = size.height;
    const context = canvas.getContext("2d");
    if (!context) return undefined;
    context.fillStyle = "#fff";
    context.fillRect(0, 0, size.width, size.height);
    context.drawImage(source.image, 0, 0, size.width, size.height);
    const blob = await firstFitting((quality) =>
      new Promise<Blob>((resolve, reject) =>
        canvas.toBlob((result) => (result && result.type === "image/jpeg" ? resolve(result) : reject(new Error(t("composerThumbnails.thisBrowserCannotDrawPreview")))), "image/jpeg", quality),
      ),
    );
    return blob && { blob, ...size };
  } finally {
    source.close();
  }
}

async function draw(file: Blob, pixelRatio: number): Promise<Blob> {
  const url = URL.createObjectURL(file);
  try {
    const image = new Image();
    image.src = url;
    await image.decode();
    const size = composerThumbnailSize(image.naturalWidth || 300, image.naturalHeight || 150, pixelRatio);
    const canvas = document.createElement("canvas");
    canvas.width = size.width;
    canvas.height = size.height;
    const context = canvas.getContext("2d");
    if (!context) throw new Error(t("composerThumbnails.thisBrowserCannotDrawPreview"));
    context.drawImage(image, 0, 0, size.width, size.height);
    return await new Promise<Blob>((resolve, reject) =>
      canvas.toBlob((blob) => (blob ? resolve(blob) : reject(new Error(t("composerThumbnails.thisBrowserCannotDrawPreview")))), "image/png"),
    );
  } finally {
    URL.revokeObjectURL(url);
  }
}
