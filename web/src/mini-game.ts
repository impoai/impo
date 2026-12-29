import type { GodotEngine } from "../../vendor/game-runtime/web/godot-engine";
import { hostRuntime } from "./mini-game-host";
import { acceptsMinimum, godotRuntime, isPackRuntime, modelMessageLimit, modelMessageStart, packageAssets, packVersion, readingLimit, runtimeRequirements, usesCamera, usesTracking, type GameRuntime, type PackAsset, type Tracking } from "../../vendor/game-runtime/web/mini-game-runtime";
import { hostBytes } from "../../vendor/game-runtime/web/game-relay";
import type { GameInputs } from "./tracking";
import { ApiError, type ImpoClient } from "./api/client";
import { record } from "./api/types";
import { gamePermissions } from "./generated-ui-sandbox";
import { storeMessageLimit, storeMessageStart } from "./mini-game-storage";
import type { GameMessage } from "./in-app-links";
import { t } from "./i18n/runtime";
import { resolveToymix } from "./toymix-answer";

export interface GameLaunch {
  game: string;
  kind: GameMessage["kind"] | "toymix";
  id: string;
  scope: string;
  url?: string;
}

export interface GamePackage {
  title: string;
  hint: string;
  language: string;
  id: string;
  players: number;
  runtime: GameRuntime;
  sha256: string;
  minRuntime: number;
  camera: boolean;
  tracking?: Tracking;
  packAssets: Record<string, PackAsset>;
  sources: Map<string, string>;
  assets: Record<string, string>;
}

const limit = 8 * 1024 * 1024;
const pathPattern = /^(?:[a-zA-Z0-9_-]+\/)*[a-zA-Z0-9_-]+(?:\.[a-zA-Z0-9_-]+)*\.(?:js|json|png|jpg|jpeg|webp|mp3|wav|bin)$/;
const mime: Record<string, string> = { png: "image/png", jpg: "image/jpeg", jpeg: "image/jpeg", webp: "image/webp", mp3: "audio/mpeg", wav: "audio/wav" };
const invalid = () => new Error("Invalid game package");

function gameLabel(game: Record<string, unknown>, locale: string) {
  const copy = record(game.copy);
  const language = locale === "zh-TW" ? "zh-Hant" : locale === "zh-CN" ? "zh-Hans" : locale.split("-")[0];
  const label = copy?.[language] ?? copy?.en;
  if (!Array.isArray(label) || label.length !== 2 || !label.every(s => typeof s === "string" && s.trim() && !/[\p{Cc}\p{Cf}]/u.test(s)) ||
      [...label[0]].length > 60 || [...label[1]].length > 140) throw invalid();
  return { title: label[0] as string, hint: label[1] as string, language };
}

function dataURL(bytes: Uint8Array, extension: string) {
  let text = "";
  for (let offset = 0; offset < bytes.length; offset += 8192) text += String.fromCharCode(...bytes.subarray(offset, offset + 8192));
  return "data:" + (mime[extension] ?? "application/octet-stream") + ";base64," + btoa(text);
}

export async function readGamePackage(payload: unknown, expected: GameMessage, locale: string, runtime: number = 1): Promise<GamePackage | "update"> {
  const response = record(payload);
  const link = record(response?.link);
  if (link?.version !== 1 || link.game !== expected.game || link.kind !== expected.kind || expected.kind === "result" ||
      (typeof response?.pack !== "string" && response?.pack !== undefined)) throw invalid();
  return decodeGame(record(response?.game), response?.pack, expected.game, expected.kind !== "score", locale, runtime);
}

export async function readToymixGame(api: ImpoClient, id: string, signal: AbortSignal, locale: string) {
  if (!/^[a-z][a-z0-9-]{0,39}$/.test(id) || id.startsWith("u-") || id === "five" || id === "sketch") throw invalid();
  const answer = await resolveToymix(api, id, signal);
  const game = answer.card?.here ? record(answer.open?.game) : undefined;
  if (!game) throw new ApiError(t("miniGame.failed"), 404, "mini_game_unavailable", false);
  if (game.id !== id || game.creator !== "system" || game.minPlayers !== 1 || game.maxPlayers !== 1 ||
      !Number.isSafeInteger(game.version) || !runtimeRequirements(game) ||
      typeof game.bytes !== "number" || !Number.isSafeInteger(game.bytes) || game.bytes < 1 || game.bytes > 64 * 1024 * 1024) throw invalid();
  if (typeof game.minRuntime === "number" && !acceptsMinimum(game.minRuntime, hostRuntime)) return "update";
  const response = await api.response("/mini-games/games/" + id + "/play", { method: "POST", signal, headers: { Accept: "application/octet-stream" },
    body: JSON.stringify({ version: game.version }) });
  const length = response.headers.get("Content-Length");
  if (response.headers.get("Content-Type") !== "application/octet-stream" || !response.body ||
      (length !== null && Number(length) !== game.bytes)) {
    await response.body?.cancel();
    throw invalid();
  }
  const bytes = new Uint8Array(game.bytes);
  const reader = response.body.getReader();
  let offset = 0;
  try {
    for (;;) {
      const { value, done } = await reader.read();
      if (done) break;
      if (offset + value.length > bytes.length) throw invalid();
      bytes.set(value, offset);
      offset += value.length;
    }
  } catch (error) {
    await reader.cancel().catch(() => {});
    throw error;
  } finally {
    reader.releaseLock();
  }
  if (offset !== bytes.length) throw invalid();
  signal.throwIfAborted();
  return decodeGame(game, bytes, id, false, locale, hostRuntime);
}

