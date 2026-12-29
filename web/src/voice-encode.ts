import { VOICE_SAMPLE_RATE } from "./voice-tape";

export const voiceMediaType = "audio/mp4";
export const soundMediaType = "audio/wav";
const wavHeader = 44;
const shape = { numberOfChannels: 1, sampleRate: VOICE_SAMPLE_RATE };
const bitrate = 32_000;

type Engine = typeof import("mediabunny");
type AacEncoder = typeof import("@mediabunny/aac-encoder");
let engineLoading: Promise<Engine> | undefined;
let encoderLoading: Promise<AacEncoder> | undefined;
let registered = false;

const engine = () => engineLoading ??= import("mediabunny").catch((error) => {
  engineLoading = undefined;
  throw error;
});

async function bundledEncoder() {
  const { registerAacEncoder } = await (encoderLoading ??= import("@mediabunny/aac-encoder").catch((error) => {
    encoderLoading = undefined;
    throw error;
  }));
  if (!registered) registerAacEncoder();
  registered = true;
}

const nativeEncoder = async ({ canEncodeAudio, Quality }: Engine) =>
  canEncodeAudio("aac", { ...shape, quality: new Quality({ bitrate }) });

export async function prepareVoiceEncoder(): Promise<void> {
  if (!await nativeEncoder(await engine())) await bundledEncoder();
}

async function mux({ AudioSample, AudioSampleSource, BufferTarget, Mp4OutputFormat, Output, Quality }: Engine, samples: Int16Array): Promise<Blob> {
  const target = new BufferTarget();
  const output = new Output({ format: new Mp4OutputFormat({ fastStart: "in-memory" }), target });
  const source = new AudioSampleSource({ codec: "aac", quality: new Quality({ bitrate }) });
  output.addAudioTrack(source);
  try {
    await output.start();
    for (let at = 0; at < samples.length; at += VOICE_SAMPLE_RATE) {
      const sample = new AudioSample({
        data: samples.slice(at, at + VOICE_SAMPLE_RATE), format: "s16", ...shape, timestamp: at / VOICE_SAMPLE_RATE,
      });
      try { await source.add(sample); } finally { sample.close(); }
    }
    await output.finalize();
  } catch (error) {
    if (output.state !== "finalized" && output.state !== "canceled") await output.cancel().catch(() => {});
    throw error;
  }
  if (!target.buffer?.byteLength) throw new Error("The recording has no audio");
  return new Blob([target.buffer], { type: voiceMediaType });
}

export function voiceWav(samples: Int16Array): Blob {
  const header = new DataView(new ArrayBuffer(wavHeader));
  const name = (at: number, text: string) => [...text].forEach((letter, index) => header.setUint8(at + index, letter.charCodeAt(0)));
  name(0, "RIFF");
  header.setUint32(4, wavHeader - 8 + samples.byteLength, true);
  name(8, "WAVEfmt ");
  header.setUint32(16, 16, true);
  header.setUint16(20, 1, true);
  header.setUint16(22, 1, true);
  header.setUint32(24, VOICE_SAMPLE_RATE, true);
  header.setUint32(28, VOICE_SAMPLE_RATE * 2, true);
  header.setUint16(32, 2, true);
  header.setUint16(34, 16, true);
  name(36, "data");
  header.setUint32(40, samples.byteLength, true);
  return new Blob([header, samples.slice()], { type: soundMediaType });
}

export async function wavSamples(sound: Blob): Promise<Int16Array> {
  return new Int16Array(await sound.slice(wavHeader).arrayBuffer());
}

export async function encodeVoice(samples: Int16Array): Promise<Blob> {
  if (!samples.length) throw new Error("The recording has no audio");
  const media = await engine();
  if (await nativeEncoder(media)) {
    try { return await mux(media, samples); } catch {}
  }
  await bundledEncoder();
  return mux(media, samples);
}
