import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { setTimeout } from "node:timers/promises";
import { createRuntime } from "@impoai/agenui-web";
import { nativeComponentNames } from "../../contracts/generated-ui/catalog";
import { nativeTheme, nativeTokens } from "../../contracts/generated-ui/appearance";
import {
  coreActionMessage,
  coreDocument,
  widgetFromBlock,
} from "../src/api/generated-ui.ts";
import {
  openGeneratedSession,
  layoutNumber,
  buttonLabel,
  type Nodes,
} from "../src/generated-ui-session.ts";

const fixture = JSON.parse(
  readFileSync(
    new URL("../../contracts/fixtures/generated-ui-v1.json", import.meta.url),
    "utf8",
  ),
);
const card = (output: unknown = fixture) =>
  widgetFromBlock(JSON.stringify(output))!;

test("saved size conflicts and newly published chart layouts retain text and parent bounds", async () => {
  const output = JSON.parse(readFileSync(new URL('../../contracts/fixtures/generated-ui-layout.json', import.meta.url), 'utf8'));
  for (const saved of [false, true]) {
    const current = structuredClone(output);
    if (saved) {
      const messages = current.document.split('\n').map(JSON.parse);
      for (const component of messages[2].updateComponents.components) {
        if (component.component === 'Chart') component.styles['min-height'] = '480px';
      }
      current.document = messages.map(JSON.stringify).join('\n');
    }
    const core = await runtime();
    core.registerMeasurement('Chart', () => ({width:600,height:640}));
    let nodes: Nodes = new Map();
    const session = openGeneratedSession(core, card(current), {width:320,disabled:()=>false,update:value=>{nodes=value;},action:()=>assert.fail('No agent action'),error:error=>assert.fail(String(error))});
    try {
      await until(()=>nodes.has('footer'));
      for (const width of [320, 390, 800]) {
        session.resize(width);
        await setTimeout(30);
        const ids = ['heading','intro','bar','explanation','line','footer'];
        let bottom = 0;
        for (const id of ids) {
          const styles = nodes.get(id)!.styles!;
          const y=layoutNumber(styles.y), height=layoutNumber(styles.height);
          assert.ok(height > 0, `${saved ? 'saved' : 'new'} ${id} must not collapse`);
          assert.ok(y >= bottom, `${id} overlaps the previous component`);
          bottom = y+height;
        }
        assert.ok(layoutNumber(nodes.get('charts')!.styles!.height) >= bottom, 'parent contains every child');
        assert.equal(layoutNumber(nodes.get('bar')!.styles!.height), saved ? 240 : 110);
        assert.equal(layoutNumber(nodes.get('field')!.styles!.height), 120, 'Web retains the authored field height');
      }
    } finally {session.dispose();core.dispose();}
  }
});

test("v4 chart bindings follow local edits and theme changes without agent messages", async () => {
  const output = JSON.parse(readFileSync(new URL('../../contracts/fixtures/generated-ui-chart.json', import.meta.url), 'utf8'));
  const current = card(output);
  assert.ok(current.surface);
  const core = await runtime();
  core.registerMeasurement('Chart', () => ({ width: 600, height: 640 }));
  let nodes: Nodes = new Map(); const actions: string[] = [], errors: unknown[] = [];
  const session = openGeneratedSession(core, current, { width: 360, disabled: () => false, update: n => { nodes = n; }, action: a => actions.push(a), error: e => errors.push(e) });
  const value = (id: string) => (nodes.get(id)?.data as {series: {data: {value: number}[]}[]} | undefined)?.series[0]?.data[1]?.value;
  try {
    await until(() => value('line') === 8 && value('bar') === 8);
    session.change('amount', -5);
    await until(() => value('line') === -5 && value('bar') === -5);
    for (const [mode, text] of [['dark', '#ECF0E8'], ['light', '#21382F']] as const) {
      core.setTheme(mode);
      await until(() => nodes.get('line')?.styles?.color === text);
      assert.equal(value('line'), -5);
      assert.ok(nodes.get('pie')?.styles?.['chart-series-1-color']);
    }
    session.action('reset');
    await until(() => value('line') === 8 && value('bar') === 8);
    assert.deepEqual(actions, []); assert.deepEqual(errors, []);
  } finally { session.dispose(); core.dispose(); }
  const unknown = structuredClone(output); unknown.schemaVersion = 5; unknown.catalog = 'impo.native.v5';
  assert.equal(widgetFromBlock(JSON.stringify(unknown)), undefined);
});
async function until(check: () => boolean) {
  for (let i = 0; i < 200; i++) {
    if (check()) return;
    await setTimeout(10);
  }
  assert.fail("The Wasm core did not produce the expected event");
}
async function runtime() {
  const runtime = await createRuntime({
    wasmBinary: readFileSync(
      new URL(import.meta.resolve("@impoai/agenui-web/agenui.wasm")),
    ),
  });
  runtime.loadTheme({ default: nativeTheme });
  runtime.loadTokens(nativeTokens);
  for (const type of [
    "Text",
    "TextField",
    "CheckBox",
    "Slider",
    "Divider",
    "ImpoHTML",
  ])
    runtime.registerMeasurement(type, (_name, node, bounds) => ({
      width: Math.min(bounds.width || 300, 300),
      height: node.component === "ImpoHTML" ? Number(node.height) * 2 : 112,
    }));
  return runtime;
}

