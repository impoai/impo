// Products: shapes and client-side checks for contracts/gadget-identity.md,
// "Developer API" and "The manifest". The API repeats every check on save.

export type GadgetEnvironment = "dev" | "production";
export type Schema = { [keyword: string]: unknown };
export interface ManifestCommand {
  name: string;
  description: string;
  parameters: Schema;
}
export interface ManifestEvent {
  name: string;
  description: string;
  data: Schema | null;
}
export interface ManifestScenario {
  name: string;
  when: string;
  instructions: string;
}
export interface ManifestInput {
  minFirmware: string;
  systemPrompt: string;
  commands: ManifestCommand[];
  events: ManifestEvent[];
  scenarios?: ManifestScenario[];
}
export interface Manifest extends ManifestInput {
  revision: number;
  instructions: string;
  scenarios: ManifestScenario[];
}
export interface Unit {
  [key: string]: unknown;
  unitId: string;
  batchId: string;
  environment: GadgetEnvironment;
  createdAt: string;
  revokedAt: string | null;
  accountSubject: string | null;
  nodeId: string | null;
  firmwareVersion: string | null;
  attestedAt: string | null;
}
export interface Batch {
  id: string;
  environment: GadgetEnvironment;
  createdAt: string;
  revokedAt: string | null;
  units: Unit[];
}
export interface ProductSummary {
  [key: string]: unknown;
  id: string;
  name: string;
  createdAt: string;
  devManifests: number;
  productionManifests: number;
  /** Highest revision in each channel; null without a manifest there. */
  devRevision: number | null;
  productionRevision: number | null;
  units: number;
}
export interface Product {
  id: string;
  name: string;
  createdAt: string;
  manifests: { dev: Manifest[]; production: Manifest[] };
  batches: Batch[];
}
export interface Delivery {
  routes: number;
  updated: number;
  failed: number;
}

export const limits = {
  productName: 80,
  systemPrompt: 4000,
  commands: 64,
  commandDescription: 500,
  events: 32,
  eventDescription: 200,
  scenarios: 16,
  scenarioName: 80,
  scenarioWhen: 500,
  scenarioInstructions: 4000,
  schemaDepth: 4,
  schemaBytes: 8 * 1024,
} as const;
export const batchIdPattern = /^[a-z0-9.-]{2,60}$/;
export const unitIdPattern = /^[0-9a-f]{12}$/;
export const firmwarePattern = /^\d{1,9}(?:\.\d{1,9}){0,3}$/;
export const commandNamePattern = /^[a-z][a-z0-9_]*(?:\.[a-z0-9_]+){0,3}$/;
export const eventNamePattern = /^[a-z_]{1,32}$/;

export function productNameError(name: string) {
  if (!name.trim()) return "Enter a name.";
  return name.length > limits.productName
    ? `At most ${limits.productName} characters.`
    : undefined;
}
export function batchIdError(id: string) {
  return batchIdPattern.test(id)
    ? undefined
    : "Use 2–60 characters: lowercase letters, digits, dots and hyphens.";
}
export function unitIdError(id: string) {
  return unitIdPattern.test(id)
    ? undefined
    : "Use the chip's factory MAC as 12 lowercase hex digits, such as 70af096dc5a8.";
}

/** Compares firmware versions as the API does: dot-separated integers, a missing part is 0. */
export function compareFirmware(a: string, b: string) {
  const x = a.split(".").map(Number),
    y = b.split(".").map(Number);
  for (let i = 0; i < Math.max(x.length, y.length); i++) {
    const d = (x[i] ?? 0) - (y[i] ?? 0);
    if (d) return Math.sign(d);
  }
  return 0;
}

/** One row per minFirmware, highest first, with the dev and production manifest side by side. */
export function manifestRows(product: Pick<Product, "manifests">) {
  const rows = new Map<
    string,
    { minFirmware: string; dev?: Manifest; production?: Manifest }
  >();
  for (const env of ["dev", "production"] as const)
    for (const m of product.manifests[env]) {
      const row = rows.get(m.minFirmware) ?? { minFirmware: m.minFirmware };
      row[env] = m;
      rows.set(m.minFirmware, row);
    }
  return [...rows.values()].sort((a, b) =>
    compareFirmware(b.minFirmware, a.minFirmware),
  );
}

const schemaTypes = new Set([
  "object",
  "string",
  "number",
  "integer",
  "boolean",
  "array",
]);
const schemaKeywords = new Set([
  "type",
  "description",
  "properties",
  "required",
  "additionalProperties",
  "items",
  "enum",
  "minimum",
  "maximum",
  "minLength",
  "maxLength",
  "minItems",
  "maxItems",
  "default",
]);
const isObject = (value: unknown): value is Record<string, unknown> =>
  value !== null && typeof value === "object" && !Array.isArray(value);

