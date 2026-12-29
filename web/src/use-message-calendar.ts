import { useEffect, useState } from "react";
import { useInterfaceLanguage } from "./i18n/react";
import { localCalendar, nextLocalMidnight } from "./message-time";

/** One calendar clock per mounted conversation; message identity stays unchanged. */
export function useMessageCalendar() {
  const { language } = useInterfaceLanguage();
  const [calendar, setCalendar] = useState(() => localCalendar());
  useEffect(() => {
    let timer: ReturnType<typeof setTimeout>;
    const refresh = () => {
      clearTimeout(timer);
      if (document.visibilityState !== "visible") return;
      const current = localCalendar();
      setCalendar((previous) =>
        previous.revision === current.revision ? previous : current,
      );
      // Browsers have no timezone-change event. Check while open and refresh
      // immediately on foreground; timers can be suspended in background tabs.
      timer = setTimeout(
        refresh,
        Math.min(
          60_000,
          nextLocalMidnight(current.now).getTime() - current.now.getTime() + 10,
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
  }, [language]);
  return calendar;
}
