import assert from "node:assert/strict";
import { createHash } from "node:crypto";
import test from "node:test";
import { JSDOM } from "jsdom";
import { hostCall, miniGameDocument, readGamePackage } from "../src/mini-game";
import { ImpoClient } from "../src/api/client";
import { hostRuntime, hostVersion } from "../src/mini-game-host";
import { type GameRuntime, packageAssets, runtimeVersion, sdkVersions } from "../../vendor/game-runtime/web/mini-game-runtime";
import { validPackAsset } from "../../vendor/game-runtime/web/mini-game-asset";

const expected = { game: "sample", kind: "score" } as const;
function files(runtime: 4 | 5 | 6 | 7, size = 3): Record<string, Buffer> {
  return {
    "game.js": Buffer.from("{}"), "godot.js": Buffer.from("{}"), "toyNext/math.js": Buffer.from("{}"), "toyNext/resources.js": Buffer.from("{}"),
    "assets/model.bin": Buffer.alloc(size),
    "game.json": Buffer.from(JSON.stringify({ requiresSDK: sdkVersions[runtime], sdkModules: ["math", "resources"], assets: [{ path: "assets/model.bin", bytes: size, type: "application/octet-stream" }] })),
  };
}
function payload(runtime: number, entries: Record<string, Buffer>) {
  const header = Buffer.from(JSON.stringify({ format: 1, id: "sample", files: Object.entries(entries).map(([path, bytes]) => ({ path, bytes: bytes.length })) }) + "\n");
  const bytes = Buffer.concat([header, ...Object.values(entries)]);
  return {
    link: { ...expected, version: 1 },
    game: { id: "sample", creator: "system", version: 1, minRuntime: runtime, genre: "arcade", minPlayers: 1, maxPlayers: 1,
      bytes: bytes.length, sha256: createHash("sha256").update(bytes).digest("hex"), copy: { en: ["Sample", "Tap to play."] } },
    pack: bytes.toString("base64"),
  };
}

test("each opt-in profile retains the exact game's SDK and the opaque Web/Desktop sandbox", async () => {
  for (const runtime of [4, 5, 6, 7] as const) {
    const response = payload(runtime, files(runtime));
    assert.equal(await readGamePackage(response, expected, "en"), "update");
    const game = await readGamePackage(response, expected, "en", 7);
    assert.ok(game !== "update");
    assert.equal(game.runtime, runtime);
    assert.deepEqual(game.packAssets["assets/model.bin"], { bytes: 3, type: "application/octet-stream" });
    const outer = new JSDOM(miniGameDocument(game, "")).window.document;
    const frame = outer.querySelector("iframe")!;
    assert.equal(frame.getAttribute("sandbox"), "allow-scripts");
    const inner = new JSDOM(frame.srcdoc).window.document;
    assert.ok(inner.scripts[0].text.includes('"sdkVersion":"' + sdkVersions[runtime] + '"'));
    assert.ok(inner.scripts[0].text.includes('"packRuntime":' + runtime));
    assert.equal(frame.getAttribute("allow")?.includes("microphone 'none'"), true);
  }
  assert.equal(await readGamePackage(payload(8, files(7)), expected, "en", 7), "update");
});

test("the shared Web package validator rejects unknown runtime numbers before matching an absent SDK", () => {
  const sources = new Map([
    ["game.json", JSON.stringify({ sdkModules: ["math"], assets: [] })],
    ["godot.js", "{}"], ["toyNext/math.js", "{}"],
  ]);
  for (const value of [0, -1, 4.5, 8, NaN, Infinity]) {
    assert.throws(() => packageAssets(value as GameRuntime, sources, new Map()), /Invalid game package/);
  }
});

test("larger resource packs do not raise the legacy budget", async () => {
  const entries = files(4, 9 * 1024 * 1024);
  const game = await readGamePackage(payload(4, entries), expected, "en", 4);
  assert.ok(game !== "update");
  assert.equal(game.packAssets["assets/model.bin"].bytes, 9 * 1024 * 1024);
  for (const runtime of [1, 2, 3]) await assert.rejects(readGamePackage(payload(runtime, entries), expected, "en", 7));
});