/** Why `schema` is outside the contract's JSON Schema subset, or undefined. The root is depth 1. */
export function schemaError(schema: unknown, depth = 1): string | undefined {
  if (!isObject(schema)) return "A schema must be a JSON object.";
  if (depth > limits.schemaDepth)
    return `Schemas nest at most ${limits.schemaDepth} levels.`;
  for (const keyword of Object.keys(schema))
    if (!schemaKeywords.has(keyword))
      return `"${keyword}" is not a supported keyword.`;
  if (typeof schema.type !== "string" || !schemaTypes.has(schema.type))
    return "type must be object, string, number, integer, boolean or array.";
  if (
    schema.description !== undefined &&
    typeof schema.description !== "string"
  )
    return "description must be text.";
  if (
    schema.additionalProperties !== undefined &&
    schema.additionalProperties !== false
  )
    return "additionalProperties may only be false.";
  for (const bound of [
    "minimum",
    "maximum",
    "minLength",
    "maxLength",
    "minItems",
    "maxItems",
  ])
    if (schema[bound] !== undefined && typeof schema[bound] !== "number")
      return `${bound} must be a number.`;
  if (
    schema.enum !== undefined &&
    (!Array.isArray(schema.enum) || !schema.enum.length)
  )
    return "enum must be a nonempty list.";
  if (schema.properties !== undefined) {
    if (schema.type !== "object" || !isObject(schema.properties))
      return "properties belong to an object schema.";
    for (const [name, child] of Object.entries(schema.properties)) {
      const error = schemaError(child, depth + 1);
      if (error) return `${name}: ${error}`;
    }
  }
  if (schema.required !== undefined) {
    const properties = isObject(schema.properties) ? schema.properties : {};
    if (
      !Array.isArray(schema.required) ||
      schema.required.some(
        (name) => typeof name !== "string" || !(name in properties),
      )
    )
      return "required must list names from properties.";
  }
  if (schema.items !== undefined) {
    if (schema.type !== "array") return "items belong to an array schema.";
    const error = schemaError(schema.items, depth + 1);
    if (error) return `items: ${error}`;
  }
  return undefined;
}

/** Parses a schema text field. `optional` lets an empty field mean null (event data). */
export function parseSchema(
  text: string,
  { objectOnly, optional }: { objectOnly: boolean; optional: boolean },
): { schema: Schema | null; error?: string } {
  if (!text.trim())
    return optional
      ? { schema: null }
      : { schema: null, error: "Enter a JSON Schema." };
  let value: unknown;
  try {
    value = JSON.parse(text);
  } catch (error) {
    return {
      schema: null,
      error: `Not valid JSON: ${error instanceof Error ? error.message : "parse error"}.`,
    };
  }
  if (value === null && optional) return { schema: null };
  const error = schemaError(value);
  if (error) return { schema: null, error };
  if (objectOnly && (value as Schema).type !== "object")
    return { schema: null, error: "Parameters must be an object schema." };
  if (JSON.stringify(value).length > limits.schemaBytes)
    return { schema: null, error: "A schema is at most 8 KiB as JSON." };
  return { schema: value as Schema };
}

/** What the editor holds: schemas stay text so a developer can type freely. */
export interface CommandDraft {
  key: number;
  name: string;
  description: string;
  parameters: string;
}
export interface EventDraft {
  key: number;
  name: string;
  description: string;
  data: string;
}
export interface ScenarioDraft extends ManifestScenario {
  key: number;
}
export interface ManifestDraft {
  minFirmware: string;
  systemPrompt: string;
  commands: CommandDraft[];
  events: EventDraft[];
  scenarios: ScenarioDraft[];
}

let nextKey = 1;
const pretty = (value: unknown) => JSON.stringify(value, null, 2);
export const emptyParameters = pretty({ type: "object", properties: {} });
export function newCommand(): CommandDraft {
  return {
    key: nextKey++,
    name: "",
    description: "",
    parameters: emptyParameters,
  };
}
export function newEvent(): EventDraft {
  return { key: nextKey++, name: "", description: "", data: "" };
}
export function newScenario(): ScenarioDraft {
  return { key: nextKey++, name: "", when: "", instructions: "" };
}
export function draftOf(manifest?: ManifestInput): ManifestDraft {
  return {
    minFirmware: manifest?.minFirmware ?? "0",
    systemPrompt: manifest?.systemPrompt ?? "",
    scenarios: (manifest?.scenarios ?? []).map((scenario) => ({
      ...scenario,
      key: nextKey++,
    })),
    commands:
      manifest?.commands.map((c) => ({
        key: nextKey++,
        name: c.name,
        description: c.description,
        parameters: pretty(c.parameters),
      })) ?? [],
    events:
      manifest?.events.map((e) => ({
        key: nextKey++,
        name: e.name,
        description: e.description,
        data: e.data === null ? "" : pretty(e.data),
      })) ?? [],
  };
}