async function decodeGame(game: Record<string, unknown> | undefined, pack: unknown, id: string, multiplayer: boolean,
  locale: string, runtime: number): Promise<GamePackage | "update"> {
  if (!game ||
      game.creator !== "system" || game.id !== id || !/^[a-z][a-z0-9-]{0,39}$/.test(game.id) || game.id.startsWith("u-") ||
      typeof game.version !== "number" || !Number.isInteger(game.version) || game.version < 1 || game.version > 999_999 ||
      typeof game.minRuntime !== "number" || !Number.isInteger(game.minRuntime) || game.minRuntime < 1) throw invalid();
  const requirements = runtimeRequirements(game);
  if (!requirements || !Number.isInteger(runtime) || runtime < 1 || runtime > hostRuntime) throw invalid();
  if (!acceptsMinimum(game.minRuntime, runtime) || !isPackRuntime(requirements.packRuntime)) return "update";
  const required = requirements.packRuntime;
  const room = game.id === "five" || game.id === "sketch";
  const players = room ? 2 : 1;
  if (room !== multiplayer || (room ? game.genre !== "room" : !["arcade", "aim", "puzzle"].includes(String(game.genre))) ||
      game.minPlayers !== players || game.maxPlayers !== players || (required > 1 && (room || game.agent === true)) ||
      typeof game.bytes !== "number" || !Number.isInteger(game.bytes) || game.bytes < 1 || game.bytes > (required >= 4 ? 64 * 1024 * 1024 : limit) ||
      typeof game.sha256 !== "string" || !/^[a-f0-9]{64}$/.test(game.sha256)) throw invalid();
  const label = gameLabel(game, locale);
  let data: Uint8Array<ArrayBuffer>;
  if (pack instanceof Uint8Array && pack.buffer instanceof ArrayBuffer) {
    data = new Uint8Array(pack.buffer, pack.byteOffset, pack.byteLength);
  } else {
    if (typeof pack !== "string" || pack.length !== Math.ceil(game.bytes / 3) * 4) throw invalid();
    const padding = pack.endsWith("==") ? 2 : pack.endsWith("=") ? 1 : 0;
    if (/[^A-Za-z0-9+/]/.test(pack.slice(0, pack.length - padding))) throw invalid();
    data = Uint8Array.from(atob(pack), c => c.charCodeAt(0));
  }
  if (data.byteLength !== game.bytes) throw invalid();
  const digest = new Uint8Array(await crypto.subtle.digest("SHA-256", data));
  if (Array.from(digest, b => b.toString(16).padStart(2, "0")).join("") !== game.sha256) throw invalid();
  const newline = data.subarray(0, 65536).indexOf(10);
  if (newline < 1) throw invalid();
  const decoder = new TextDecoder("utf-8", { fatal: true });
  const header = record(JSON.parse(decoder.decode(data.subarray(0, newline))));
  if (header?.format !== 1 || header.id !== game.id || !Array.isArray(header.files) || header.files.length > 256) throw invalid();
  const seen = new Set<string>();
  const sources = new Map<string, string>();
  let sourceBytes = 0;
  const assets: Record<string, string> = Object.create(null);
  const binary = new Map<string, Uint8Array>();
  let offset = newline + 1;
  for (const item of header.files) {
    const file = record(item);
    const path = file?.path, length = file?.bytes;
    if (typeof path !== "string" || path.length > 160 || !pathPattern.test(path) || seen.has(path.toLowerCase()) ||
        typeof length !== "number" || !Number.isInteger(length) || length < 1 || length > data.byteLength - offset) throw invalid();
    seen.add(path.toLowerCase());
    const bytes = data.subarray(offset, offset + length);
    offset += length;
    const extension = path.slice(path.lastIndexOf(".") + 1);
    if (extension === "js" || extension === "json") {
      sourceBytes += bytes.length;
      if (required >= 4 && (bytes.length > 1024 * 1024 || sourceBytes > 8 * 1024 * 1024)) throw invalid();
      sources.set(path, decoder.decode(bytes));
    }
    else binary.set(path, bytes);
  }
  if (offset !== data.byteLength || !sources.has("game.js") || !record(JSON.parse(sources.get("game.json") ?? "null"))) throw invalid();
  const packAssets = packageAssets(required, sources, binary);
  for (const [path, bytes] of binary) assets[path] = dataURL(bytes, path.split(".").at(-1)!);
  const listing = { minRuntime: game.minRuntime, packRuntime: required };
  return { id: game.id, sha256: game.sha256, minRuntime: game.minRuntime, camera: usesCamera(listing, sources), tracking: usesTracking(listing, sources), ...label, players, sources, assets, runtime: required, packAssets };
}