test("manifest versions, resource tables, source budgets and module directories fail closed", async () => {
  const original = files(4);
  for (const path of ["toy12/math.js", "toyNext/extra.js", "lobby.js", "table-client.js", "assets/unlisted.bin", "assets/../escape.bin", "ASSETS/model.bin"]) {
    await assert.rejects(readGamePackage(payload(4, { ...original, [path]: Buffer.from("x") }), expected, "en", 4));
  }
  const changes: Record<string, Buffer>[] = [
    { "game.js": Buffer.alloc(1024 * 1024 + 1) },
    { "game.json": Buffer.from(original["game.json"].toString().replace('"bytes":3', '"bytes":true')) },
    { "game.json": Buffer.from(original["game.json"].toString().replace("1.3", "1.4")) },
    { "game.json": Buffer.from(original["game.json"].toString().replace('["math","resources"]', '["resources","math"]')) },
  ];
  for (const change of changes) await assert.rejects(readGamePackage(payload(4, { ...original, ...change }), expected, "en", 4));
});

test("new resources are checked before the browser decodes them", () => {
  const png = Buffer.from("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=", "base64");
  assert.equal(validPackAsset("assets/a.png", png), true);
  assert.equal(validPackAsset("assets/a.png", png.subarray(0, png.length - 1)), false);
  const bomb = Buffer.from(png); bomb.writeUInt32BE(0x7fffffff, 16);
  assert.equal(validPackAsset("assets/a.png", bomb), false);
  for (const ext of ["png", "jpg", "webp", "wav", "mp3"]) assert.equal(validPackAsset("assets/a." + ext, Buffer.from("bad")), false);
  assert.equal(validPackAsset("assets/a.bin", Buffer.from("glTFbad")), false);
});

test("SDK hosts keep finish while denying agent and room privileges", () => {
  for (const runtime of [2, 3, 4, 5, 6, 7] as const) {
    const game = { id: "sample", system: true, room: false, group: true, runtime };
    assert.equal(hostCall("plugin:agentSession", {}, game).action, "unavailable");
    assert.equal(hostCall("plugin:groupTurn", {}, { ...game, room: true }).action, "unavailable");
    assert.deepEqual(hostCall("plugin:finish", { score: 0 }, game), { action: "finish", score: 0 });
  }
});

function linkedBudgetFiles(bytes = 8 * 1024 * 1024, entries = 256) {
  const result = files(4);
  const padding: string[] = [];
  while (Object.keys(result).length < entries) {
    const path = "support/f" + padding.length + (padding.length % 2 ? ".js" : ".json");
    result[path] = Buffer.from("{}");
    padding.push(path);
  }
  let remaining = bytes - Object.entries(result).filter(([path]) => /\.(?:js|json)$/.test(path)).reduce((sum, [, value]) => sum + value.length, 0);
  for (const path of padding) {
    if (remaining <= 0) break;
    const old = result[path];
    const count = Math.min(1024 * 1024 - old.length, remaining);
    result[path] = Buffer.concat([old, Buffer.alloc(count, 32)]);
    remaining -= count;
  }
  assert.equal(remaining, 0);
  return result;
}

test("linked JS/JSON gets eight MiB and the full 256-entry file table", async () => {
  const entries = linkedBudgetFiles();
  const code = Object.entries(entries).filter(([path]) => /\.(?:js|json)$/.test(path));
  assert.equal(Object.keys(entries).length, 256);
  assert.ok(code.length > 96);
  assert.equal(code.reduce((sum, [, bytes]) => sum + bytes.length, 0), 8 * 1024 * 1024);
  const game = await readGamePackage(payload(4, entries), expected, "en", 4);
  assert.ok(game !== "update");
  assert.equal(game.sources.size, code.length);
  assert.equal(Object.keys(packageAssets(4, game.sources, new Map([["assets/model.bin", entries["assets/model.bin"]]]))).length, 1);
  for (const invalid of [linkedBudgetFiles(8 * 1024 * 1024 + 1), linkedBudgetFiles(8 * 1024 * 1024, 257)]) {
    await assert.rejects(readGamePackage(payload(4, invalid), expected, "en", 4));
  }
  const tooMuch = linkedBudgetFiles(8 * 1024 * 1024 + 1);
  const sources = new Map(Object.entries(tooMuch).filter(([path]) => /\.(?:js|json)$/.test(path)).map(([path, value]) => [path, value.toString()]));
  assert.throws(() => packageAssets(4, sources, new Map([["assets/model.bin", tooMuch["assets/model.bin"]]])));
});

