import { t } from "./i18n/runtime";
import { useState, type MouseEvent, type ReactNode } from "react";
import { Button, ErrorNotice } from "./ui";
import {
  RecordingDot,
  StopRewindDialog,
  bridgeError,
  useDesktopRewind,
} from "./DesktopRewind";
import { rewindRow } from "./sidebar-model";
import { SidebarPageRow } from "./SidebarRows";

export function SidebarRewindRow({
  href,
  label,
  icon,
  selected,
  onClick,
  onStart,
}: {
  href: string;
  label: string;
  icon: ReactNode;
  selected: boolean;
  onClick: (event: MouseEvent<Element>) => void;
  onStart: () => void;
}) {
  const bridge = window.impoDesktop;
  const { state, update } = useDesktopRewind();
  const row = rewindRow(state, !!bridge);
  const [confirming, setConfirming] = useState(false);
  const [error, setError] = useState<unknown>();
  const stop = async () => {
    setConfirming(false);
    setError(undefined);
    try {
      if (bridge) update(await bridge.rewindStop());
    } catch (failure) {
      setError(bridgeError(failure));
    }
  };
  return (
    <>
      <SidebarPageRow
        href={href}
        label={label}
        icon={icon}
        hint={row.hint}
        end={state && <RecordingDot state={state} />}
        selected={selected}
        onClick={onClick}
        testId="sidebar-rewind"
        trailing={
          row.control === "stop" ? (
            <Button
              label={t("desktopRewind.stopRewind")}
              variant="destructive"
              size="sm"
              isDisabled={row.busy}
              data-testid="sidebar-rewind-stop"
              onClick={() => setConfirming(true)}
            >
              {t("sidebarRewind.stop")}
            </Button>
          ) : row.control === "start" ? (
            <Button
              label={t("rewindStart.startRewind")}
              variant="secondary"
              size="sm"
              isLoading={row.busy}
              data-testid="sidebar-rewind-start"
              onClick={onStart}
            >
              {t("sidebarRewind.start")}
            </Button>
          ) : undefined
        }
      />
      {!!error && <ErrorNotice error={error} />}
      {confirming && (
        <StopRewindDialog onClose={() => setConfirming(false)} onStop={stop} />
      )}
    </>
  );
}
