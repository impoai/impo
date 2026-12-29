import { validPackAsset } from "./mini-game-asset.ts";

export type GameRuntime = 1 | 2 | 3 | 4 | 5 | 6 | 7 | 10;
export const currentRuntime = 16 as const;
export const runtimeBaseline = 7 as const;
export const godotRuntime = 10 as const;
export const trackingFaceRuntime = 18 as const;
export const trackingRuntime = 16 as const;
export const faceRuntime = 14 as const;
export const tiltRuntime = 13 as const;
export const motionRuntime = 12 as const;
export const cameraRuntime = 11 as const;
/** Whether a host of this revision meets the minimum of a pack. Above the camera host each minimum names one input. */
export function acceptsMinimum(minimum: number, host: number): boolean {
  if (minimum <= cameraRuntime) return minimum >= 1 && minimum <= host;
  const face = host === faceRuntime || host === 15 || host === trackingFaceRuntime || host === 19;
  if (minimum === motionRuntime) return face || host === motionRuntime;
  if (minimum === tiltRuntime) return host === tiltRuntime || host === 15 || host === 17 || host === 19;
  if (minimum === faceRuntime) return face;
  return minimum === trackingRuntime && host >= trackingRuntime && host <= 19;
}
export const isPackRuntime = (profile: number): profile is GameRuntime =>
  Number.isInteger(profile) && (profile >= 1 && profile <= runtimeBaseline || profile === godotRuntime);
export const packVersion = (profile: GameRuntime) => profile === godotRuntime ? "2.3" : sdkVersions[profile];
export function runtimeVersion(revision: number): string {
  if (revision === 19) return "2.6+face+tilt";
  if (revision === 17) return "2.6+tilt";
  if (revision === trackingFaceRuntime) return "2.6+face";
  if (revision === trackingRuntime) return "2.6";
  if (revision === faceRuntime) return "2.5+face";
  if (revision === tiltRuntime) return "2.4+tilt";
  if (revision === motionRuntime) return "2.5";
  if (revision === cameraRuntime) return "2.4";
  if (revision === godotRuntime) return "2.3";
  if (revision === 9) return "2.2";
  if (revision === 8) return "2.1";
  return revision === 1 ? "1.0" : sdkVersions[revision] ?? "r" + revision;
}
export function runtimeRequirements(game: Record<string, unknown>) {
  const floor = game.minRuntime;
  const profile = game.packRuntime === undefined ? floor : game.packRuntime;
  if (typeof floor !== "number" || !Number.isInteger(floor) || floor < 1 || floor > 2147483647 ||
      typeof profile !== "number" || !Number.isInteger(profile) || profile < 1 || profile > floor ||
      (game.packRuntime !== undefined && floor < runtimeBaseline)) return;
  return { minRuntime: Math.max(runtimeBaseline, floor), packRuntime: profile };
}
/** The verified pack of a game that needs host 2.4 declares the camera. The app admits only its first-party games. */
export function usesCamera(game: { minRuntime: number; packRuntime: number }, sources: ReadonlyMap<string, string>): boolean {
  return game.packRuntime === runtimeBaseline && (game.minRuntime === cameraRuntime || game.minRuntime === trackingRuntime) &&
    record(JSON.parse(sources.get("game.json") ?? "null"))?.camera === true;
}
export type Tracking = "body" | "hand";
/** What the pack follows with the engine and the models of host 2.6. */
export function usesTracking(game: { minRuntime: number; packRuntime: number }, sources: ReadonlyMap<string, string>): Tracking | undefined {
  if (game.minRuntime !== trackingRuntime) return;
  const kind = record(JSON.parse(sources.get("game.json") ?? "null"))?.tracking;
  if (!usesCamera(game, sources) || (kind !== "body" && kind !== "hand")) throw Error("Invalid tracking package");
  return kind;
}
/** The longest input of the two first-party toys that have a model route. */
export const readingLimits: Readonly<Record<string, number>> = { "tarot-reading": 40, "fingertip-sky": 1024 };
/** The limit of this pack, or -1 when it has no model route. */
export function readingLimit(game: { id: string; minRuntime: number; packRuntime: number }): number {
  if (game.id === "tarot-reading") return game.minRuntime === 8 && game.packRuntime === 1 ? readingLimits[game.id]! : -1;
  return game.id === "fingertip-sky" && game.packRuntime === runtimeBaseline && (game.minRuntime === cameraRuntime || game.minRuntime === trackingRuntime) ? readingLimits[game.id]! : -1;
}
/** A question to a model can hold pictures, so its message may be longer than the others of a page. */
export const modelMessageStart = '{"t":"service","name":"plugin:llm",';
export const modelMessageLimit = 1600000;
export type FaceMotion = "tilt" | "jaw";
export function motionAction(game: { id: string; faceMotion?: FaceMotion; phoneTilt?: true; kind?: string; creator?: string; minRuntime: number; packRuntime: number },
  sources: ReadonlyMap<string, string>): FaceMotion | undefined {
  const config = record(JSON.parse(sources.get("game.json") ?? "null"));
  const action = config?.faceMotion;
  if (game.phoneTilt !== undefined || config?.phoneTilt !== undefined || game.minRuntime === tiltRuntime)
    throw Error("Phone input requires a native player");
  const face = game.minRuntime === faceRuntime || game.minRuntime === motionRuntime;
  if (!face && action === undefined && game.faceMotion === undefined) return;
  if (!face || game.kind || game.creator || game.id.startsWith("u-") || action !== game.faceMotion ||
      game.packRuntime !== runtimeBaseline || config?.requiresSDK !== "2.0" || config?.camera !== undefined ||
      (action !== "tilt" && action !== "jaw")) throw Error("Invalid motion package");
  return action;
}