test("Impo requests the bundled Toymix player for link cards and packs and keeps each execution profile", async () => {
  const seen: Array<string | null> = [];
  const client = new ImpoClient("member", async () => "sample", async (_url, request) => {
    seen.push(new Headers(request?.headers).get("X-Toymix-SDK"));
    const response = payload(7, files(7));
    return Response.json({ ...response, game: { ...response.game, minRuntime: 8, packRuntime: 7 } });
  });
  assert.equal(runtimeVersion(8), "2.1");
  assert.equal(hostVersion, "2.6");
  await client.mutate("/mini-games/resolve", { version: 1, id: "sample" });
  for (const path of ["/mini-games/message-pack", "/mini-games/moment-pack"]) {
    const response = await client.mutate(path, {});
    const game = await readGamePackage(response, expected, "en", hostRuntime);
    assert.ok(game !== "update");
    assert.equal(game.runtime, 7);
    assert.equal(await readGamePackage(response, expected, "en", 7), "update");
  }
  await client.mutate("/mini-games/share", {});
  await client.get("/profile");
  assert.deepEqual(seen, ["2.6", "2.6", "2.6", null, null]);
  const old = payload(4, files(4));
  const shared = { ...old, game: { ...old.game, minRuntime: 7, packRuntime: 4 } };
  const loaded = await readGamePackage(shared, expected, "en", hostRuntime);
  assert.ok(loaded !== "update");
  assert.equal(loaded.runtime, 4);
  const speech = { ...shared, game: { ...shared.game, minRuntime: 9 } };
  assert.notEqual(await readGamePackage(speech, expected, "en", hostRuntime), "update");
  assert.equal(await readGamePackage(speech, expected, "en", 8), "update");
  assert.equal(await readGamePackage({ ...shared, game: { ...shared.game, minRuntime: 12 }, updateRequired: true, pack: undefined }, expected, "en", hostRuntime), "update");
});

test("a Godot pack needs host 2.3, holds one project, and is the only one that may compile WebAssembly", async () => {
  const project = Buffer.from("GDPC-scene");
  const godot = (entries: Record<string, Buffer> = {}) => payload(10, {
    "game.js": Buffer.from("'use strict';"), "assets/game.bin": project,
    "game.json": Buffer.from(JSON.stringify({ requiresSDK: "2.3", requiresGodot: "4.6", assets: [{ path: "assets/game.bin", bytes: project.length, type: "application/octet-stream" }] })),
    ...entries,
  });
  assert.equal(await readGamePackage(godot(), expected, "en", 9), "update");
  const game = await readGamePackage(godot(), expected, "en", hostRuntime);
  assert.ok(game !== "update");
  assert.throws(() => miniGameDocument(game, ""));
  const html = miniGameDocument(game, "", undefined, { script: "const Engine = 1;", worklets: {}, wasm: new ArrayBuffer(1) });
  assert.match(html, /'wasm-unsafe-eval' blob:;/);
  await assert.rejects(readGamePackage(godot({ "play.js": Buffer.from("1") }), expected, "en", hostRuntime));
  await assert.rejects(readGamePackage(godot({ "assets/game.bin": Buffer.from("none-scene") }), expected, "en", hostRuntime));
  const plain = await readGamePackage(payload(7, files(7)), expected, "en", hostRuntime);
  assert.ok(plain !== "update");
  assert.doesNotMatch(miniGameDocument(plain, ""), /wasm-unsafe-eval|blob:'/);
});
