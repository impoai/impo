import { frameLevel, SAMPLE_RATE, type Capture, type CaptureFactory } from "@nomoat/voice-input/client";

export const VOICE_SAMPLE_RATE = SAMPLE_RATE;
export const HOLD_LIMIT_MS = 60_000;
const limit = HOLD_LIMIT_MS * VOICE_SAMPLE_RATE / 1000;

function loudness(pcm: Int16Array): number {
  let sum = 0;
  for (const sample of pcm) sum += sample * sample;
  return frameLevel(Math.sqrt(sum / Math.max(1, pcm.length)));
}

export class VoiceTape {
  opened = false;
  level = 0;
  pausedAt: number | undefined;
  onLateMicrophone: () => void = () => {};
  private chunks: Int16Array[] = [];
  private size = 0;
  private turn = 0;
  private running = false;
  private keepsAudio = false;
  private microphone: Capture | undefined;

  constructor(private readonly now: () => number = Date.now) {}

  get durationMs(): number {
    return Math.floor(this.size * 1000 / VOICE_SAMPLE_RATE);
  }

  begin(keepsAudio: boolean) {
    this.end();
    this.turn++;
    this.running = true;
    this.keepsAudio = keepsAudio;
    this.opened = false;
    this.level = 0;
    this.pausedAt = undefined;
    this.chunks = [];
    this.size = 0;
  }

  samples(): Int16Array {
    const all = new Int16Array(this.size);
    let at = 0;
    for (const chunk of this.chunks) {
      all.set(chunk, at);
      at += chunk.length;
    }
    return all;
  }

  end() {
    this.running = false;
    this.level = 0;
    const microphone = this.microphone;
    this.microphone = undefined;
    microphone?.stop();
  }

  wrap(base: CaptureFactory): CaptureFactory {
    return async (sink) => {
      const turn = this.turn;
      const askedAt = this.now();
      const current = () => this.running && this.turn === turn;
      let listening = true;
      const microphone = await base({
        samples: (pcm) => {
          if (current()) this.add(pcm);
          if (listening) sink.samples(pcm);
        },
        interrupted: () => {
          if (current()) this.pausedAt ??= this.now();
          if (listening) sink.interrupted();
        },
        resumed: () => {
          if (current()) this.pausedAt = undefined;
          if (listening) sink.resumed();
        },
      });
      if (!current()) {
        microphone.stop();
        if (this.now() - askedAt >= 1000) this.onLateMicrophone();
        return { stop() {} };
      }
      this.opened = true;
      this.microphone = microphone;
      return {
        stop: () => {
          listening = false;
          if (!this.keepsAudio && this.turn === turn) this.end();
        },
      };
    };
  }

  private add(pcm: Int16Array) {
    this.level = loudness(pcm);
    const room = limit - this.size;
    if (room <= 0 || !pcm.length) return;
    const chunk = pcm.slice(0, room);
    this.chunks.push(chunk);
    this.size += chunk.length;
  }
}
