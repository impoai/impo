export const previewSide = 640;
export const previewMaxBytes = 1024 * 1024;
export const previewQualities = [0.8, 0.65, 0.5, 0.35] as const;

export interface FilePreview {
  fileId: string;
  width: number;
  height: number;
}

export function previewSize(width: number, height: number) {
  const w = Math.max(1, Math.round(width || 1));
  const h = Math.max(1, Math.round(height || 1));
  const factor = Math.min(1, previewSide / Math.max(w, h));
  const side = (value: number) => Math.min(previewSide, Math.max(1, Math.round(value * factor)));
  return { width: side(w), height: side(h) };
}

export async function firstFitting(encode: (quality: number) => Promise<Blob>): Promise<Blob | undefined> {
  for (const quality of previewQualities) {
    const blob = await encode(quality);
    if (blob.size > 0 && blob.size <= previewMaxBytes) return blob;
  }
  return undefined;
}

const fileIdPattern = /^[A-Za-z0-9_-]{1,256}$/;
const previewDimension = (value: unknown): value is number =>
  typeof value === "number" && Number.isInteger(value) && value >= 1 && value <= previewSide;

export function parsePreview(value: unknown): FilePreview | undefined {
  if (value === null || typeof value !== "object" || Array.isArray(value)) return undefined;
  const { fileId, width, height } = value as Record<string, unknown>;
  if (typeof fileId !== "string" || !fileIdPattern.test(fileId) || !previewDimension(width) || !previewDimension(height)) return undefined;
  return { fileId, width, height };
}

export function thumbnailSource(file: { fileId: string; sizeBytes?: number; preview?: FilePreview }): { fileId: string; sizeBytes?: number } {
  return file.preview ? { fileId: file.preview.fileId } : { fileId: file.fileId, sizeBytes: file.sizeBytes };
}
