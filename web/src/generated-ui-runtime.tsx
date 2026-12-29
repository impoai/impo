import { t } from "./i18n/runtime";
import { createRoot } from "react-dom/client";
import { flushSync } from "react-dom";
import type { Measurement, Runtime } from "@impoai/agenui-web";
import wasmURL from "@impoai/agenui-web/agenui.wasm?url";
import { VStack } from "./ui";
import { GeneratedControl } from "./generated-ui-components";
import { a2uiScale } from "./generated-ui-session";
import { nativeComponentNames } from "../../contracts/generated-ui/catalog";
import { nativeTheme, nativeTokens } from "../../contracts/generated-ui/appearance";

function createMeasurements() {
  // The inert host inherits the document theme, as Astryx's detached portals do.
  const host = document.createElement("section");
  host.className = "generated-measurement";
  host.inert = true;
  host.setAttribute("aria-hidden", "true");
  document.body.append(host);
  const root = createRoot(host, { identifierPrefix: "generated-measure-" });
  const measure: Measurement = (_type, node, bounds) => {
    if (node.component === "ImpoHTML")
      return { width: bounds.width, height: Number(node.height) * a2uiScale };
    if (["Image", "Video", "Carousel", "Icon", "Chart"].includes(node.component)) {
      return {
        width: Number.isFinite(bounds.width) ? bounds.width : 600,
        height: node.component === "Icon" ? 48 : node.component === "Chart" ? 640 : 360,
      };
    }
    const available = Number.isFinite(bounds.width)
      ? Math.max(0, bounds.width / a2uiScale)
      : undefined;
    // Called on the core's asynchronous queue, outside a React lifecycle.
    // Measure the real Astryx view synchronously for Yoga.
    flushSync(() =>
      root.render(
        <VStack
          gap={0}
          className="generated-measured-content"
          style={{
            width: bounds.widthMode === 1 ? available : "max-content",
            maxWidth: bounds.widthMode === 2 ? available : undefined,
          }}
        >
          <GeneratedControl node={node} measuring />
        </VStack>,
      ),
    );
    const rect = host.firstElementChild!.getBoundingClientRect();
    const constrain = (size: number, limit: number, mode: number) =>
      mode === 1 ? limit : mode === 2 ? Math.min(size, limit) : size;
    return {
      width: constrain(rect.width * a2uiScale, bounds.width, bounds.widthMode),
      height: constrain(
        rect.height * a2uiScale,
        bounds.height,
        bounds.heightMode,
      ),
    };
  };
  return {
    measure,
    dispose() {
      root.unmount();
      host.remove();
    },
  };
}

type Shared = { runtime: Runtime; dispose: () => void };
let pending: Promise<Shared> | undefined;
let users = 0;
let currentTheme: "light" | "dark" | undefined;

async function loadRuntime() {
  const [binary, sdk] = await Promise.all([
    fetch(wasmURL, {
      signal: AbortSignal.timeout(15000),
      credentials: "omit",
    }).then((response) => {
      if (!response.ok)
        throw new Error(t("generatedUISurface.thisInteractiveContentCouldNot"));
      return response.arrayBuffer();
    }),
    import("@impoai/agenui-web"),
  ]);
  return sdk.createRuntime({ wasmBinary: new Uint8Array(binary) });
}

/** Share one Wasm heap across cards; sessions keep their own data and actions. */
export async function acquireGeneratedRuntime() {
  users++;
  const promise = (pending ??= loadRuntime().then((runtime) => {
    runtime.loadTheme({ default: nativeTheme });
    runtime.loadTokens(nativeTokens);
    const measurements = createMeasurements();
    for (const type of [
      ...nativeComponentNames.filter(
        (name) =>
          ![
            "Column",
            "Row",
            "List",
            "Card",
            "Tabs",
            "Modal",
            "Button",
          ].includes(name),
      ),
      "ImpoHTML",
    ])
      runtime.registerMeasurement(type, measurements.measure);
    return {
      runtime,
      dispose() {
        runtime.dispose();
        measurements.dispose();
      },
    };
  }));
  let shared: Shared;
  try {
    shared = await promise;
  } catch (error) {
    users--;
    if (pending === promise) pending = undefined;
    throw error;
  }
  let released = false;
  return {
    runtime: shared.runtime,
    theme(mode: "light" | "dark") {
      if (!released && mode !== currentTheme) {
        currentTheme = mode;
        shared.runtime.setTheme(mode);
      }
    },
    release() {
      if (released) return;
      released = true;
      users--;
      // Unmount the measurement root after the owner's React cleanup completes.
      queueMicrotask(() => {
        if (!users && pending === promise) {
          pending = undefined;
          currentTheme = undefined;
          shared.dispose();
        }
      });
    },
  };
}