export interface GameReading { sha256: string; limit: number }

export function gameReading(game: GamePackage): GameReading | undefined {
  if (game.id.startsWith("u-") || game.players > 1) return undefined;
  return { sha256: game.sha256, limit: readingLimit({ id: game.id, minRuntime: game.minRuntime, packRuntime: game.runtime }) };
}

const escapeAttr = (s: string) => s.replaceAll("&", "&amp;").replaceAll('"', "&quot;").replaceAll("<", "&lt;").replaceAll(">", "&gt;");

export function miniGameDocument(game: GamePackage, runtime: string, saves: Record<string, string> = {}, engine?: GodotEngine, inputs?: GameInputs) {
  if ((game.runtime === godotRuntime) !== !!engine || game.tracking !== inputs?.tracking?.kind) throw invalid();
  const nonce = crypto.randomUUID().replaceAll("-", "");
  const network = game.camera ? "" : " https:";
  const policy = "default-src 'none'; script-src 'nonce-" + nonce + "'" + (engine ? " 'wasm-unsafe-eval' blob:" : "") + "; style-src 'unsafe-inline'; img-src data: blob:" + network + "; " +
    "media-src data: blob:" + network + "; font-src data:" + network + "; connect-src " + (game.camera ? "'none'" : "https: wss:") + "; object-src 'none'; worker-src 'none'; base-uri 'none'; form-action 'none'; ";
  const head = (frames: string) => '<!doctype html><html><head><meta charset="utf-8"><meta name="referrer" content="no-referrer">' +
    '<meta http-equiv="Content-Security-Policy" content="' + policy + "frame-src " + frames + '">' +
    '<style>html,body,iframe,canvas#screen{margin:0;width:100%;height:100%;border:0;display:block;touch-action:none;overflow:hidden;user-select:none}</style></head><body>';
  const script = (body: string) => '<script nonce="' + nonce + '">' + body.replace(/<\/script/gi, "<\\/script") + "\n</script>";
  const { language, title, hint, players } = game;
  const launch = {
    storage: players === 1 ? saves : {},
    options: { language, query: { game: game.id }, extConfig: { language, title, hint, minPlayers: players, maxPlayers: players, ...(game.runtime > 1 ? { sdkVersion: packVersion(game.runtime) } : {}) }, envVersion: "release" },
    language, assets: game.assets, packRuntime: game.runtime, ...(game.runtime >= 4 ? { packAssets: game.packAssets } : {}), ...(engine ? { engine: { worklets: engine.worklets } } : {}), ...(inputs?.camera ? { camera: "host" } : {}), ...(inputs?.tracking ? { tracking: inputs.tracking.kind } : {}), version: "1", device: { platform: "web", brand: "Browser", model: "Web", system: "Web" },
    insets: { top: 0, left: 0, bottom: 0, right: 0 },
  };
  const setup = "window.__igLaunch=" + JSON.stringify(launch).replaceAll("<", "\\u003c") + ";" +
    "(()=>{const bytes=" + hostBytes + ";const port=window.impoGameHost={postMessage:v=>parent.postMessage(v,'*')};" +
    "addEventListener('message',e=>{if(e.source===parent&&(typeof e.data==='string'||bytes(e.data)))port.onmessage?.(e)});" +
    "addEventListener('error',()=>port.postMessage(JSON.stringify({t:'error'})));})();";
  const modules = [...game.sources].map(([file, source]) => file.endsWith(".json")
    ? script("__igDefineJson(" + JSON.stringify(file) + "," + JSON.stringify(source) + ");")
    : script("__igDefine(" + JSON.stringify(file) + ",function(require,module,exports,__filename,__dirname){\n" + source + "\n});"));
  const inner = head("'none'") + '<canvas id="screen"></canvas>' + script(setup) + script(runtime) + (engine ? script(engine.script) : "") + (inputs?.tracking ? script(inputs.tracking.script) : "") + modules.join("") + script("__igBoot();") + "</body></html>";
  const relay = "const bytes=" + hostBytes + ";addEventListener('message',e=>{const game=document.querySelector('iframe')?.contentWindow;" +
    "if(e.source===parent&&game){const message=bytes(e.data);if(message)return game.postMessage(message[0],'*',message[1]);}" +
    "if(typeof e.data!=='string'||!game)return;" +
    "if(e.source===parent)game.postMessage(e.data,'*');else if(e.source===game&&(e.data.length<=65536||e.data.length<=" + storeMessageLimit + "&&e.data.startsWith('" + storeMessageStart + "')||e.data.length<=" + modelMessageLimit + "&&e.data.startsWith('" + modelMessageStart + "')))parent.postMessage(e.data,'*')});";
  return head("about:") + script(relay) + '<iframe title="' + escapeAttr(title) + '" allow="' + gamePermissions +
    '" sandbox="allow-scripts" credentialless referrerpolicy="no-referrer" srcdoc="' + escapeAttr(inner) + '"></iframe></body></html>';
}

