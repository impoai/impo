import { t } from "../i18n/runtime";
import {
  validateNativeUI,
  nativeCatalog,
  nativeCatalogId,
  boundedJSON,
  object,
  resolvePath,
  type NativeComponent,
  type JSONValue,
} from "../../../contracts/generated-ui/catalog";
import { record } from "./types";
import { themedComponents } from "../../../contracts/generated-ui/appearance";

export type Scalar = string | number | boolean;
export type Binding = { path: string };
export type Dynamic<T extends Scalar = Scalar> = T | Binding;
export type UIComponent = { id: string } & (
  | { component: "Column" | "Row"; children: string[] }
  | { component: "Text"; text: Dynamic<string>; variant?: string }
  | { component: "Divider" }
  | {
      component: "Button";
      child: string;
      action: { event: { name: string; context?: Record<string, Dynamic> } };
    }
  | { component: "TextField"; label: Dynamic<string>; value: Dynamic<string> }
  | { component: "CheckBox"; label: Dynamic<string>; value: Dynamic<boolean> }
  | {
      component: "Slider";
      label: Dynamic<string>;
      value: Dynamic<number>;
      min: number;
      max: number;
    }
  | { component: "ImpoHTML"; html: string; height: number }
);
export interface UISurface {
  components: Map<string, NativeComponent>;
  data: Record<string, JSONValue>;
}
/** A widget (contracts/generated-ui.md), written in the answer as an `impo-widget` block. */
export interface GeneratedUI {
  surfaceId: string;
  summary: string;
  document: string;
  surface?: UISurface;
  native?: boolean;
}
const bytes = (s: string) => new TextEncoder().encode(s).length;
const scalar = (v: unknown): v is Scalar =>
  typeof v === "boolean" ||
  (typeof v === "number" && Number.isFinite(v)) ||
  (typeof v === "string" && v.length <= 4000);
const identifier = (v: unknown): v is string =>
  typeof v === "string" && /^[A-Za-z][A-Za-z0-9_-]{0,63}$/.test(v);
const text = (v: unknown, max: number): v is string =>
  typeof v === "string" && !!v.trim() && v.length <= max;
const bounded = (v: unknown, min: number, max: number): v is number =>
  Number.isInteger(v) && Number(v) >= min && Number(v) <= max;
const dataKey = (key: string) =>
  /^[A-Za-z][A-Za-z0-9_]{0,63}$/.test(key) &&
  !["__proto__", "prototype", "constructor"].includes(key);
