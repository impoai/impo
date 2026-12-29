import test from "node:test";
import assert from "node:assert/strict";
import { ImageCodeScanner } from "../src/image-code-scanner.ts";

const blob = (name: string) => new Blob([name], { type: "image/png" });
const settle = async () => { for (let i = 0; i < 50; i++) await new Promise((resolve) => setTimeout(resolve, 0)); };

function scanner(payloads: Record<string, string[]>, enabled = true) {
  const read: string[] = [];
  const instance = new ImageCodeScanner(async (image) => {
    const name = await image.text();
    read.push(name);
    return payloads[name] ?? [];
  }, async () => {}, () => enabled);
  return { instance, read };
}

test("each image is read once, one at a time, and keeps its result per file", async () => {
  const { instance, read } = scanner({ url: ["https://example.com/menu?table=4"] });
  let heard = 0;
  const stop = instance.subscribe(() => heard++);
  instance.scan("file-1", "preview-1", blob("url"));
  instance.scan("file-1", "preview-1", blob("url"));
  await settle();
  instance.scan("file-1", "original-1", blob("url"));
  await settle();
  stop();
  assert.deepEqual(read, ["url"]);
  assert.deepEqual(instance.action("file-1"), { kind: "link", url: "https://example.com/menu?table=4" });
  assert.equal(instance.action("file-2"), undefined);
  assert.equal(heard, 1);
});

test("a viewer scan goes before the background queue; an image without a code is not read again", async () => {
  const { instance, read } = scanner({ text: ["Table 4: order at the counter"], url: ["https://example.com"] });
  instance.scan("none", "none", blob("none"));
  instance.scan("text", "text", blob("text"));
  instance.scan("url", "url", blob("url"), true);
  await settle();
  assert.deepEqual(read, ["none", "url", "text"]);
  instance.scan("none", "none", blob("none"), true);
  await settle();
  assert.deepEqual(read, ["none", "url", "text"]);
  assert.equal(instance.action("none"), undefined);
  assert.deepEqual(instance.action("text"), { kind: "text", text: "Table 4: order at the counter" });
});

test("a browser without BarcodeDetector reads nothing", async () => {
  const { instance, read } = scanner({ url: ["https://example.com"] }, false);
  instance.scan("file-1", "preview-1", blob("url"));
  await settle();
  assert.deepEqual(read, []);
  assert.equal(instance.action("file-1"), undefined);
});