export function roomCommand(input: unknown, game: string) {
  const args = record(input);
  if (!args || Object.keys(args).some(key => !["action", "revision", "cursor", "data"].includes(key))) return;
  const { action, revision, cursor, data = [] } = args;
  if (typeof action !== "string" || typeof revision !== "number" || !Number.isSafeInteger(revision) || revision < 0 ||
      typeof cursor !== "number" || !Number.isSafeInteger(cursor) || cursor < 0 ||
      !Array.isArray(data) || data.length > 256 || !data.every(x => Number.isInteger(x) && x >= 0 && x <= 4095)) return;
  if (game !== "five" && game !== "sketch") return;
  switch (action) {
    case "place": if (game !== "five" || data.length !== 1 || data[0] >= 121) return; break;
    case "guess": if (game !== "sketch" || data.length !== 1 || data[0] >= 4) return; break;
    case "stroke": if (game !== "sketch" || data.length < 4 || data.length % 2) return; break;
    case "undo": case "finish": if (game !== "sketch" || data.length) return; break;
    case "join": case "watch": case "restart": if (data.length) return; break;
    default: return;
  }
  return { action, revision, cursor, data };
}

export function finishScore(input: unknown) {
  const fields = record(input);
  if (!fields || Object.keys(fields).length !== 1) return;
  const score = fields.score;
  if (typeof score === "number" && Number.isInteger(score) && score >= 0 && score <= 999_999_999) return score;
}

export const serviceUnavailable = "Service unavailable for this game";

export interface HostedGame {
  id: string;
  runtime?: GameRuntime;
  system: boolean;
  room: boolean;
  group: boolean;
}

export type HostCall =
  | { action: "finish"; score: number | undefined }
  | { action: "groupTurn"; command: NonNullable<ReturnType<typeof roomCommand>> }
  | { action: "retry" }
  | { action: "agentSession" }
  | { action: "unavailable" };

export function hostCall(name: unknown, params: unknown, game: HostedGame): HostCall {
  if (name === "plugin:finish" && !game.room) return { action: "finish", score: finishScore(params) };
  if (name === "plugin:groupTurn" && (game.runtime ?? 1) === 1 && game.system && game.room && game.group) {
    const command = roomCommand(params, game.id);
    return command ? { action: "groupTurn", command } : { action: "retry" };
  }
  if (name === "plugin:agentSession" && (game.runtime ?? 1) === 1 && game.system && !game.room) return { action: "agentSession" };
  return { action: "unavailable" };
}

export async function agentSession(game: string, post: (body: { version: 1; game: string; source?: string }) => Promise<unknown>, source?: string): Promise<Record<string, unknown>> {
  try {
    return record(await post({ version: 1, game, ...(source ? { source } : {}) })) ?? { status: "unavailable" };
  } catch {
    return { status: "unavailable" };
  }
}

let browserDevice: string | undefined;
export function gameDevice() {
  if (!browserDevice) {
    const id = crypto.randomUUID();
    try {
      const kept = localStorage.getItem("impo:mini-game-device");
      if (kept && /^[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$/.test(kept)) browserDevice = kept;
      else {
        localStorage.setItem("impo:mini-game-device", id);
        browserDevice = id;
      }
    } catch { browserDevice = id; }
  }
  return browserDevice;
}