function requireValue(condition: unknown): asserts condition {
  if (!condition) throw new Error(t("generatedUi.unsupportedInteractiveContent"));
}
export function resolveValue<T extends Scalar>(
  value: Dynamic<T>,
  data: Record<string, Scalar>,
): T {
  return (typeof value === "object" ? data[value.path.slice(1)] : value) as T;
}
function dynamic(v: unknown, data: Record<string, Scalar>, type?: string) {
  if (scalar(v)) return !type || typeof v === type;
  const binding = record(v);
  if (
    !binding ||
    Object.keys(binding).length !== 1 ||
    typeof binding.path !== "string" ||
    !binding.path.startsWith("/")
  )
    return false;
  const key = binding.path.slice(1);
  return (
    dataKey(key) &&
    Object.hasOwn(data, key) &&
    (!type || typeof data[key] === type)
  );
}
const fields: Record<string, string[]> = {
  Column: ["children"],
  Row: ["children"],
  Text: ["text", "variant"],
  Divider: [],
  Button: ["child", "action"],
  TextField: ["label", "value", "variant"],
  CheckBox: ["label", "value"],
  Slider: ["label", "value", "min", "max"],
  ImpoHTML: ["html", "height"],
};
// Only the server's bounded layout vocabulary enters the native parser. No
// generated functions, selectors, URLs or arbitrary CSS reach the host.
const layoutFields = new Set([
  "gap",
  "padding",
  "width",
  "height",
  "min-height",
  "font-size",
  "border-radius",
]);
function validStyles(value: unknown): boolean {
  if (value === undefined) return true;
  const styles = record(value);
  return (
    !!styles &&
    Object.entries(styles).every(([key, entry]) => {
      if (layoutFields.has(key)) {
        if (typeof entry === "number")
          return Number.isFinite(entry) && entry >= 0 && entry <= 10000;
        return (
          typeof entry === "string" &&
          /^(?:\d{1,4}(?:\.\d+)?px|100%)$/.test(entry)
        );
      }
      if (key === "color" || key === "background-color")
        return typeof entry === "string" && /^#[\da-f]{6}$/i.test(entry);
      if (key === "line-clamp") return bounded(entry, 0, 2);
      if (key === "text-overflow") return entry === "clip";
      return false;
    })
  );
}
function parseSurface(card: GeneratedUI): UISurface {
  const lines = card.document.split("\n").filter((line) => line.trim());
  requireValue(lines.length === 3);
  const messages = lines.map((line) => record(JSON.parse(line)));
  requireValue(messages.every((m) => m?.version === "v0.9"));
  const create = record(messages[0]?.createSurface),
    model = record(messages[1]?.updateDataModel),
    update = record(messages[2]?.updateComponents);
  requireValue(
    [create, model, update].every((m) => m?.surfaceId === card.surfaceId),
  );
  requireValue(
    create?.catalogId === "urn:impo:catalog:mobile:v1" && model?.path === "/",
  );
  const data = record(model.value);
  requireValue(
    data &&
      Object.keys(data).length <= 32 &&
      Object.entries(data).every(([k, v]) => dataKey(k) && scalar(v)),
  );
  const values = data as Record<string, Scalar>;
  const list = update?.components;
  requireValue(Array.isArray(list) && list.length > 0 && list.length <= 64);
  const components = new Map<string, UIComponent>();
  for (const raw of list) {
    const c = record(raw);
    requireValue(
      c &&
        identifier(c.id) &&
        !components.has(c.id) &&
        typeof c.component === "string" &&
        Object.hasOwn(fields, c.component),
    );
    // Styles are bounded before passing the document to the shared C++ core.
    requireValue(validStyles(c.styles));
    requireValue(
      Object.keys(c).every((k) =>
        [
          "id",
          "component",
          "styles",
          ...fields[c.component as string]!,
        ].includes(k),
      ),
    );
    switch (c.component) {
      case "Column":
      case "Row":
        requireValue(
          Array.isArray(c.children) &&
            c.children.length <= 32 &&
            c.children.every(identifier),
        );
        break;
      case "Text":
        requireValue(
          dynamic(c.text, values, "string") &&
            (c.variant === undefined ||
              ["h1", "h2", "h3", "h4", "h5", "caption", "body"].includes(
                String(c.variant),
              )),
        );
        break;
      case "Button": {
        const action = record(c.action),
          event = record(action?.event);
        requireValue(
          identifier(c.child) &&
            action &&
            Object.keys(action).every((k) => k === "event") &&
            event &&
            text(event.name, 120),
        );
        requireValue(
          Object.keys(event).every((k) => ["name", "context"].includes(k)),
        );
        if (event.context !== undefined) {
          const context = record(event.context);
          requireValue(
            context &&
              Object.keys(context).length <= 16 &&
              Object.entries(context).every(
                ([k, v]) => identifier(k) && dynamic(v, values),
              ),
          );
          requireValue(
            bytes(
              JSON.stringify(
                Object.fromEntries(
                  Object.entries(context).map(([k, v]) => [
                    k,
                    resolveValue(v as Dynamic, values),
                  ]),
                ),
              ),
            ) <= 6000,
          );
        }
        break;
      }
      case "TextField":
      case "CheckBox":
        requireValue(
          dynamic(c.label, values, "string") &&
            dynamic(
              c.value,
              values,
              c.component === "TextField" ? "string" : "boolean",
            ),
        );
        requireValue(c.variant === undefined || c.variant === "shortText");
        break;
      case "Slider": {
        requireValue(
          dynamic(c.label, values, "string") &&
            dynamic(c.value, values, "number"),
        );
        requireValue(
          typeof c.min === "number" &&
            typeof c.max === "number" &&
            Number.isFinite(c.min) &&
            Number.isFinite(c.max) &&
            c.min < c.max &&
            Math.abs(c.min) <= 1e6 &&
            Math.abs(c.max) <= 1e6,
        );
        const current = resolveValue(c.value as Dynamic<number>, values);
        requireValue(current >= c.min && current <= c.max);
        break;
      }
      case "ImpoHTML":
        requireValue(text(c.html, 64000) && bounded(c.height, 120, 640));
        break;
    }
    components.set(c.id, c as unknown as UIComponent);
  }
  const visited = new Set<string>();
  function visit(id: string, depth: number) {
    const c = components.get(id);
    requireValue(c && !visited.has(id) && depth <= 12);
    visited.add(id);
    if (c.component === "Column" || c.component === "Row")
      c.children.forEach((id) => visit(id, depth + 1));
    if (c.component === "Button") {
      requireValue(components.get(c.child)?.component === "Text");
      visit(c.child, depth + 1);
    }
  }
  visit("root", 0);
  requireValue(visited.size === components.size);
  return { components, data: values };
}
/** Parsed blocks by their JSON, so re-renders of a streaming reply reuse the same widget. */
const parsedBlocks = new Map<string, GeneratedUI | null>();
/**
 * The widget in one `impo-widget` block of an answer (contracts/reply-parts.md, Widgets):
 * a line of JSON the server compiled. Undefined when it is not one this app can render;
 * such a block shows nothing.
 */
export function widgetFromBlock(json: string): GeneratedUI | undefined {
  const known = parsedBlocks.get(json);
  if (known !== undefined) return known ?? undefined;
  const widget = parseWidget(json);
  if (parsedBlocks.size >= 256)
    parsedBlocks.delete(parsedBlocks.keys().next().value!);
  parsedBlocks.set(json, widget ?? null);
  return widget;
}

