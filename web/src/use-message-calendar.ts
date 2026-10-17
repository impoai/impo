import { useEffect, useState } from "react";
import { localCalendarRevision, nextLocalMidnight } from "./message-time";

/** One calendar clock per mounted conversation; message identity stays unchanged. */
export function useMessageCalendar() {
  const [{ now }, setCalendar] = useState(() => {
    const now = new Date();
    return { now, revision: localCalendarRevision(now) };
  });
  useEffect(() => {
    let timer: ReturnType<typeof setTimeout>;
    const refresh = () => {
      clearTimeout(timer);
      if (document.visibilityState !== "visible") return;
      const current = new Date();
      const revision = localCalendarRevision(current);
      setCalendar((previous) =>
        previous.revision === revision ? previous : { now: current, revision },
      );
      // Browsers have no timezone-change event. Check while open and refresh
      // immediately on foreground; timers can be suspended in background tabs.
      timer = setTimeout(
        refresh,
        Math.min(
          60_000,
          nextLocalMidnight(current).getTime() - current.getTime() + 10,
        ),
      );
    };
    refresh();
    window.addEventListener("focus", refresh);
    window.addEventListener("pageshow", refresh);
    document.addEventListener("visibilitychange", refresh);
    return () => {
      clearTimeout(timer);
      window.removeEventListener("focus", refresh);
      window.removeEventListener("pageshow", refresh);
      document.removeEventListener("visibilitychange", refresh);
    };
  }, []);
  return now;
}
