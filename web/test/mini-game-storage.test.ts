import assert from "node:assert/strict";
import test from "node:test";
import { miniGameDocument, type GamePackage } from "../src/mini-game";
import { deleteGameStorage, GameStorage } from "../src/mini-game-storage";

const game: GamePackage = {
  id: "cat-bay", minRuntime: 7, camera: false, sha256: "0".repeat(64), title: "Cat Bay", language: "en", hint: "Roll the dice.",
  players: 1, sources: new Map(), assets: {}, runtime: 1, packAssets: {},
};

test("saved values reach a solo game inside the sandbox only", () => {
  const saves = { turn: "7", note: JSON.stringify("</script>") };
  const html = miniGameDocument(game, "", saves);
  assert(html.includes("&quot;turn&quot;:&quot;7&quot;"));
  assert(html.includes("\\u003c/script"));
  assert(!miniGameDocument({ ...game, players: 2 }, "", saves).includes("&quot;turn&quot;"));
  assert(!miniGameDocument(game, "").includes("&quot;turn&quot;"));
});

test("without IndexedDB earlier saves stay readable and a new save reports its failure", async (t) => {
  const previous = Object.getOwnPropertyDescriptor(globalThis, "localStorage");
  const store = Object.create(null);
  Object.defineProperties(store, {
    getItem: { value: (key: string) => store[key] ?? null },
    setItem: { value: (key: string, value: string) => { store[key] = value; } },
    removeItem: { value: (key: string) => { delete store[key]; } },
  });
  Object.defineProperty(globalThis, "localStorage", { configurable: true, value: store });
  t.after(() => {
    if (previous) Object.defineProperty(globalThis, "localStorage", previous);
    else Reflect.deleteProperty(globalThis, "localStorage");
  });
  const load = (scope: string, id = game.id) => new GameStorage(scope, id).load();
  store["impo:game:ada:cat-bay"] = '{"turn":"7","__proto__":"true","bad":1}';
  store["impo:game:ada~home:cat-bay"] = '{"turn":"8"}';
  store["impo:game:ada2:cat-bay"] = '{"turn":"9"}';
  const saves = await load("ada");
  assert.equal(saves.turn, "7");
  assert.equal(saves.__proto__, "true");
  assert.equal(saves.bad, undefined);
  assert.equal((await load("ada~home")).turn, "8");
  assert.deepEqual(Object.keys(await load("ada", "lantern")), []);
  const storage = new GameStorage("ada", game.id);
  await storage.load();
  assert.equal(await storage.change({ op: "set", key: "turn", value: "10" }), false);
  assert.equal((await load("ada")).turn, "7");
  await deleteGameStorage("ada");
  assert.deepEqual(Object.keys(await load("ada")), []);
  assert.deepEqual(Object.keys(await load("ada~home")), []);
  assert.equal((await load("ada2")).turn, "9");
  store["impo:game:ada2:cat-bay"] = "broken";
  assert.deepEqual(Object.keys(await load("ada2")), []);
});
