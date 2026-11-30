import { stopReading } from "./read-aloud";

// Microphone in, voice out, for Live Mode: 16 kHz PCM16 frames of 40 ms go to
// the gateway continuously (silence too, or the brain never hears a turn end),
// and 24 kHz PCM16 from the brain is scheduled back to back for playback.

const CAPTURE_RATE = 16_000;
const PLAYBACK_RATE = 24_000;
const FRAME_SAMPLES = 640;   // 40 ms at 16 kHz

const worklet = `class Capture extends AudioWorkletProcessor {
  constructor() { super(); this.buffer = new Int16Array(${FRAME_SAMPLES}); this.n = 0; }
  process(inputs) {
    const channel = inputs[0][0];
    if (!channel) return true;
    let peak = 0;
    for (let i = 0; i < channel.length; i++) {
      const v = Math.max(-1, Math.min(1, channel[i]));
      peak = Math.max(peak, Math.abs(v));
      this.buffer[this.n++] = v * 0x7fff;
      if (this.n === this.buffer.length) { this.port.postMessage({ pcm: this.buffer.buffer.slice(0), peak }); this.n = 0; }
    }
    return true;
  }
}
registerProcessor('capture', Capture);`;

function toBase64(buffer: ArrayBuffer): string {
  let binary = "";
  const bytes = new Uint8Array(buffer);
  for (let offset = 0; offset < bytes.length; offset += 0x8000) binary += String.fromCharCode(...bytes.subarray(offset, offset + 0x8000));
  return btoa(binary);
}

export class LiveAudio {
  private capture: AudioContext | null = null;
  private playback: AudioContext | null = null;
  private stream: MediaStream | null = null;
  private analyser: AnalyserNode | null = null;
  private sources: AudioBufferSourceNode[] = [];
  private playHead = 0;
  private silence = toBase64(new Int16Array(FRAME_SAMPLES).buffer);
  /** Microphone level 0..1, read by the animation loop. */
  micLevel = 0;
  muted = false;

  constructor(private readonly onFrame: (base64: string) => void) {}

  /** Call from a click handler: browsers let audio start only after a gesture. */
  async start() {
    // A Call or Live opens the microphone, which must never hear a reply (contracts/message-actions.md).
    stopReading();
    this.playback = new AudioContext({ sampleRate: PLAYBACK_RATE });
    await this.playback.resume();
    this.analyser = this.playback.createAnalyser();
    this.analyser.fftSize = 512;
    this.analyser.connect(this.playback.destination);
    await this.listen();
  }

  /** Open the microphone; callable again after the person fixes a permission or device. */
  async listen() {
    if (this.stream) return;
    if (!navigator.mediaDevices?.getUserMedia || typeof AudioWorkletNode === "undefined")
      throw new DOMException("Live audio is unavailable here", "NotSupportedError");
    this.stream = await navigator.mediaDevices.getUserMedia({ audio: { echoCancellation: true, noiseSuppression: true, autoGainControl: true, channelCount: 1 } });
    this.capture = new AudioContext({ sampleRate: CAPTURE_RATE });
    await this.capture.audioWorklet.addModule(URL.createObjectURL(new Blob([worklet], { type: "text/javascript" })));
    const node = new AudioWorkletNode(this.capture, "capture");
    this.capture.createMediaStreamSource(this.stream).connect(node);
    node.port.onmessage = (event: MessageEvent<{ pcm: ArrayBuffer; peak: number }>) => {
      this.micLevel = this.muted ? 0 : event.data.peak;
      this.onFrame(this.muted ? this.silence : toBase64(event.data.pcm));
    };
  }

  play(base64: string) {
    if (!this.playback || !this.analyser) return;
    const bytes = Uint8Array.from(atob(base64), (c) => c.charCodeAt(0));
    const pcm = new Int16Array(bytes.buffer, bytes.byteOffset, bytes.byteLength >> 1);
    const buffer = this.playback.createBuffer(1, pcm.length, PLAYBACK_RATE);
    const channel = buffer.getChannelData(0);
    for (let i = 0; i < pcm.length; i++) channel[i] = pcm[i] / 0x8000;
    const source = this.playback.createBufferSource();
    source.buffer = buffer;
    source.connect(this.analyser);
    this.playHead = Math.max(this.playHead, this.playback.currentTime);
    source.start(this.playHead);
    this.playHead += buffer.duration;
    this.sources.push(source);
    source.onended = () => { this.sources = this.sources.filter((s) => s !== source); };
  }

  /** The person spoke over the voice: drop what was queued. */
  interrupt() {
    for (const source of this.sources) { try { source.stop(); } catch { /* already done */ } }
    this.sources = [];
    this.playHead = 0;
  }

  get speaking() { return this.sources.length > 0; }

  /** Voice output level 0..1, for the animation. */
  voiceLevel(): number {
    if (!this.analyser || !this.sources.length) return 0;
    const data = new Uint8Array(this.analyser.fftSize);
    this.analyser.getByteTimeDomainData(data);
    let peak = 0;
    for (const v of data) peak = Math.max(peak, Math.abs(v - 128));
    return peak / 128;
  }

  stop() {
    this.interrupt();
    this.stream?.getTracks().forEach((track) => track.stop());
    void this.capture?.close();
    void this.playback?.close();
    this.capture = this.playback = this.analyser = null;
    this.stream = null;
  }
}
