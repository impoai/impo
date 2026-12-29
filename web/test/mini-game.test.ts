import assert from "node:assert/strict";
import { createHash } from "node:crypto";
import { readFileSync } from "node:fs";
import test from "node:test";
import { JSDOM } from "jsdom";
import { ImpoClient } from "../src/api/client";
import { agentSession, finishScore, hostCall, miniGameDocument, readGamePackage, readToymixGame, roomCommand } from "../src/mini-game";

const score = { game: "coast", kind: "score" } as const;

function payload(extra = "cover.png") {
  const files = [["game.json", "{}"], ["game.js", 'module.exports = "</script>";'], [extra, "abc"]] as const;
  const header = { id: score.game, format: 1, files: files.map(([path, body]) => ({ path, bytes: Buffer.byteLength(body) })) };
  const bytes = Buffer.from(JSON.stringify(header) + "\n" + files.map(([, body]) => body).join(""));
  return {
    link: { ...score, version: 1 },
    game: {
      id: score.game, version: 3, creator: "system", minRuntime: 1, genre: "arcade", minPlayers: 1, maxPlayers: 1,
      bytes: bytes.byteLength, sha256: createHash("sha256").update(bytes).digest("hex"),
      copy: { en: ["Coast", "Start on the beach."], es: ["Costa", "Empieza en la playa."] },
    },
    pack: bytes.toString("base64"),
  };
}

test("Toymix links ask for one game and verify its bytes without a chat message grant", async () => {
  const { game, pack } = payload();
  const bytes = Buffer.from(pack, "base64");
  const signal = new AbortController().signal;
  const paths: string[] = [];
  const answer = (value: unknown, app = "impo") => ({ version: 1, id: "coast", status: "available",
    card: { revision: 3, creator: "system", title: "Costa", hint: "", icon: null },
    open: { app, url: "https://toymix.app/play/coast", game: value }, cache: { fresh: 300, keep: 600 } });
  let details: unknown = answer(game);
  let raw = bytes;
  const api = new ImpoClient("person", async () => "fixture", async (url, init) => {
    const path = new URL(String(url)).pathname;
    paths.push(path);
    const headers = new Headers(init?.headers);
    assert.ok(headers.get("X-Toymix-SDK"));
    assert.equal(init?.method, "POST");
    if (!path.endsWith("/play")) {
      assert.equal(headers.get("Impo-Owner"), null);
      assert.equal(init?.body, '{"version":1,"id":"coast"}');
      return Response.json(details);
    }
    assert.equal(headers.get("Impo-Owner"), "circle");
    assert.equal(init?.body, '{"version":3}');
    assert.equal(headers.get("Accept"), "application/octet-stream");
    return new Response(new Uint8Array(raw), { headers: { "Content-Type": "application/octet-stream" } });
  }, "https://impo.ai/api/v1", "circle");
  const run = () => readToymixGame(api, "coast", signal, "es-ES");
  const result = await run();
  assert.ok(result !== "update");
  assert.equal(result.title, "Costa");
  assert.equal(result.assets["cover.png"], "data:image/png;base64,YWJj");
  assert.deepEqual(paths, ["/api/v1/mini-games/resolve", "/api/v1/mini-games/games/coast/play"]);
  for (const id of ["u-other", "five", "sketch", "../coast"]) await assert.rejects(readToymixGame(api, id, signal, "en"));
  assert.equal(paths.length, 2);
  for (const value of [{ version: 1, id: "coast", status: "unavailable", cache: { fresh: 60, keep: 0 } }, answer(game, "toymix"), answer(undefined),
    answer({ ...game, id: "other" }), answer({ ...game, maxPlayers: 2 }), answer({ ...game, creator: "user" })]) {
    details = value;
    await assert.rejects(run());
  }
  assert.equal(paths.filter(path => path.endsWith("/play")).length, 1);
  details = answer(game);
  for (const value of [bytes.subarray(1), Buffer.concat([bytes, bytes]), Buffer.alloc(bytes.length)]) {
    raw = value;
    await assert.rejects(run());
  }
});

