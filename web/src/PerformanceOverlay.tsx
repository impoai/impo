import { t } from "./i18n/runtime";
import { useEffect, useState } from "react";
import type { DesktopDebugMetrics } from "../../contracts/desktop";
import { useDebugMode, useDebugOverlay } from "./debug-mode";

/** Chromium's non-standard renderer heap reading. */
type HeapMemory = { usedJSHeapSize: number; jsHeapSizeLimit: number };

function megabytes(bytes: number) {
  const mb = bytes / 1_048_576;
  return mb >= 1024 ? t("performanceOverlay.sizeNumber00Gb", { size: mb / 1024 }) : t("performanceOverlay.sizeNumberMb", { size: Math.round(mb) });
}

/**
 * Debug mode's live readout (contracts/internal/debug.md): frames per second and slow frames,
 * this window's JavaScript heap and, on Desktop, every Impo process's memory and the Mac's
 * free and total memory. It sits above the app at the left edge, halfway down, and never
 * takes a click.
 */
export function PerformanceOverlay() {
  const debug = useDebugMode();
  const overlay = useDebugOverlay();
  return debug && overlay ? <Readout /> : null;
}

function Readout() {
  const [fps, setFps] = useState("– fps");
  const [memory, setMemory] = useState<string[]>([]);
  useEffect(() => {
    let frame = 0;
    let frames = 0;
    let slow = 0;
    let since = 0;
    let last = 0;
    const tick = (now: number) => {
      if (!since) since = now;
      // A frame that took longer than two display intervals at 60 Hz dropped at least one.
      if (last && now - last > 33) slow++;
      last = now;
      frames++;
      const elapsed = now - since;
      if (elapsed >= 500) {
        setFps(t("performanceOverlay.frameRate", { fps: Math.round((frames * 1000) / elapsed), slow }));
        frames = 0;
        slow = 0;
        since = now;
      }
      frame = requestAnimationFrame(tick);
    };
    frame = requestAnimationFrame(tick);
    return () => cancelAnimationFrame(frame);
  }, []);
  useEffect(() => {
    let alive = true;
    const read = async () => {
      const heap = (performance as Performance & { memory?: HeapMemory })
        .memory;
      let desktop: DesktopDebugMetrics | undefined;
      try {
        desktop = await window.impoDesktop?.debugMetrics?.();
      } catch {
        desktop = undefined;
      }
      if (!alive) return;
      setMemory(
        [
          desktop &&
            t("performanceOverlay.appValueProcessesProc", { value: megabytes(desktop.appBytes), processes: desktop.processes }),
          desktop &&
            t("performanceOverlay.topLargesttypeOthervalue", { largestType: desktop.largestType, otherValue: megabytes(desktop.largestBytes) }),
          heap &&
            t("performanceOverlay.jsValueOthervalue", { value: megabytes(heap.usedJSHeapSize), otherValue: megabytes(heap.jsHeapSizeLimit) }),
          desktop &&
            t("performanceOverlay.macValueFreeOthervalue", { value: megabytes(desktop.systemFreeBytes), otherValue: megabytes(desktop.systemTotalBytes) }),
        ].filter((line): line is string => !!line),
      );
    };
    void read();
    const timer = setInterval(() => void read(), 500);
    return () => {
      alive = false;
      clearInterval(timer);
    };
  }, []);
  return (
    <pre className="performance-overlay" aria-hidden="true">
      {[fps, ...memory].join("\n")}
    </pre>
  );
}
