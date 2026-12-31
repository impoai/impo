import type { DesktopRewindState } from "../../contracts/desktop";

export function rewindCapturing(state?: Pick<DesktopRewindState, "status" | "sources">) {
  return state?.status === "recording" &&
    (!state.sources || state.sources.microphone === "on" || state.sources.systemAudio === "on");
}

export function rewindShortcutAction(status: DesktopRewindState["status"] | undefined) {
  if (status === "starting") return "starting";
  return status === "recording" || status === "ending" ? "live" : "start";
}

export function rewindClock(state: Pick<DesktopRewindState, "plannedEndAt" | "startedAt">, now: number) {
  const end = Date.parse(state.plannedEndAt ?? "");
  const start = Date.parse(state.startedAt ?? "");
  const seconds = Math.max(0,
    Number.isFinite(end) ? Math.ceil((end - now) / 1000)
      : Number.isFinite(start) ? Math.floor((now - start) / 1000) : 0);
  const hours = Math.floor(seconds / 3600);
  const minutes = Math.floor(seconds / 60) % 60;
  const part = (value: number) => String(value).padStart(2, "0");
  return hours ? `${hours}:${part(minutes)}:${part(seconds % 60)}` : `${minutes}:${part(seconds % 60)}`;
}
