import { t } from "./i18n/runtime";
import { useEffect, useState } from "react";
import { Volume2, VolumeX } from "lucide-react";
import { Button } from "./ui";
import { autoRead, autoReadNotice, useAutoRead } from "./auto-read";
import { stopReading, unlockAudio } from "./read-aloud";

/**
 * Main Chat's speaker switch (contracts/message-actions.md, Auto read): off is the quiet `volume-x`,
 * on is `volume-2` on the selected (forest) circle. A tap flips it and says so for about two seconds.
 */
export function AutoReadSwitch() {
  const on = useAutoRead();
  const [notice, setNotice] = useState<string>();
  useEffect(() => {
    if (!notice) return;
    const timer = setTimeout(() => setNotice(undefined), 2000);
    return () => clearTimeout(timer);
  }, [notice]);
  return (
    <span className="auto-read">
      <Button
        className="auto-read-switch"
        label={t("autoReadSwitch.readRepliesAloud")}
        aria-pressed={on}
        icon={on ? <Volume2 /> : <VolumeX />}
        isIconOnly
        variant="ghost"
        onClick={() => {
          const next = !on;
          // Inside this tap, so the browser lets a later reply play without one.
          if (next) unlockAudio();
          else stopReading();
          autoRead.setEnabled(next);
          setNotice(autoReadNotice(next));
        }}
      />
      <span role="status" className={notice ? "auto-read-notice" : "visually-hidden"}>
        {notice ?? ""}
      </span>
    </span>
  );
}
