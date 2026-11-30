import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { widgetFromBlock, resolveValue } from "../src/api/generated-ui.ts";
import { gameDocument } from "../src/generated-ui-sandbox.ts";
const fixture = () =>
  JSON.parse(
    readFileSync(
      new URL("../../contracts/fixtures/generated-ui-v1.json", import.meta.url),
      "utf8",
    ),
  );
const block = (output: unknown = fixture()) =>
  widgetFromBlock(JSON.stringify(output));
const edit = (mutate: (messages: any[]) => void) => {
  const output = fixture(),
    messages = output.document.split("\n").map(JSON.parse);
  mutate(messages);
  output.document = messages.map(JSON.stringify).join("\n");
  return output;
};

test("the native fixture passes Web admission and bindings reference scalar data", () => {
  const card = block()!;
  assert.equal(card.surface?.components.size, 6);
  assert.equal(card.surface!.components.get("game")?.component, "ImpoHTML");
  assert.equal(resolveValue({ path: "/city" }, { city: "Osaka" }), "Osaka");
});

test("a widget block parses once and the same JSON gives the same widget", () => {
  const json = JSON.stringify(fixture());
  assert.ok(widgetFromBlock(json)?.surface);
  assert.equal(
    widgetFromBlock(json),
    widgetFromBlock(json),
    "Streaming prose does not reparse or reset the widget",
  );
});

test("unreadable blocks render nothing", () => {
  for (const output of [
    { ...fixture(), catalog: "future" },
    { ...fixture(), schemaVersion: 2 },
    { ...fixture(), document: "{" },
    { ...fixture(), kind: "generated_ui" },
    { ...fixture(), document: "x".repeat(192001) },
    edit((m) => {
      m[0].createSurface.surfaceId = "foreign";
    }),
  ])
    assert.equal(block(output), undefined);
  assert.equal(widgetFromBlock("{not json"), undefined);
});

test("browser parser rejects cycles, shared nodes, unsupported components and executable actions", () => {
  for (const mutate of [
    (m: any[]) => {
      m[2].updateComponents.components[0].children.push("root");
    },
    (m: any[]) => {
      m[2].updateComponents.components[0].children.push("city");
    },
    (m: any[]) => {
      m[2].updateComponents.components[1].component = "Web";
    },
    (m: any[]) => {
      m[2].updateComponents.components[2].value = { path: "/constructor" };
    },
    (m: any[]) => {
      m[2].updateComponents.components[3].action = {
        functionCall: { name: "fetch" },
      };
    },
    (m: any[]) => {
      m[2].updateComponents.components[1].onClick = "alert(1)";
    },
  ])
    assert.equal(block(edit(mutate)), undefined);
});

test("game HTML is escaped into the inner opaque frame with restrictive policies", () => {
  const document = gameDocument(
    '</iframe><script>window.attack=1</script><button onclick="x()">Play</button>',
    "dark",
  );
  assert.equal((document.match(/<iframe\b/g) ?? []).length, 1);
  assert.equal(document.includes("<script>window.attack"), false);
  assert.match(document, /sandbox="allow-scripts"/);
  assert.doesNotMatch(
    document,
    /allow-same-origin|allow-top-navigation|allow-popups/,
  );
  assert.match(document, /frame-src about:/);
  assert.match(document, /connect-src 'none'/);
  assert.match(document, /form-action 'none'/);
});
