import test from "node:test";
import assert from "node:assert/strict";
import {
  batchIdError,
  compareFirmware,
  deliverySentence,
  draftErrors,
  draftInput,
  draftOf,
  emptyParameters,
  manifestRows,
  newCommand,
  newEvent,
  newScenario,
  parseSchema,
  productNameError,
  schemaError,
  unitIdError,
  type Manifest,
  type ManifestDraft,
} from "../src/gadget-manifest.ts";

const manifest = (minFirmware: string, revision = 1): Manifest => ({
  revision,
  minFirmware,
  systemPrompt: "A desk lamp.",
  commands: [
    {
      name: "led.set",
      description: "Sets the LED color.",
      parameters: {
        type: "object",
        properties: { color: { type: "string", enum: ["red", "blue"] } },
        required: ["color"],
        additionalProperties: false,
      },
    },
  ],
  events: [
    { name: "button", description: "The button was pressed.", data: null },
  ],
  instructions: "A desk lamp.\n\nCommands:\n- led.set: Sets the LED color.",
  scenarios: [],
});

test("identifiers follow the contract's patterns", () => {
  assert.equal(productNameError("Studio Lamp"), undefined);
  assert.ok(productNameError(" "));
  assert.ok(productNameError("x".repeat(81)));
  assert.equal(batchIdError("lamp-2026.10-a"), undefined);
  assert.ok(batchIdError("batch_1"));
  assert.ok(batchIdError("x".repeat(61)));
  assert.equal(unitIdError("70af096dc5a8"), undefined);
  assert.ok(unitIdError("70AF096DC5A8"));
  assert.ok(unitIdError("70:af:09:6d:c5:a8"));
});

test("firmware versions compare as dot-separated integers; rows go highest first", () => {
  assert.equal(compareFirmware("1.0", "1"), 0);
  assert.ok(compareFirmware("1.10", "1.9") > 0);
  const rows = manifestRows({
    manifests: {
      dev: [manifest("0", 3), manifest("1.10", 2)],
      production: [manifest("0", 1), manifest("1.2", 1)],
    },
  });
  assert.deepEqual(
    rows.map((r) => r.minFirmware),
    ["1.10", "1.2", "0"],
  );
  assert.equal(rows[0]!.production, undefined);
  assert.equal(rows[1]!.dev, undefined);
  assert.equal(rows[2]!.dev?.revision, 3);
  assert.equal(rows[2]!.production?.revision, 1);
});

test("the schema subset allows only its keywords, types and depth", () => {
  assert.equal(schemaError(manifest("0").commands[0]!.parameters), undefined);
  assert.match(schemaError({ type: "object", oneOf: [] })!, /"oneOf"/);
  assert.ok(schemaError({ type: "null" }));
  assert.ok(schemaError({ properties: {} }));
  assert.ok(schemaError({ type: "object", additionalProperties: true }));
  assert.ok(schemaError({ type: "string", minLength: "1" }));
  assert.ok(schemaError({ type: "string", enum: [] }));
  assert.ok(schemaError({ type: "string", properties: {} }));
  assert.ok(schemaError({ type: "object", required: ["missing"] }));
  assert.ok(schemaError({ type: "object", items: { type: "string" } }));
  assert.match(
    schemaError({
      type: "object",
      properties: { a: { type: "array", items: { type: "number", x: 1 } } },
    })!,
    /^a: items: "x"/,
  );
  const nest = (depth: number): unknown =>
    depth === 1
      ? { type: "string" }
      : { type: "array", items: nest(depth - 1) };
  assert.equal(schemaError(nest(4)), undefined);
  assert.match(schemaError(nest(5))!, /4 levels/);
});

test("schema text parses, requires an object root for parameters and stays within 8 KiB", () => {
  assert.equal(
    parseSchema(emptyParameters, { objectOnly: true, optional: false }).error,
    undefined,
  );
  assert.match(
    parseSchema("{", { objectOnly: true, optional: false }).error!,
    /^Not valid JSON/,
  );
  assert.ok(parseSchema("", { objectOnly: true, optional: false }).error);
  assert.match(
    parseSchema('{"type":"string"}', { objectOnly: true, optional: false })
      .error!,
    /object schema/,
  );
  assert.deepEqual(
    parseSchema('{"type":"string"}', { objectOnly: false, optional: true }),
    { schema: { type: "string" } },
  );
  assert.deepEqual(parseSchema(" ", { objectOnly: false, optional: true }), {
    schema: null,
  });
  assert.deepEqual(parseSchema("null", { objectOnly: false, optional: true }), {
    schema: null,
  });
  const big = JSON.stringify({ type: "string", description: "x".repeat(8200) });
  assert.match(
    parseSchema(big, { objectOnly: false, optional: false }).error!,
    /8 KiB/,
  );
});