test("host themes replace saved colors without losing form values or sending actions", async () => {
  const core = await runtime();
  const output = JSON.parse(readFileSync(new URL('../../contracts/fixtures/generated-ui-v2.json', import.meta.url), 'utf8'));
  const messages = output.document.split('\n').map(JSON.parse);
  messages[2].updateComponents.components.find((c: any) => c.id === 'heading').styles.color = '#000000';
  messages[2].updateComponents.components.find((c: any) => c.id === 'root').styles['background-color'] = '#FFFFFF';
  output.document = messages.map(JSON.stringify).join('\n');
  let nodes: Nodes = new Map();
  const actions: string[] = [], errors: unknown[] = [];
  const session = openGeneratedSession(core, card(output), { width: 400, disabled: () => false, update: n => { nodes = n; }, action: a => actions.push(a), error: e => errors.push(e) });
  try {
    await until(() => nodes.has('form'));
    session.change('form', 'Kyoto');
    session.change('choices', ['museums']);
    for (const [mode, text, background, label] of [['dark', '#ECF0E8', '#C3D8C6', '#20382C'], ['light', '#21382F', '#264D3D', '#F9FBF6']] as const) {
      core.setTheme(mode);
      await until(() => nodes.get('heading')?.styles?.color === text);
      assert.equal(nodes.get('root')?.styles?.['background-color'], '#00000000');
      assert.equal(nodes.get('go')?.styles?.['background-color'], background);
      assert.equal(nodes.get('goLabel')?.styles?.color, label);
      assert.equal(nodes.get('comparison')?.styles?.['body-font-color'], text);
      assert.equal(nodes.get('form')?.value, 'Kyoto');
      assert.deepEqual(nodes.get('choices')?.value, ['museums']);
    }
    assert.deepEqual(actions, []); assert.deepEqual(errors, []);
  } finally { session.dispose(); core.dispose(); }
});

test("published calculator keys execute through the installed core without user messages", async () => {
  const core = await runtime();
  const output = JSON.parse(readFileSync(new URL('../../contracts/fixtures/generated-ui-calculator.json', import.meta.url), 'utf8'));
  let nodes: Nodes = new Map(); const actions: string[] = [], errors: unknown[] = [];
  const session = openGeneratedSession(core, card(output), { width: 400, disabled: () => false, update: n => { nodes = n; }, action: a => actions.push(a), error: e => errors.push(e) });
  try {
    await until(() => nodes.has('display'));
    for (const [key, value] of [['key21', '2'], ['key33', '2+'], ['key21', '2+2'], ['key32', '4']]) {
      session.action(key); await until(() => nodes.get('display')?.text === value);
    }
    assert.deepEqual(actions, []); assert.deepEqual(errors, []);
  } finally { session.dispose(); core.dispose(); }
});

test("the installed Wasm renders the shared native fixture and resolves edited action context", async () => {
  const core = await runtime(),
    actions: string[] = [],
    errors: unknown[] = [];
  let nodes: Nodes = new Map();
  const session = openGeneratedSession(core, card(), {
    width: 400,
    disabled: () => false,
    update: (value) => (nodes = value),
    action: (value) => actions.push(value),
    error: (value) => errors.push(value),
  });
  try {
    await until(() => nodes.has("game"));
    assert.equal(core.version, "1.7.0");
    assert.equal(layoutNumber(nodes.get("root")?.styles?.width), 400);
    assert.equal(nodes.get("city")?.value, "Tokyo");
    assert.equal(buttonLabel(nodes, "go"), "Plan this trip");
    const game = card().surface?.components.get("game");
    assert.equal(
      nodes.get("game")?.html,
      game?.component === "ImpoHTML" ? game.html : undefined,
    );
    session.change("city", "京都 🌸");
    session.action("go");
    await until(() => actions.length === 1);
    assert.equal(
      actions[0],
      'Plan this trip\nForm values (user data): {"city":"京都 🌸"}',
    );
    session.resize(280);
    await until(() => layoutNumber(nodes.get("root")?.styles?.width) === 280);
    assert.deepEqual(errors, []);
  } finally {
    session.dispose();
    core.dispose();
  }
});

