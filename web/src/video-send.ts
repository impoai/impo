import { BlobParts } from "./blob-parts";
import { interfaceNumber, t } from "./i18n/runtime";
import { firstFitting, previewSize } from "./image-preview";
import type { PreparedPreview } from "./composer-thumbnails";
import {
  attachmentVideo, expectedVideoBytes, videoBitrate, videoFileName, videoFrameRate, videoMegabytes, videoRules, videoTarget,
  type AttachmentVideo,
} from "./video-rules";

export interface PreparedVideo {
  file: File;
  video: AttachmentVideo;
  poster?: PreparedPreview;
}

export class VideoRefusal extends Error {}

const tooLarge = (bytes: number, expected: boolean) => {
  const megabytes = interfaceNumber(videoMegabytes(bytes), { maximumFractionDigits: 1 });
  return new VideoRefusal(expected ? t("video.wouldBeTooLarge", { megabytes }) : t("video.tooLarge", { megabytes }));
};

type Engine = typeof import("mediabunny");
let loading: Promise<Engine> | undefined;
const engine = () => {
  loading ??= import("mediabunny").catch((error) => {
    loading = undefined;
    throw error;
  });
  return loading;
};

let queue: Promise<unknown> = Promise.resolve();
function serially<T>(task: () => Promise<T>): Promise<T> {
  const run = queue.then(task);
  queue = run.catch(() => undefined);
  return run;
}

export const canCompressVideo = () => typeof VideoEncoder === "function" && typeof VideoDecoder === "function";

export function prepareVideo(source: Blob, progress: (share: number) => void, signal: AbortSignal): Promise<PreparedVideo> {
  return serially(() => convert(source, progress, signal));
}

async function convert(source: Blob, progress: (share: number) => void, signal: AbortSignal): Promise<PreparedVideo> {
  signal.throwIfAborted();
  if (!canCompressVideo()) throw new VideoRefusal(t("video.browserCannotCompress"));
  const media = await engine();
  signal.throwIfAborted();
  const { ALL_FORMATS, BlobSource, Conversion, Input, Mp4OutputFormat, Output, Quality, StreamTarget, canEncodeAudio, canEncodeVideo } = media;
  const input = new Input({ source: new BlobSource(source), formats: ALL_FORMATS });
  try {
    const track = await input.getPrimaryVideoTrack().catch(() => null);
    if (!track) throw new VideoRefusal(t("video.couldNotUse"));
    const durationMs = Math.round((await input.computeDuration()) * 1000);
    const size = videoTarget(await track.getDisplayWidth(), await track.getDisplayHeight());
    if (!attachmentVideo(durationMs, size.width, size.height)) throw new VideoRefusal(t("video.couldNotUse"));
    const stats = await track.computePacketStats(240).catch(() => undefined);
    const sourceRate = stats?.averagePacketRate;
    const audio = await input.getPrimaryAudioTrack().catch(() => null);
    const videoQuality = new Quality({ bitrate: videoBitrate(stats?.averageBitrate), bitrateMode: "variable" });
    const audioQuality = new Quality({ bitrate: videoRules.audioBitrate });
    const audioShape = { numberOfChannels: videoRules.audioChannels, sampleRate: videoRules.audioSampleRate };
    const [videoReady, audioReady] = await Promise.all([
      canEncodeVideo("avc", { ...size, quality: videoQuality, frameRate: videoFrameRate(sourceRate) }),
      audio ? canEncodeAudio("aac", { ...audioShape, quality: audioQuality }) : Promise.resolve(true),
    ]);
    if (!videoReady || !audioReady) throw new VideoRefusal(t("video.browserCannotCompress"));
    signal.throwIfAborted();
    const frames = (await track.computePacketStats()).packetCount;
    signal.throwIfAborted();
    const written = new BlobParts();
    let share = 0;
    let stopConversion = () => {};
    const output = new Output({
      format: new Mp4OutputFormat({ fastStart: "reserve" }),
      target: new StreamTarget(new WritableStream({
        write(chunk) {
          written.write(chunk.position, chunk.data);
          if (written.size > videoRules.maxVideoBytes) stopConversion();
        },
      }), { chunked: true, chunkSize: 4 * 1024 * 1024 }),
    });
    const conversion = await Conversion.init({
      input, output, tracks: "primary", tags: {}, showWarnings: false,
      video: {
        ...size, fit: "fill", codec: "avc", quality: videoQuality, allowTransformationMetadata: false, forceTranscode: true,
        maximumPacketCount: Math.max(frames, Math.ceil((durationMs / 1000) * videoRules.maxFrameRate)) + 64,
        ...(sourceRate && sourceRate > videoRules.maxFrameRate + 0.5 ? { frameRate: videoRules.maxFrameRate } : {}),
      },
      audio: { ...audioShape, codec: "aac", quality: audioQuality, forceTranscode: true },
    });
    const lost = conversion.discardedTracks.find((entry) => entry.track === track || entry.track === audio);
    if (!conversion.isValid || lost)
      throw new VideoRefusal(lost?.reason === "no_encodable_target_codec" ? t("video.browserCannotCompress") : t("video.couldNotUse"));
    conversion.onProgress = (value) => {
      share = Math.min(1, Math.max(0, value));
      progress(share);
    };
    let stopped = false;
    stopConversion = () => {
      if (stopped) return;
      stopped = true;
      void conversion.cancel().catch(() => undefined);
    };
    signal.addEventListener("abort", stopConversion, { once: true });
    try {
      await conversion.execute();
    } catch (error) {
      signal.throwIfAborted();
      if (stopped) throw tooLarge(expectedVideoBytes(written.size, share), true);
      throw new Error(t("video.couldNotPrepare"), { cause: error });
    } finally {
      signal.removeEventListener("abort", stopConversion);
    }
    signal.throwIfAborted();
    if (!written.size) throw new Error(t("video.couldNotPrepare"));
    if (written.size > videoRules.maxVideoBytes) throw tooLarge(written.size, false);
    const file = written.file(videoFileName(), videoRules.mediaType);
    const video = await describe(media, file);
    if (!video) throw new Error(t("video.couldNotPrepare"));
    const poster = await posterOf(media, file).catch(() => undefined);
    return { file, video, ...(poster ? { poster } : {}) };
  } finally {
    input.dispose();
  }
}

