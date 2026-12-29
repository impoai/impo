import { t } from "./i18n/runtime";
import type { ComponentSnapshot, Runtime } from "@impoai/agenui-web";
import {
  coreActionMessage,
  coreAction,
  componentDefinition,
  coreDocument,
  type GeneratedUI,
  type Scalar,
} from "./api/generated-ui";
import { object, safeMediaURL } from "../../contracts/generated-ui/catalog";

export type Nodes = ReadonlyMap<string, ComponentSnapshot>;
export function buttonLabel(nodes: Nodes, id: string): string {
  const node = nodes.get(id),
    child = node?.children?.[0];
  const text = child ? nodes.get(child)?.text : undefined;
  return typeof text === "string" ? text : t("settings.continue");
}
export const a2uiScale = 2;
/** A widget is as tall as its content up to this many CSS pixels, then scrolls inside. */
export const widgetMaxHeight = 640;
export function layoutNumber(value: unknown): number {
  const n =
    typeof value === "number"
      ? value
      : typeof value === "string" && /^-?\d+(\.\d+)?px$/.test(value)
        ? parseFloat(value)
        : 0;
  return Number.isFinite(n)
    ? Math.max(-100000, Math.min(100000, n)) / a2uiScale
    : 0;
}

/** One isolated session per mounted card, sharing the runtime and measurements. */
export function openGeneratedSession(
  runtime: Runtime,
  card: GeneratedUI,
  options: {
    width: number;
    disabled: () => boolean;
    update: (nodes: Nodes) => void;
    action: (message: string) => void;
    error: (error: unknown) => void;
    openURL?: (url: string) => void;
  },
) {
  let disposed = false;
  const pendingActions = new Map<string, string[]>();
  const session = runtime.createSession({
    width: Math.max(1, options.width) * a2uiScale,
    height: widgetMaxHeight * a2uiScale,
    onError: options.error,
    onEvent(event) {
      if (disposed) return;
      if (event.type === "error")
        options.error(
          new Error(t("generatedUISurface.thisInteractiveContentCouldNot")),
        );
      else if (event.type === "action") {
        const source = event.value?.action?.sourceComponentId ?? "";
        const instance = pendingActions.get(source)?.shift();
        // AGenUI reports the template definition ID in an event. Keep the
        // tapped instance's data scope when validating relative bindings.
        const value =
          instance && event.value
            ? {
                ...event.value,
                action: { ...event.value.action, sourceComponentId: instance },
              }
            : event.value;
        if (options.disabled()) return;
        try {
          const action = coreAction(card, value);
          if (action.name === "impo.open_url") {
            if (safeMediaURL(action.context.url))
              options.openURL?.(action.context.url);
          } else options.action(coreActionMessage(card, value));
        } catch {
          options.error(
            new Error(
              t("generatedUiSession.valuesTooLong"),
            ),
          );
        }
      } else options.update(new Map(session.surfaces.get(card.surfaceId)));
    },
  });
  try {
    session.render(coreDocument(card));
  } catch (error) {
    session.dispose();
    throw error;
  }
  return {
    change(id: string, value: Scalar | string[]) {
      if (disposed || options.disabled()) return;
      const component = session.surfaces.get(card.surfaceId)?.get(id);
      if (!componentDefinition(card, id)) return;
      if (
        ((component?.component === "TextField" ||
          component?.component === "DateTimeInput") &&
          typeof value === "string" &&
          value.length <= 4000) ||
        (component?.component === "CheckBox" && typeof value === "boolean") ||
        (component?.component === "Slider" &&
          typeof value === "number" &&
          Number.isFinite(value) &&
          value >= Number(component.min ?? 0) &&
          value <= Number(component.max)) ||
        (component?.component === "ChoicePicker" &&
          Array.isArray(value) &&
          value.length <= 64 &&
          (component.variant === "multipleSelection" || value.length <= 1) &&
          value.every(
            (item) =>
              typeof item === "string" &&
              (component.options as { value: string }[]).some(
                (option) => option.value === item,
              ),
          ))
      )
        session.change(card.surfaceId, id, { value });
    },
    action(id: string) {
      if (
        !disposed &&
        !options.disabled() &&
        object(session.surfaces.get(card.surfaceId)?.get(id)?.checks)
          ?.result !== false &&
        componentDefinition(card, id)?.component === "Button"
      ) {
        const source = componentDefinition(card, id)!.id;
        const queue = pendingActions.get(source) ?? [];
        queue.push(id);
        if (queue.length > 16) queue.shift();
        pendingActions.set(source, queue);
        session.action(card.surfaceId, id);
      }
    },
    resize(width: number) {
      if (!disposed && width > 0 && Number.isFinite(width))
        session.resize(
          card.surfaceId,
          width * a2uiScale,
          widgetMaxHeight * a2uiScale,
        );
    },
    dispose() {
      if (!disposed) {
        disposed = true;
        pendingActions.clear();
        session.dispose();
      }
    },
  };
}
export type GeneratedSession = ReturnType<typeof openGeneratedSession>;
