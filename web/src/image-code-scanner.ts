import { useSyncExternalStore } from "react";
import { imageCodeAction, inReadingOrder, type ImageCodeAction } from "./image-codes";

type DetectedCode = { rawValue: string; boundingBox: DOMRectReadOnly };
type CodeDetector = { detect(source: ImageBitmapSource): Promise<DetectedCode[]> };
type CodeDetectorType = { new (options: { formats: string[] }): CodeDetector; getSupportedFormats?: () => Promise<string[]> };

const detectorType = () => (globalThis as { BarcodeDetector?: CodeDetectorType }).BarcodeDetector;
const largestSide = 2048;

export const readsImageCodes = () => typeof detectorType() === "function" && typeof createImageBitmap === "function";

let detector: Promise<CodeDetector | undefined> | undefined;
function qrDetector(): Promise<CodeDetector | undefined> {
  detector ??= (async () => {
    const type = detectorType();
    if (!type) return undefined;
    const formats = await type.getSupportedFormats?.().catch(() => [] as string[]) ?? ["qr_code"];
    return formats.includes("qr_code") ? new type({ formats: ["qr_code"] }) : undefined;
  })().catch(() => undefined);
  return detector;
}

export async function imageCodePayloads(blob: Blob): Promise<string[]> {
  const reader = await qrDetector();
  if (!reader) return [];
  const bitmap = await createImageBitmap(blob);
  let source = bitmap;
  try {
    const longest = Math.max(bitmap.width, bitmap.height);
    if (longest > largestSide) {
      const scale = largestSide / longest;
      source = await createImageBitmap(bitmap, {
        resizeWidth: Math.max(1, Math.round(bitmap.width * scale)), resizeHeight: Math.max(1, Math.round(bitmap.height * scale)), resizeQuality: "high",
      });
    }
    const { width, height } = source;
    if (!width || !height) return [];
    const codes = await reader.detect(source);
    return inReadingOrder(codes.filter((code) => !!code.rawValue).map((code) => ({
      payload: code.rawValue, top: code.boundingBox.top / height, left: code.boundingBox.left / width,
    })));
  } finally {
    if (source !== bitmap) source.close();
    bitmap.close();
  }
}

type Pending = { key: string; source: string; blob: Blob; soon: boolean };

const idle = (soon: boolean) => new Promise<void>((resolve) => {
  if (!soon && typeof requestIdleCallback === "function") requestIdleCallback(() => resolve(), { timeout: 2000 });
  else setTimeout(resolve, 0);
});

export class ImageCodeScanner {
  private found = new Map<string, ImageCodeAction>();
  private checked = new Set<string>();
  private waiting: Pending[] = [];
  private running = false;
  private listeners = new Set<() => void>();

  constructor(
    private read: (blob: Blob) => Promise<string[]> = imageCodePayloads,
    private wait: (soon: boolean) => Promise<void> = idle,
    private enabled: () => boolean = readsImageCodes,
  ) {}

  action(key: string | undefined): ImageCodeAction | undefined {
    return key === undefined ? undefined : this.found.get(key);
  }

  subscribe = (listener: () => void) => {
    this.listeners.add(listener);
    return () => { this.listeners.delete(listener); };
  };

  scan(key: string, source: string, blob: Blob, soon = false) {
    if (!this.enabled() || this.found.has(key) || this.checked.has(source)) return;
    if (soon) this.waiting = [{ key, source, blob, soon }, ...this.waiting.filter((entry) => entry.source !== source)];
    else if (!this.waiting.some((entry) => entry.source === source)) this.waiting.push({ key, source, blob, soon });
    if (this.running) return;
    this.running = true;
    void this.drain();
  }

  private async drain() {
    try {
      for (let next = this.waiting.shift(); next; next = this.waiting.shift()) {
        if (this.found.has(next.key) || this.checked.has(next.source)) continue;
        await this.wait(next.soon);
        if (this.found.has(next.key) || this.checked.has(next.source)) continue;
        const payloads = await this.read(next.blob).catch(() => [] as string[]);
        this.checked.add(next.source);
        const action = imageCodeAction(payloads);
        if (action && !this.found.has(next.key)) {
          this.found.set(next.key, action);
          for (const listener of [...this.listeners]) listener();
        }
      }
    } finally {
      this.running = false;
      if (this.waiting.length) {
        this.running = true;
        void this.drain();
      }
    }
  }
}

export const imageCodes = new ImageCodeScanner();

export function useImageCode(key: string | undefined, scanner: ImageCodeScanner = imageCodes): ImageCodeAction | undefined {
  return useSyncExternalStore(scanner.subscribe, () => scanner.action(key), () => undefined);
}