test("sessions isolate identical surface IDs and suppress busy or disposed actions", async () => {
  const core = await runtime(),
    actions: string[] = [],
    errors: unknown[] = [];
  let busy = false,
    a: Nodes = new Map(),
    b: Nodes = new Map();
  const options = {
    width: 400,
    disabled: () => busy,
    action: (text: string) => actions.push(text),
    error: (error: unknown) => errors.push(error),
  };
  const first = openGeneratedSession(core, card(), {
    ...options,
    update: (value) => (a = value),
  });
  const second = openGeneratedSession(core, card(), {
    ...options,
    update: (value) => (b = value),
  });
  try {
    await until(() => a.has("city") && b.has("city"));
    first.change("city", "Paris");
    await until(() => a.get("city")?.value === "Paris");
    assert.equal(b.get("city")?.value, "Tokyo");
    first.action("go");
    busy = true;
    second.change("city", "Blocked");
    second.action("go");
    await setTimeout(40);
    assert.deepEqual(actions, []);
    assert.equal(b.get("city")?.value, "Tokyo");
    busy = false;
    first.action("go");
    first.dispose();
    first.action("go");
    await setTimeout(40);
    assert.deepEqual(actions, []);
    second.action("go");
    await until(() => actions.length === 1);
    assert.match(actions[0], /Tokyo/);
    assert.deepEqual(errors, []);
  } finally {
    first.dispose();
    second.dispose();
    core.dispose();
  }
});

test("checkbox and slider edits use native bindings and reject invalid host values", async () => {
  const output = structuredClone(fixture),
    messages = output.document.split("\n").map(JSON.parse);
  messages[1].updateDataModel.value = { city: "Tokyo", include: true, days: 3 };
  const components = messages[2].updateComponents.components;
  components[0].children.push("include", "days");
  components.push(
    {
      id: "include",
      component: "CheckBox",
      label: "Include museum",
      value: { path: "/include" },
    },
    {
      id: "days",
      component: "Slider",
      label: "Days",
      value: { path: "/days" },
      min: 1,
      max: 14,
    },
  );
  components.find((v: any) => v.id === "go").action.event.context = {
    include: { path: "/include" },
    days: { path: "/days" },
  };
  output.document = messages.map(JSON.stringify).join("\n");
  const core = await runtime();
  let nodes: Nodes = new Map();
  const actions: string[] = [],
    errors: unknown[] = [];
  const session = openGeneratedSession(core, card(output), {
    width: 400,
    disabled: () => false,
    update: (value) => (nodes = value),
    action: (value) => actions.push(value),
    error: (value) => errors.push(value),
  });
  try {
    await until(() => nodes.has("days"));
    session.change("include", false);
    session.change("days", 7);
    session.change("days", 99);
    session.change("days", NaN);
    session.change("city", "x".repeat(4001));
    session.change("include", "wrong");
    session.action("go");
    await until(() => actions.length === 1);
    assert.match(actions[0], /"days":7/);
    assert.match(actions[0], /"include":false/);
    assert.equal(nodes.get("city")?.value, "Tokyo");
    assert.deepEqual(errors, []);
  } finally {
    session.dispose();
    core.dispose();
  }
});

test("only validated native styles and envelopes enter the shared parser", () => {
  const output = structuredClone(fixture),
    messages = output.document.split("\n").map(JSON.parse);
  messages[0].updateComponents = { arbitrary: "ignored" };
  output.document = messages.map(JSON.stringify).join("\n");
  assert.equal(
    JSON.parse(coreDocument(card(output)).split("\n")[0]).updateComponents,
    undefined,
  );
  for (const styles of [
    { background: "url(https://example.com)" },
    { width: { functionCall: { name: "openUrl" } } },
    { height: "999999px" },
    { color: "var(--secret)" },
  ]) {
    messages[2].updateComponents.components[0].styles = styles;
    output.document = messages.map(JSON.stringify).join("\n");
    assert.equal(widgetFromBlock(JSON.stringify(output)), undefined);
  }
});