function parseWidget(json: string): GeneratedUI | undefined {
  let v: Record<string, unknown> | undefined;
  try {
    v = record(JSON.parse(json));
  } catch {
    return undefined;
  }
  if (
    v?.kind !== "widget" ||
    !text(v.surfaceId, 200) ||
    !text(v.summary, 2000) ||
    typeof v.document !== "string" ||
    bytes(v.document) > 192000
  )
    return undefined;
  const card: GeneratedUI = {
    surfaceId: v.surfaceId,
    summary: v.summary,
    document: v.document,
  };
  try {
    if (
      (v.schemaVersion === 4 && v.catalog === nativeCatalog) ||
      (v.schemaVersion === 3 && v.catalog === "impo.native.v3") ||
      (v.schemaVersion === 2 && v.catalog === "impo.native.v2")
    ) {
      const lines = card.document
        .split("\n")
        .filter((line) => line.trim())
        .map((line) => JSON.parse(line));
      requireValue(
        lines.length === 3 && lines.every((line) => line.version === "v0.9"),
      );
      const [create, model, update] = [
        lines[0].createSurface,
        lines[1].updateDataModel,
        lines[2].updateComponents,
      ];
      requireValue(
        create?.catalogId ===
          (v.schemaVersion === 4
            ? nativeCatalogId
            : `urn:impo:catalog:native:v${v.schemaVersion}`) &&
          model?.path === "/" &&
          [create, model, update].every(
            (message) => message?.surfaceId === card.surfaceId,
          ),
      );
      const validated = validateNativeUI(
        {
          summary: card.summary,
          components: update.components,
          dataModel: model.value,
        },
        192000,
      );
      card.surface = {
        components: new Map(
          validated.components.map((component) => [component.id, component]),
        ),
        data: validated.dataModel,
      };
      card.native = true;
    } else if (v.schemaVersion === 1 && v.catalog === "impo.mobile.v1")
      card.surface = parseSurface(card);
  } catch {
    return undefined;
  }
  return card.surface ? card : undefined;
}
/** Template instances retain the definition's ID before the data-path suffix. */
export function componentDefinition(card: GeneratedUI, id: string) {
  return (
    card.surface?.components.get(id) ??
    card.surface?.components.get(id.split("-/")[0])
  );
}
export function coreAction(card: GeneratedUI, value: unknown) {
  const envelope = record(value),
    action = record(envelope?.action);
  requireValue(
    envelope?.version === "v0.9" &&
      action?.surfaceId === card.surfaceId &&
      typeof action.sourceComponentId === "string",
  );
  const button = componentDefinition(card, action.sourceComponentId),
    event = object(object(button?.action)?.event);
  requireValue(
    button?.component === "Button" && event && action.name === event.name,
  );
  const context = record(action.context),
    declared = object(event.context) ?? {};
  requireValue(
    context && Object.keys(context).length === Object.keys(declared).length,
  );
  const scope = action.sourceComponentId.includes("-/")
    ? action.sourceComponentId.slice(action.sourceComponentId.indexOf("-/") + 1)
    : "";
  requireValue(
    Object.entries(context).every(([key, entry]) => {
      if (!Object.hasOwn(declared, key) || !boundedJSON(entry)) return false;
      const expected = declared[key],
        binding = object(expected);
      if (binding?.call) return true;
      if (typeof binding?.path === "string") {
        const initial = resolvePath(card.surface!.data, binding.path, scope);
        return Array.isArray(initial)
          ? Array.isArray(entry)
          : typeof entry === typeof initial;
      }
      return JSON.stringify(entry) === JSON.stringify(expected);
    }),
  );
  requireValue(
    bytes(JSON.stringify(value)) <= 8192 &&
      bytes(JSON.stringify(context)) <= 6000,
  );
  return { name: String(action.name), context, hasContext: !!event.context };
}
/** Accept only the action declared by this widget, resolved by the Wasm core. */
export function coreActionMessage(card: GeneratedUI, value: unknown): string {
  const action = coreAction(card, value);
  return `${action.name}${action.hasContext ? `\nForm values (user data): ${JSON.stringify(action.context)}` : ""}`;
}

/** Re-encode validated input so ignored envelope properties never reach C++. */
export function coreDocument(card: GeneratedUI): string {
  requireValue(card.surface);
  const components = themedComponents([
    ...card.surface.components.values(),
  ]).map((component) => {
    const styles = {
      ...record((component as UIComponent & { styles?: unknown }).styles),
    };
    // Preserve the old v1 input adaptation. Native catalog documents retain
    // authored dimensions; the publisher no longer forces short input heights.
    if (!card.native && component.component === "TextField")
      delete styles.height;
    if (component.id === "root") styles.width ??= "100%";
    return { ...component, styles };
  });
  return [
    {
      version: "v0.9",
      createSurface: {
        surfaceId: card.surfaceId,
        catalogId: card.native ? nativeCatalogId : "urn:impo:catalog:mobile:v1",
      },
    },
    {
      version: "v0.9",
      updateDataModel: {
        surfaceId: card.surfaceId,
        path: "/",
        value: card.surface.data,
      },
    },
    {
      version: "v0.9",
      updateComponents: { surfaceId: card.surfaceId, components },
    },
  ]
    .map((message) => JSON.stringify(message))
    .join("\n");
}
