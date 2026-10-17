import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import {
  generatedUICards,
  uiActionMessage,
  resolveValue,
} from "../src/api/generated-ui.ts";
import { StreamReducer } from "../src/api/stream.ts";
import { gameDocument } from "../src/generated-ui-sandbox.ts";
const fixture = () =>
  JSON.parse(
    readFileSync(
      new URL("../../contracts/fixtures/generated-ui-v1.json", import.meta.url),
      "utf8",
    ),
  );
const part = (output = fixture()) => ({
  type: "dynamic-tool",
  toolName: "impo_publish_ui",
  toolCallId: "call",
  state: "output-available",
  output,
});
const edit = (mutate: (messages: any[]) => void) => {
  const output = fixture(),
    messages = output.document.split("\n").map(JSON.parse);
  mutate(messages);
  output.document = messages.map(JSON.stringify).join("\n");
  return output;
};

test("the native fixture renders on Web and actions resolve edited user data", () => {
  const [card] = generatedUICards([part()]);
  assert.equal(card.surface?.components.size, 6);
  assert.equal(card.surface.components.get("game")?.component, "ImpoHTML");
  assert.equal(
    uiActionMessage(card, "go", { city: "Paris" }),
    'Interactive demo: Plan this trip\nForm values (user data): {"city":"Paris"}',
  );
  assert.equal(resolveValue({ path: "/city" }, { city: "Osaka" }), "Osaka");
  assert.throws(() => uiActionMessage(card, "city", { city: "Paris" }));
  assert.throws(() => uiActionMessage(card, "go", { city: "城".repeat(4000) }));
});

test("cards appear on the completed tool output before the reply finishes, without replay duplicates", () => {
  const reducer = new StreamReducer();
  for (const event of [
    { type: "start", messageId: "answer" },
    {
      type: "tool-input-available",
      toolCallId: "call",
      toolName: "impo_publish_ui",
      input: {},
    },
  ])
    reducer.apply(JSON.stringify(event));
  assert.deepEqual(generatedUICards(reducer.state.parts), []);
  reducer.apply(
    JSON.stringify({
      type: "tool-output-available",
      toolCallId: "call",
      output: fixture(),
    }),
  );
  assert.ok(generatedUICards(reducer.state.parts)[0].surface);
  assert.equal(reducer.state.finished, false);
  assert.equal(generatedUICards([...reducer.state.parts, part()]).length, 1);
  const card = generatedUICards(reducer.state.parts)[0];
  assert.equal(
    generatedUICards(reducer.state.parts)[0],
    card,
    "Streaming prose does not reparse or reset the card",
  );
});

test("unknown catalogs and malformed documents keep a readable fallback", () => {
  for (const output of [
    { ...fixture(), catalog: "future" },
    { ...fixture(), schemaVersion: 2 },
    { ...fixture(), document: "{" },
    edit((m) => {
      m[0].createSurface.surfaceId = "foreign";
    }),
  ]) {
    const [card] = generatedUICards([part(output)]);
    assert.equal(card.summary, fixture().summary);
    assert.equal(card.surface, undefined);
  }
  assert.deepEqual(
    generatedUICards([{ ...part(), state: "output-error" }]),
    [],
  );
  assert.deepEqual(
    generatedUICards([part({ ...fixture(), document: "x".repeat(192001) })]),
    [],
  );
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
    assert.equal(generatedUICards([part(edit(mutate))])[0].surface, undefined);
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