/** Field errors keyed by path: `minFirmware`, `systemPrompt`, `commands`, `commands.2.parameters`, `events.0.name`. */
export function draftErrors(draft: ManifestDraft) {
  const errors: Record<string, string> = {};
  if (!firmwarePattern.test(draft.minFirmware.trim()))
    errors.minFirmware =
      "Use up to four dot-separated numbers, such as 0 or 1.2.0.";
  if (draft.systemPrompt.trim().length > limits.systemPrompt)
    errors.systemPrompt = `At most ${limits.systemPrompt.toLocaleString("en-US")} characters.`;
  if (draft.commands.length > limits.commands)
    errors.commands = `At most ${limits.commands} commands.`;
  if (draft.events.length > limits.events)
    errors.events = `At most ${limits.events} events.`;
  if (draft.scenarios.length > limits.scenarios)
    errors.scenarios = `At most ${limits.scenarios} scenarios.`;
  const scenarioNames = new Set<string>();
  draft.scenarios.forEach((scenario, i) => {
    for (const [field, max] of [
      ["name", limits.scenarioName],
      ["when", limits.scenarioWhen],
      ["instructions", limits.scenarioInstructions],
    ] as const) {
      const value = scenario[field].trim();
      if (!value) errors[`scenarios.${i}.${field}`] = "Enter text.";
      else if (value.length > max)
        errors[`scenarios.${i}.${field}`] = `At most ${max} characters.`;
      else if (
        value.includes("\0") ||
        (field === "name" && /[\r\n]/.test(value))
      )
        errors[`scenarios.${i}.${field}`] =
          "Remove unsupported control characters.";
    }
    const name = scenario.name.trim().toLowerCase();
    if (name && scenarioNames.has(name))
      errors[`scenarios.${i}.name`] = "This name is already in the list.";
    scenarioNames.add(name);
  });
  const rows = (
    kind: "commands" | "events",
    pattern: RegExp,
    hint: string,
    max: number,
  ) => {
    const seen = new Set<string>();
    draft[kind].forEach((row, i) => {
      const name = row.name.trim();
      if (!name) errors[`${kind}.${i}.name`] = "Enter a name.";
      else if (!pattern.test(name)) errors[`${kind}.${i}.name`] = hint;
      else if (seen.has(name))
        errors[`${kind}.${i}.name`] = "This name is already in the list.";
      seen.add(name);
      const description = row.description.trim();
      if (!description)
        errors[`${kind}.${i}.description`] = "Enter a description.";
      else if (description.length > max)
        errors[`${kind}.${i}.description`] = `At most ${max} characters.`;
    });
  };
  rows(
    "commands",
    commandNamePattern,
    "Use the firmware's command name, such as display.draw_text: lowercase letters, digits and underscores, up to four dot-separated parts.",
    limits.commandDescription,
  );
  rows(
    "events",
    eventNamePattern,
    "Use at most 32 lowercase letters and underscores.",
    limits.eventDescription,
  );
  draft.commands.forEach((c, i) => {
    const { error } = parseSchema(c.parameters, {
      objectOnly: true,
      optional: false,
    });
    if (error) errors[`commands.${i}.parameters`] = error;
  });
  draft.events.forEach((e, i) => {
    const { error } = parseSchema(e.data, {
      objectOnly: false,
      optional: true,
    });
    if (error) errors[`events.${i}.data`] = error;
  });
  return errors;
}

/** The `ManifestInput` body for preview and save. Call only when `draftErrors` is empty. */
export function draftInput(draft: ManifestDraft): ManifestInput {
  return {
    minFirmware: draft.minFirmware.trim(),
    systemPrompt: draft.systemPrompt.trim(),
    scenarios: draft.scenarios.map((scenario) => ({
      name: scenario.name.trim(),
      when: scenario.when.trim(),
      instructions: scenario.instructions.trim(),
    })),
    commands: draft.commands.map((c) => ({
      name: c.name.trim(),
      description: c.description.trim(),
      parameters: parseSchema(c.parameters, {
        objectOnly: true,
        optional: false,
      }).schema!,
    })),
    events: draft.events.map((e) => ({
      name: e.name.trim(),
      description: e.description.trim(),
      data: parseSchema(e.data, { objectOnly: false, optional: true }).schema,
    })),
  };
}

const plural = (count: number, word: string) =>
  `${count} ${word}${count === 1 ? "" : "s"}`;
/** `delivery` as a plain sentence. */
export function deliverySentence({ routes, updated, failed }: Delivery) {
  // Each route is one account whose gadgets may read this channel.
  if (routes === 0)
    return "No account has a gadget on this channel yet. Gadgets read the manifest when they connect.";
  const sent = `Updated the gadgets on ${updated} of ${plural(routes, "account")}`;
  if (failed === 0) return `${sent}.`;
  return `${sent}. ${plural(failed, "account")} could not be reached; their gadgets read the current manifest when they next connect.`;
}