test("a manifest round-trips through the editor draft to ManifestInput", () => {
  const source = manifest("1.4.0");
  const draft = draftOf(source);
  assert.deepEqual(draftErrors(draft), {});
  const { revision: _r, instructions: _i, ...input } = source;
  assert.deepEqual(draftInput(draft), input);
  const empty = draftOf();
  assert.equal(empty.minFirmware, "0");
  assert.deepEqual(draftErrors(empty), {});
  assert.deepEqual(draftInput(empty), {
    minFirmware: "0",
    systemPrompt: "",
    commands: [],
    events: [],
    scenarios: [],
  });
});

test("the editor reports errors per field and per command", () => {
  const command = (
    name: string,
    description = "Does it.",
    parameters = emptyParameters,
  ) => ({
    ...newCommand(),
    name,
    description,
    parameters,
  });
  const event = (name: string, description = "Happened.", data = "") => ({
    ...newEvent(),
    name,
    description,
    data,
  });
  const draft: ManifestDraft = {
    scenarios: [],
    minFirmware: "1.2.3.4.5",
    systemPrompt: "x".repeat(4001),
    commands: [
      command("display.draw_text"),
      command("Display"),
      command("display.draw_text"),
      command("led.set", " "),
      command("led.get", "x".repeat(501)),
      command("led.off", "Off.", '{"type":"string"}'),
      command("led.on", "On.", "{"),
    ],
    events: [
      event("button_pressed"),
      event("tap2"),
      event("button_pressed"),
      event("shake", "x".repeat(201)),
      event("tilt", "Tilted.", '{"type":"object","patternProperties":{}}'),
    ],
  };
  const errors = draftErrors(draft);
  assert.ok(errors.minFirmware);
  assert.ok(errors.systemPrompt);
  assert.equal(errors["commands.0.name"], undefined);
  assert.ok(errors["commands.1.name"]);
  assert.match(errors["commands.2.name"]!, /already/);
  assert.ok(errors["commands.3.description"]);
  assert.ok(errors["commands.4.description"]);
  assert.match(errors["commands.5.parameters"]!, /object schema/);
  assert.match(errors["commands.6.parameters"]!, /JSON/);
  assert.equal(errors["events.0.name"], undefined);
  assert.ok(errors["events.1.name"]);
  assert.match(errors["events.2.name"]!, /already/);
  assert.ok(errors["events.3.description"]);
  assert.match(errors["events.4.data"]!, /patternProperties/);
  assert.ok(
    draftErrors({
      ...draftOf(),
      commands: Array.from({ length: 65 }, (_, i) => command(`c${i}`)),
      events: Array.from({ length: 33 }, () => event("e")),
    }).commands,
  );
  assert.ok(
    draftErrors({
      ...draftOf(),
      events: Array.from({ length: 33 }, () => event("e")),
    }).events,
  );
});

test("delivery reads as a plain sentence about accounts", () => {
  assert.match(
    deliverySentence({ routes: 0, updated: 0, failed: 0 }),
    /when they connect/,
  );
  assert.equal(
    deliverySentence({ routes: 1, updated: 1, failed: 0 }),
    "Updated the gadgets on 1 of 1 account.",
  );
  assert.equal(
    deliverySentence({ routes: 3, updated: 2, failed: 1 }),
    "Updated the gadgets on 2 of 3 accounts. 1 account could not be reached; their gadgets read the current manifest when they next connect.",
  );
});

test("scenarios round-trip separately and validate every field before save", () => {
  const source = {
    ...manifest("0"),
    scenarios: [
      {
        name: "Focus",
        when: "The user starts focused work.",
        instructions: "Turn the lamp on and report its confirmed state.",
      },
    ],
  };
  const draft = draftOf(source);
  assert.deepEqual(draftErrors(draft), {});
  assert.deepEqual(draftInput(draft).scenarios, source.scenarios);
  assert.equal(draftInput(draft).systemPrompt, source.systemPrompt);
  const { scenarios: _scenarios, ...legacy } = source;
  assert.deepEqual(draftOf(legacy).scenarios, []);
  const bad = draftOf();
  bad.scenarios = [
    newScenario(),
    {
      ...newScenario(),
      name: "Focus",
      when: "x".repeat(501),
      instructions: "x".repeat(4001),
    },
    {
      ...newScenario(),
      name: " focus ",
      when: "When needed.",
      instructions: "Bad\0text",
    },
  ];
  const errors = draftErrors(bad);
  for (const path of [
    "0.name",
    "0.when",
    "0.instructions",
    "1.when",
    "1.instructions",
    "2.name",
    "2.instructions",
  ]) {
    assert.ok(errors[`scenarios.${path}`], path);
  }
  assert.ok(
    draftErrors({
      ...draftOf(),
      scenarios: Array.from({ length: 17 }, newScenario),
    }).scenarios,
  );
  assert.deepEqual(
    draftInput(draftOf()).scenarios,
    [],
    "an empty editor explicitly clears scenarios",
  );
});