async function describe(media: Engine, file: Blob): Promise<AttachmentVideo | undefined> {
  const input = new media.Input({ source: new media.BlobSource(file), formats: [media.MP4] });
  try {
    const track = await input.getPrimaryVideoTrack();
    if (!track) return undefined;
    const durationMs = Math.round((await input.computeDuration()) * 1000);
    return attachmentVideo(Math.max(1, durationMs), await track.getDisplayWidth(), await track.getDisplayHeight());
  } finally {
    input.dispose();
  }
}

export async function videoPoster(file: Blob): Promise<PreparedPreview | undefined> {
  return serially(async () => posterOf(await engine(), file));
}

export async function videoStill(file: Blob): Promise<Blob | undefined> {
  return (await posterOf(await engine(), file))?.blob;
}

async function posterOf(media: Engine, file: Blob): Promise<PreparedPreview | undefined> {
  const input = new media.Input({ source: new media.BlobSource(file), formats: media.ALL_FORMATS });
  try {
    const track = await input.getPrimaryVideoTrack();
    if (!track || !await track.canDecode()) return undefined;
    const size = previewSize(await track.getDisplayWidth(), await track.getDisplayHeight());
    const sink = new media.CanvasSink(track, { ...size, fit: "fill" });
    const frame = await sink.getCanvas(await track.getFirstTimestamp());
    if (!frame) return undefined;
    const blob = await firstFitting((quality) => jpeg(frame.canvas, quality));
    return blob && { blob, ...size };
  } finally {
    input.dispose();
  }
}

async function jpeg(canvas: HTMLCanvasElement | OffscreenCanvas, quality: number): Promise<Blob> {
  const blob = "convertToBlob" in canvas
    ? await canvas.convertToBlob({ type: "image/jpeg", quality })
    : await new Promise<Blob | null>((resolve) => canvas.toBlob(resolve, "image/jpeg", quality));
  if (!blob || blob.type !== "image/jpeg") throw new Error(t("composerThumbnails.thisBrowserCannotDrawPreview"));
  return blob;
}