test("only a verified, message-matched package can enter the game frame", async () => {
  const response = payload();
  const game = await readGamePackage(response, score, "es-ES");
  assert.ok(game !== "update");
  assert.equal(game.title, "Costa");
  assert.equal(game.assets["cover.png"], "data:image/png;base64,YWJj");
  const frame = miniGameDocument(game, "");
  assert.match(frame, /sandbox="allow-scripts"/);
  assert.doesNotMatch(frame, /allow-same-origin|allow-popups|allow-top-navigation|module\.exports = "&lt;\/script/);
  assert.ok(frame.includes("module.exports = &quot;&lt;\\/script&gt;&quot;"));
  for (const change of [{ creator: "user" }, { id: "different" }, { sha256: "0".repeat(64) }, { bytes: 8_388_609 }]) {
    await assert.rejects(readGamePackage({ ...response, game: { ...response.game, ...change } }, score, "en"));
  }
  await assert.rejects(readGamePackage(response, { ...score, kind: "replay" }, "en"));
  await assert.rejects(readGamePackage(payload("../cover.png"), score, "en"));
  await assert.rejects(readGamePackage(payload("GAME.js"), score, "en"));
  response.game.minRuntime = 2;
  assert.equal(await readGamePackage(response, score, "en"), "update");
});

test("the relay and the game both permit secure connections and assets without allowing remote scripts or game frames", async () => {
  const game = await readGamePackage(payload(), score, "en");
  assert.ok(game !== "update");
  const relay = new JSDOM(miniGameDocument(game, "")).window.document;
  const frame = relay.querySelector("iframe");
  assert.ok(frame);
  assert.equal(frame.getAttribute("sandbox"), "allow-scripts");
  assert.equal(frame.hasAttribute("credentialless"), true);
  assert.equal(frame.getAttribute("referrerpolicy"), "no-referrer");
  assert.match(frame.getAttribute("allow") ?? "", /camera 'none'; microphone 'none'; geolocation 'none'/);
  const inner = new JSDOM(frame.srcdoc).window.document;
  assert.equal(inner.querySelector("iframe"), null);
  for (const [doc, frames] of [[relay, "about:"], [inner, "'none'"]] as const) {
    const policy = doc.querySelector('meta[http-equiv="Content-Security-Policy"]')?.getAttribute("content");
    assert.ok(policy);
    const rules = policy.split("; ");
    for (const rule of ["default-src 'none'", "connect-src https: wss:", "img-src data: blob: https:",
      "media-src data: blob: https:", "font-src data: https:", "worker-src 'none'", "object-src 'none'",
      "form-action 'none'", "base-uri 'none'", "frame-src " + frames]) assert.ok(rules.includes(rule), rule);
    assert.deepEqual(rules.filter(rule => rule.startsWith("script-src ")), ["script-src 'nonce-" + doc.scripts[0].nonce + "'"]);
    assert.equal(doc.querySelector('meta[name="referrer"]')?.getAttribute("content"), "no-referrer");
  }
});

test("the shared runtime keeps browser networking and HTTPS images without adding native services", () => {
  const runtime = readFileSync(new URL("../../vendor/game-runtime/minigames/runtime.js", import.meta.url), "utf8");
  const { window } = new JSDOM("", { pretendToBeVisual: true, runScripts: "outside-only", url: "https://game.invalid/" });
  try {
    const { WebSocket, XMLHttpRequest } = window;
    Object.assign(window, {
      __igLaunch: { options: {} }, impoGameHost: { postMessage() {} },
      CanvasRenderingContext2D: class {}, fetch, Worker: class {}, RTCPeerConnection: class {}, WebTransport: class {},
    });
    window.eval(runtime);
    assert.equal(window.fetch, fetch);
    assert.equal(window.XMLHttpRequest, XMLHttpRequest);
    assert.equal(window.WebSocket, WebSocket);
    assert.equal(typeof window.WebSocket, "function");
    for (const name of ["Worker", "RTCPeerConnection", "WebTransport"]) assert.equal(window[name], undefined);
    assert.equal(window.navigator.sendBeacon, undefined);
    assert.throws(() => window.document.createElement("iframe"), /unavailable/);
    assert.throws(() => window.wx.request({}), /Unavailable/);
    assert.throws(() => window.wx.connectSocket({}), /Unavailable/);
    const image = window.wx.createImage();
    image.src = "https://cdn.example.com/star.png?size=16";
    assert.equal(image.src, "https://cdn.example.com/star.png?size=16");
    image.src = "art/star.png";
    assert.equal(image.src, "https://game.invalid/pack/art/star.png");
    for (const src of ["http://example.com/a", "//example.com/b", "file:///game.png"]) {
      image.src = src;
      assert.equal(image.src, "about:blank");
    }
  } finally {
    window.close();
  }
});

test("the game cannot provide identity, room, text or a fabricated action to its host", () => {
  assert.equal(finishScore({ score: 0 }), 0);
  for (const input of [{ score: true }, { score: -1 }, { score: 1, text: "hi" }, { score: 1_000_000_000 }]) {
    assert.equal(finishScore(input), undefined);
  }
  const move = { action: "place", revision: 1, cursor: 4, data: [120] };
  assert.deepEqual(roomCommand(move, "five"), move);
  assert.equal(roomCommand(move, "sketch"), undefined);
  assert.equal(roomCommand({ ...move, data: [121] }, "five"), undefined);
  for (const extra of [{ device: "other" }, { source: "other" }, { action: "leave" }, { session: "other" }]) {
    assert.equal(roomCommand({ ...move, ...extra }, "five"), undefined);
  }
  const stroke = { ...move, action: "stroke", data: [0, 0, 4095, 4095] };
  assert.deepEqual(roomCommand(stroke, "sketch"), stroke);
  assert.equal(roomCommand({ ...stroke, data: [0, 0, 1] }, "sketch"), undefined);
});

test("host bridge v1 answers each action only for the games and spaces the contract names", () => {
  const solo = { id: "xiangqi", system: true, room: false, group: true };
  const own = { ...solo, group: false };
  const five = { id: "five", system: true, room: true, group: true };
  const move = { action: "place", revision: 1, cursor: 4, data: [120] };
  assert.deepEqual(hostCall("plugin:finish", { score: 7 }, solo), { action: "finish", score: 7 });
  assert.deepEqual(hostCall("plugin:finish", { score: -1 }, own), { action: "finish", score: undefined });
  assert.deepEqual(hostCall("plugin:finish", { score: 7 }, five), { action: "unavailable" });
  assert.deepEqual(hostCall("plugin:groupTurn", move, five), { action: "groupTurn", command: move });
  assert.deepEqual(hostCall("plugin:groupTurn", { ...move, data: [121] }, five), { action: "retry" });
  assert.deepEqual(hostCall("plugin:groupTurn", move, { ...five, group: false }), { action: "unavailable" });
  assert.deepEqual(hostCall("plugin:groupTurn", move, solo), { action: "unavailable" });
  assert.deepEqual(hostCall("plugin:agentSession", {}, solo), { action: "agentSession" });
  assert.deepEqual(hostCall("plugin:agentSession", { game: "chess" }, own), { action: "agentSession" });
  assert.deepEqual(hostCall("plugin:agentSession", {}, five), { action: "unavailable" });
  assert.deepEqual(hostCall("plugin:agentSession", {}, { ...solo, system: false }), { action: "unavailable" });
  for (const name of ["plugin:share", "finish", "plugin:login", 7]) assert.deepEqual(hostCall(name, {}, solo), { action: "unavailable" });
});

test("agentSession asks for the running game and passes only a JSON object through", async () => {
  const ticket = { status: "ok", ticket: "t1.x.y", api: "https://api.impo.ai/api/v1/mini-games/tables", expiresAt: 1, agent: { maker: "DeepSeek", model: "Flash" } };
  const asked: unknown[] = [];
  assert.deepEqual(await agentSession("xiangqi", async (body) => { asked.push(body); return ticket; }), ticket);
  assert.deepEqual(asked, [{ version: 1, game: "xiangqi" }]);
  const source = "619d7ff2-0f26-4cfe-906f-69fd71b32607";
  assert.deepEqual(await agentSession("xiangqi", async (body) => { asked.push(body); return ticket; }, source), ticket);
  assert.deepEqual(asked[1], { version: 1, game: "xiangqi", source });
  assert.deepEqual(await agentSession("xiangqi", async () => { throw new Error("403"); }), { status: "unavailable" });
  for (const body of [null, "ok", [ticket]]) assert.deepEqual(await agentSession("xiangqi", async () => body), { status: "unavailable" });
});

test("the shared player creates and replaces accessible controls while game code stays restricted", () => {
  const runtime = readFileSync(new URL("../../vendor/game-runtime/minigames/runtime.js", import.meta.url), "utf8");
  const { window } = new JSDOM("", { pretendToBeVisual: true, runScripts: "outside-only", url: "https://game.invalid/" });
  try {
    Object.assign(window, { __igLaunch: { options: {} }, impoGameHost: { postMessage() {} }, CanvasRenderingContext2D: class {}, fetch });
    window.eval(runtime);
    let taps = 0;
    const menu = { label: "Menu", x: 4, y: 8, width: 44, height: 44, run() { taps++; } };
    window.__igDefine("game.js", () => window.wx.setPlayerControls([menu]));
    window.__igBoot();
    const button = window.document.querySelector("button")!;
    assert.equal(button.getAttribute("aria-label"), "Menu");
    button.click();
    assert.equal(taps, 1);
    button.focus();
    window.wx.setPlayerControls([menu]);
    assert.equal(button.isConnected, false);
    assert.equal(window.document.activeElement, window.document.querySelector("button"));
    window.wx.setPlayerControls([]);
    assert.equal(window.document.querySelector("button"), null);
    assert.throws(() => window.document.createElement("button"), /unavailable/);
    assert.throws(() => window.document.createElement("iframe"), /unavailable/);
  } finally {
    window.close();
  }
});

test("the shared game runtime owns text input, commits IME composition once and dismisses without sending", async () => {
  const runtime = readFileSync(new URL("../../vendor/game-runtime/minigames/runtime.js", import.meta.url), "utf8");
  const { window } = new JSDOM("", { pretendToBeVisual: true, runScripts: "outside-only", url: "https://game.invalid/" });
  const port = { postMessage() {}, onmessage: (_event: { data: string }) => {} };
  try {
    Object.assign(window, {
      __igLaunch: { options: {}, insets: { top: 0, bottom: 0, left: 0, right: 0 } }, impoGameHost: port,
      CanvasRenderingContext2D: class {}, fetch,
    });
    window.eval(runtime);
    window.__igDefine("game.js", () => {});
    window.__igBoot();
    const wx = window.wx, lines: string[] = [];
    assert.equal(wx.canIUse("showKeyboard"), true);
    assert.throws(() => window.document.createElement("input"), /unavailable/);
    wx.onKeyboardInput(({ value }: { value: string }) => lines.push("input " + value));
    wx.onKeyboardConfirm(({ value }: { value: string }) => lines.push("confirm " + value));
    wx.onKeyboardComplete(({ value }: { value: string }) => lines.push("complete " + value));
    wx.onKeyDown(() => lines.push("game key"));
    wx.onTouchStart(() => lines.push("game tap"));
    await wx.showKeyboard({ defaultValue: "我", maxLength: 5 });
    const field = window.document.querySelector("input")!;
    assert.equal(field.value, "我");
    assert.equal(window.document.activeElement, field);
    field.dispatchEvent(new window.CompositionEvent("compositionstart"));
    field.value = "我shi";
    field.dispatchEvent(new window.Event("input"));
    field.dispatchEvent(new window.KeyboardEvent("keydown", { key: "Enter", bubbles: true }));
    assert.deepEqual(lines, []);
    field.value = "我是";
    field.dispatchEvent(new window.CompositionEvent("compositionend"));
    field.dispatchEvent(new window.Event("input"));
    assert.deepEqual(lines, ["input 我是"]);
    await wx.updateKeyboard({ value: "我是预言家！" });
    assert.equal(field.value, "我是预言家");
    field.dispatchEvent(new window.KeyboardEvent("keydown", { key: "Enter", bubbles: true }));
    assert.deepEqual(lines, ["input 我是", "confirm 我是预言家", "complete 我是预言家"]);
    assert.equal(field.isConnected, false);
    await wx.hideKeyboard();
    await wx.showKeyboard({ defaultValue: "保留" });
    port.onmessage({ data: JSON.stringify({ t: "pause" }) });
    assert.equal(lines.at(-1), "complete 保留");
    assert.equal(window.document.querySelector("input"), null);
    await assert.rejects(wx.showKeyboard());
    port.onmessage({ data: JSON.stringify({ t: "resume" }) });
    await wx.showKeyboard({ defaultValue: "speak", confirmHold: true });
    window.document.querySelector("input")!.dispatchEvent(new window.KeyboardEvent("keydown", { key: "Enter" }));
    assert.equal(lines.at(-1), "confirm speak");
    await wx.hideKeyboard();
    assert.equal(lines.at(-1), "complete speak");
    assert.equal(lines.length, 6);
  } finally {
    window.close();
  }
});
