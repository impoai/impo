import type { Tracking } from "./mini-game-runtime.ts";

const sizes = { "vision-body": 4_650_216, "vision-hand-detector": 1_919_420, "vision-hand-landmark": 2_023_432 } as const;
export type TrackingModel = keyof typeof sizes;
const models: Record<Tracking, readonly TrackingModel[]> = { body: ["vision-body"], hand: ["vision-hand-detector", "vision-hand-landmark"] };
export const isTrackingModel = (kind: Tracking, name: unknown): name is TrackingModel => (models[kind] as readonly unknown[]).includes(name);
const kept = new Map<TrackingModel, Promise<ArrayBuffer>>();

/** Fetches a model once per page. `address` is where the site serves the file from `minigames/tracking`. */
export function loadTrackingModel(name: TrackingModel, address: string): Promise<ArrayBuffer> {
  const known = kept.get(name);
  if (known) return known;
  const loading = (async () => {
    const response = await fetch(address, { credentials: "omit" });
    const bytes = response.ok ? await response.arrayBuffer() : undefined;
    if (bytes?.byteLength !== sizes[name]) throw new Error("Tracking model unavailable");
    return bytes;
  })();
  kept.set(name, loading);
  loading.catch(() => { if (kept.get(name) === loading) kept.delete(name); });
  return loading;
}
