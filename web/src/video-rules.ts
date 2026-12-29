export interface AttachmentVideo {
  durationMs: number;
  width: number;
  height: number;
}

export interface VideoStreamLink {
  url: string;
  expiresAt: string;
}

export const videoRules = {
  maxLongSide: 1280,
  maxFrameRate: 30,
  maxVideoBitrate: 2_000_000,
  minimumVideoBitrate: 250_000,
  audioBitrate: 128_000,
  audioChannels: 2,
  audioSampleRate: 44_100,
  mediaType: "video/mp4",
  maxVideoBytes: 200 * 1024 * 1024,
  maxOtherBytes: 10 * 1024 * 1024,
} as const;

const describedDuration = 86_400_000;
const describedPixels = 16_384;
const whole = (value: unknown, low: number, high: number): value is number =>
  typeof value === "number" && Number.isSafeInteger(value) && value >= low && value <= high;

export function isVideoType(mediaType: string | undefined): boolean {
  return (mediaType ?? "").split(";")[0].trim().toLowerCase().startsWith("video/");
}

const videoExtensions = /\.(mp4|m4v|mov|qt|webm|mkv|avi|wmv|flv|3gp|3g2|mpeg|mpg|ogv)$/i;
const sourceExtensions = /\.(ts|tsx|mts|cts)$/i;

export function isVideoFile(file: { name: string; mediaType?: string }): boolean {
  if (isVideoType(file.mediaType)) return !sourceExtensions.test(file.name);
  const type = (file.mediaType ?? "").split(";")[0].trim().toLowerCase();
  return (!type || type === "application/octet-stream") && videoExtensions.test(file.name);
}

export const maxUploadBytes = (mediaType: string) =>
  isVideoType(mediaType) ? videoRules.maxVideoBytes : videoRules.maxOtherBytes;

export const videoMegabytes = (bytes: number) => Math.ceil((Math.max(0, bytes) / 1_048_576) * 10) / 10;

export const expectedVideoBytes = (written: number, share: number) =>
  share > 0 && share < 1 ? Math.max(written, Math.floor(written / share)) : written;

export function attachmentVideo(durationMs: number, width: number, height: number): AttachmentVideo | undefined {
  return whole(durationMs, 1, describedDuration) && whole(width, 1, describedPixels) && whole(height, 1, describedPixels)
    ? { durationMs, width, height } : undefined;
}

export function parseVideo(value: unknown): AttachmentVideo | undefined {
  if (value === null || typeof value !== "object" || Array.isArray(value)) return undefined;
  const { durationMs, width, height } = value as Record<string, unknown>;
  return typeof durationMs === "number" && typeof width === "number" && typeof height === "number"
    ? attachmentVideo(durationMs, width, height) : undefined;
}


export function videoTarget(width: number, height: number) {
  const long = Math.max(1, Math.round(width) || 1, Math.round(height) || 1);
  const side = (value: number) => {
    const exact = Math.max(1, Math.round(value) || 1);
    const scaled = long > videoRules.maxLongSide ? Math.floor((exact * videoRules.maxLongSide) / long) : exact;
    return Math.max(2, scaled - (scaled % 2));
  };
  return { width: side(width), height: side(height) };
}

export function videoBitrate(source: number | undefined) {
  if (!source || !Number.isFinite(source) || source <= 0) return videoRules.maxVideoBitrate;
  return Math.round(Math.min(videoRules.maxVideoBitrate, Math.max(videoRules.minimumVideoBitrate, source)));
}

export function videoFrameRate(source: number | undefined) {
  if (!source || !Number.isFinite(source) || source <= 0) return videoRules.maxFrameRate;
  return Math.min(videoRules.maxFrameRate, Math.max(1, Math.round(source)));
}

export function videoDurationLabel(milliseconds: number) {
  const seconds = !Number.isFinite(milliseconds) || milliseconds <= 0 ? 0 : Math.max(1, Math.floor((milliseconds + 500) / 1000));
  const two = (value: number) => String(value).padStart(2, "0");
  const hours = Math.floor(seconds / 3600);
  const minutes = Math.floor(seconds / 60) % 60;
  return hours > 0 ? `${hours}:${two(minutes)}:${two(seconds % 60)}` : `${Math.floor(seconds / 60)}:${two(seconds % 60)}`;
}

export function videoFileName(random: string = crypto.randomUUID()) {
  return `Video-${random.replace(/-/g, "").slice(0, 8)}.mp4`;
}

export function parseStreamLink(value: unknown): VideoStreamLink | undefined {
  if (value === null || typeof value !== "object" || Array.isArray(value)) return undefined;
  const { url, expiresAt } = value as Record<string, unknown>;
  if (typeof url !== "string" || typeof expiresAt !== "string" || Number.isNaN(Date.parse(expiresAt))) return undefined;
  try {
    const parsed = new URL(url);
    return parsed.protocol === "https:" && !parsed.username && !parsed.password ? { url, expiresAt } : undefined;
  } catch {
    return undefined;
  }
}

export const freshStreamLink = (link: VideoStreamLink, now = Date.now(), marginMs = 60_000) =>
  Date.parse(link.expiresAt) - marginMs > now;
