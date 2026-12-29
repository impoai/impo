const side = 640;
export type CameraPicture = { t: "camera"; key: number; width: number; height: number; pixels: ArrayBuffer };

// Not every browser tells a page about the camera.
export const cameraPermission = () => Promise.resolve().then(() => navigator.permissions.query({ name: "camera" as PermissionName })).catch(() => undefined);

/** Some browsers report a withdrawn permission before they end the track. */
export async function watchCameraAccess(signal: AbortSignal, revoke: () => void) {
  const access = await cameraPermission();
  if (!access || signal.aborted) return;
  const changed = () => {
    if (!signal.aborted && access.state !== "granted") revoke();
  };
  access.addEventListener("change", changed, { signal });
  if (access.state === "denied") changed();
}

export interface CameraHost {
  /** Sends one message to the runtime in the game frame. */
  send: (value: object) => void;
  /** Sends one picture. The player transfers its pixels. */
  picture: (picture: CameraPicture) => void;
  /** Asks the player, with the name of the game. The signal ends the question. */
  ask: (signal: AbortSignal) => Promise<boolean>;
  /** The player agreed and the browser did not. */
  refused?: () => void;
  opened?: () => void;
}

interface Run { key: number; ended: AbortController; stream?: MediaStream; video?: HTMLVideoElement; time: number; waiting: boolean }

/**
 * The camera of one game page. This page holds the stream and gives the game single pictures, the next one only after the
 * game drew the last. The frames of the game never get the permission, the stream or the name of the device.
 */
export class GameCamera {
  // Pixels cross the two frames in every browser. An image bitmap does not.
  private canvas = document.createElement("canvas");
  private run?: Run;
  private host: CameraHost;

  constructor(host: CameraHost) { this.host = host; }

  static available() { return window.isSecureContext && !!navigator.mediaDevices?.getUserMedia; }

  async open(key: number, facing: unknown) {
    const refuse = (error: string) => this.host.send({ t: "reply", key, value: null, error });
    if (this.run) return refuse("busy");
    const run: Run = { key, ended: new AbortController(), time: -1, waiting: false };
    this.run = run;
    const { signal } = run.ended;
    const agreed = await this.host.ask(signal).catch(() => false);
    // The runtime has already told the game why a request ended before its answer.
    if (signal.aborted) return;
    if (!agreed) { this.close(key); return refuse("denied"); }
    try {
      const stream = await navigator.mediaDevices.getUserMedia({ audio: false, video: {
        facingMode: { ideal: facing === "environment" ? "environment" : "user" },
        width: { ideal: side }, height: { ideal: 480 }, frameRate: { ideal: 30 },
      } });
      if (signal.aborted) return stream.getTracks().forEach(track => track.stop());
      run.stream = stream;
      for (const track of stream.getTracks()) track.onended = () => this.lost(key);
      const video = run.video = document.createElement("video");
      video.muted = video.playsInline = true;
      video.srcObject = stream;
      await video.play();
    } catch (error) {
      if (signal.aborted) return;
      this.close(key);
      const name = error instanceof DOMException ? error.name : "";
      if (name === "NotAllowedError") this.host.refused?.();
      return refuse(name === "NotAllowedError" ? "denied" : name === "NotReadableError" || name === "AbortError" ? "busy" : "unavailable");
    }
    if (signal.aborted) return;
    this.host.opened?.();
    this.host.send({ t: "reply", key, value: true });
    this.next(key);
  }

  /** The game drew the last picture. Send the next new one. */
  next(key: unknown) {
    const { run } = this;
    if (!run?.video || run.key !== key || run.waiting) return;
    const { video, ended: { signal } } = run;
    run.waiting = true;
    const look = () => {
      if (signal.aborted) return;
      if (video.readyState < 2 || !video.videoWidth || video.currentTime === run.time) return void requestAnimationFrame(look);
      run.time = video.currentTime;
      const scale = Math.min(1, side / Math.max(video.videoWidth, video.videoHeight));
      const width = Math.max(1, Math.round(video.videoWidth * scale)), height = Math.max(1, Math.round(video.videoHeight * scale));
      const { canvas } = this;
      if (canvas.width !== width) canvas.width = width;
      if (canvas.height !== height) canvas.height = height;
      try {
        const context = canvas.getContext("2d", { willReadFrequently: true })!;
        context.drawImage(video, 0, 0, width, height);
        const pixels = context.getImageData(0, 0, width, height).data.buffer as ArrayBuffer;
        run.waiting = false;
        this.host.picture({ t: "camera", key: run.key, width, height, pixels });
      } catch { this.lost(run.key); }
    };
    requestAnimationFrame(look);
  }

  private lost(key: number) {
    if (this.run?.key !== key) return;
    this.close(key);
    this.host.send({ t: "cameraStop", key });
  }

  /** Ends the camera or its question. Without a key it ends whatever is open. */
  close(key?: unknown) {
    const { run } = this;
    if (!run || key !== undefined && run.key !== key) return;
    this.run = undefined;
    run.ended.abort();
    for (const track of run.stream?.getTracks() ?? []) { track.onended = null; track.stop(); }
    if (run.video) run.video.srcObject = null;
    this.canvas.width = this.canvas.height = 1;
  }
}