export interface PackAsset { bytes: number; type: string }
export const sdkVersions = [undefined, undefined, "1.1", "1.2", "1.3", "1.4", "1.5", "2.0"] as const;
const record = (value: unknown): Record<string, unknown> | undefined =>
  value !== null && typeof value === "object" && !Array.isArray(value) ? value as Record<string, unknown> : undefined;
const assetPath = /^assets\/(?:[a-z0-9_-]+\/)*[a-z0-9_-]+\.(?:png|jpg|jpeg|webp|wav|mp3|bin)$/;
const types: Record<string, string> = { png: "image/png", jpg: "image/jpeg", jpeg: "image/jpeg", webp: "image/webp", wav: "audio/wav", mp3: "audio/mpeg", bin: "application/octet-stream" };

export function packageAssets(runtime: GameRuntime, sources: Map<string, string>, binary: Map<string, Uint8Array>): Record<string, PackAsset> {
  const fail = () => { throw new Error("Invalid game package"); };
  if (!isPackRuntime(runtime)) return fail();
  const config = record(JSON.parse(sources.get("game.json") ?? "null"));
  if (!config) return fail();
  const linked = sources.has("godot.js");
  const modules = [...sources.keys(), ...binary.keys()].filter(path => /^(?:toy12|toynext)\//i.test(path));
  if (runtime === 1) {
    if (config.requiresSDK !== undefined || config.sdkModules !== undefined || linked || modules.length) return fail();
    return {};
  }
  if (runtime === godotRuntime) {
    if (config.requiresSDK !== "2.3" || config.requiresGodot !== "4.6" || config.sdkModules !== undefined ||
        [...sources.keys()].some(path => path.endsWith(".js") && path !== "game.js")) return fail();
    const assets = declaredAssets(config, sources, binary) ?? fail();
    const game = binary.get("assets/game.bin");
    if (Object.keys(assets).join() !== "assets/game.bin" || !game || String.fromCharCode(...game.subarray(0, 4)) !== "GDPC") return fail();
    return assets;
  }
  if (config.requiresSDK !== sdkVersions[runtime] || !linked) return fail();
  if (runtime === 2) {
    if (modules.length || config.sdkModules !== undefined) return fail();
    return {};
  }
  const names = config.sdkModules;
  if (!Array.isArray(names) || names.length > 256 || !names.includes("math") || new Set(names).size !== names.length ||
      !names.every(name => typeof name === "string" && /^[a-z][a-z0-9]*$/.test(name)) ||
      (names.includes("random") && !sources.has("licenses/pcg.json")) || sources.has("lobby.js") || sources.has("table-client.js")) return fail();
  const folder = runtime === 3 ? "toy12" : "toyNext";
  const expected = new Set(names.map(name => `${folder}/${name}.js`));
  if (modules.length !== expected.size || modules.some(path => !expected.has(path))) return fail();
  if (runtime === 3) return {};
  if (names.join("\0") !== [...names].sort().join("\0")) return fail();
  return declaredAssets(config, sources, binary) ?? fail();
}

function declaredAssets(config: Record<string, unknown>, sources: Map<string, string>, binary: Map<string, Uint8Array>): Record<string, PackAsset> | undefined {
  const fail = () => undefined;
  if (!Array.isArray(config.assets) || config.assets.length > 96) return fail();
  const encoder = new TextEncoder();
  let codeBytes = 0;
  for (const source of sources.values()) {
    const bytes = encoder.encode(source).length;
    if (bytes > 1024 * 1024) return fail();
    codeBytes += bytes;
  }
  if (codeBytes > 8 * 1024 * 1024) return fail();
  const assets: Record<string, PackAsset> = Object.create(null);
  const paths: string[] = [];
  let total = 0;
  for (const value of config.assets) {
    const item = record(value);
    const path = item?.path;
    if (!item || Object.keys(item).sort().join(",") !== "bytes,path,type" || typeof path !== "string" || !assetPath.test(path) || Object.hasOwn(assets, path)) return fail();
    const data = binary.get(path);
    if (!data || !validPackAsset(path, data) || item.bytes !== data.length || data.length < 1 || data.length > 16 * 1024 * 1024 || item.type !== types[path.split(".").at(-1)!]) return fail();
    total += data.length;
    paths.push(path);
    assets[path] = { bytes: data.length, type: item.type as string };
  }
  if (total > 48 * 1024 * 1024 || binary.size !== paths.length || paths.join("\0") !== [...paths].sort().join("\0")) return fail();
  return assets;
}