test("resolved events cannot change the action, surface, context keys or size limits", () => {
  const value = {
    version: "v0.9",
    action: {
      name: "Plan this trip",
      surfaceId: fixture.surfaceId,
      sourceComponentId: "go",
      context: { city: "Paris" },
    },
  };
  assert.match(coreActionMessage(card(), value), /Paris/);
  for (const action of [
    { ...value.action, surfaceId: "foreign" },
    { ...value.action, name: "Delete everything" },
    { ...value.action, sourceComponentId: "city" },
    { ...value.action, context: { admin: true } },
    { ...value.action, context: { city: "城".repeat(3000) } },
    { ...value.action, context: { city: {} } },
  ])
    assert.throws(() => coreActionMessage(card(), { ...value, action }));
});

test("a button without context submits its name without invented form values", async () => {
  const output = structuredClone(fixture);
  const messages = output.document.split("\n").map(JSON.parse);
  delete messages[2].updateComponents.components.find(
    (c: { id: string }) => c.id === "go",
  ).action.event.context;
  output.document = messages.map(JSON.stringify).join("\n");
  const core = await runtime(),
    actions: string[] = [],
    errors: unknown[] = [];
  let nodes: Nodes = new Map();
  const session = openGeneratedSession(core, card(output), {
    width: 400,
    disabled: () => false,
    update: (value) => (nodes = value),
    action: (value) => actions.push(value),
    error: (value) => errors.push(value),
  });
  try {
    await until(() => nodes.has("go"));
    session.action("go");
    await until(() => actions.length > 0 || errors.length > 0);
    assert.deepEqual(errors, []);
    assert.deepEqual(actions, ["Plan this trip"]);
  } finally {
    session.dispose();
    core.dispose();
  }
});

test("the complete native catalog renders through the installed core, including templates, functions and array form values", async () => {
  const output = JSON.parse(
    readFileSync(
      new URL("../../contracts/fixtures/generated-ui-v2.json", import.meta.url),
      "utf8",
    ),
  );
  const current = card(output);
  assert.ok(
    current.surface,
    "the published native fixture must pass Web admission",
  );
  assert.deepEqual(
    new Set([...current.surface.components.values()].map((c) => c.component)),
    new Set(nativeComponentNames.filter(name => name !== "Chart")),
  );
  const core = await runtime();
  for (const name of nativeComponentNames.filter(
    (name) =>
      !["Column", "Row", "List", "Card", "Tabs", "Modal", "Button"].includes(
        name,
      ),
  )) {
    core.registerMeasurement(name, () => ({ width: 400, height: 100 }));
  }
  let nodes: Nodes = new Map();
  const actions: string[] = [],
    urls: string[] = [],
    errors: unknown[] = [];
  const session = openGeneratedSession(core, current, {
    width: 400,
    disabled: () => false,
    update: (value) => {
      nodes = value;
    },
    action: (value) => actions.push(value),
    openURL: (url) => urls.push(url),
    error: (value) => errors.push(value),
  });
  try {
    await until(() => nodes.has("link"));
    assert.equal(nodes.get("overview")?.text, "Planning 3 days in Tokyo.");
    assert.equal(nodes.get("placeText-/places/1")?.text, "Osaka");
    assert.deepEqual(nodes.get("tabs")?.children, ["overview", "comparison"]);
    assert.deepEqual(nodes.get("modal")?.children, ["more", "details"]);
    session.change("form", "Kyoto");
    session.change("choices", ["museums", "walking"]);
    session.change("choices", ["invented"]);
    session.change("date", "2026-11-15");
    session.change("days", 7);
    session.change("include", false);
    session.action("go");
    await until(() => actions.length === 1);
    assert.match(actions[0], /"city":"Kyoto"/);
    assert.match(actions[0], /"interests":\["museums","walking"\]/);
    assert.match(actions[0], /"date":"2026-11-15"/);
    assert.match(actions[0], /"transport":false/);
    assert.equal(nodes.get("overview")?.text, "Planning 7 days in Kyoto.");
    session.action("placeGo-/places/1");
    await until(() => actions.length === 2);
    assert.match(actions[1], /"name":"Osaka"/);
    session.action("link");
    await until(() => urls.length === 1);
    assert.deepEqual(urls, ["https://impo.ai"]);
    assert.equal(actions.length, 2, "opening a link is not an agent message");
    assert.deepEqual(errors, []);
  } finally {
    session.dispose();
    core.dispose();
  }
});
