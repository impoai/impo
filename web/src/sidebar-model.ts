import { t } from "./i18n/runtime";
import type { DesktopRewindState } from "../../contracts/desktop";
import { rewindCapturing } from "./rewind-controls";
import { reconnectNotice } from "./connectors";

export type SidebarPage = "root" | "more";

export function gadgetsHint(
  gadgets: readonly { online: boolean }[] | undefined,
): string | undefined {
  if (!gadgets) return undefined;
  const online = gadgets.filter((gadget) => gadget.online).length;
  if (online > 0) return t("sidebarModel.online", { count: online });
  if (gadgets.length > 0)
    return t("sidebarModel.gadgetCount", { count: gadgets.length });
  return t("gadgets.setGadget");
}

export interface RewindRow {
  hint: string;
  control?: "start" | "stop";
  busy: boolean;
}

export function rewindRow(
  recorder: Pick<DesktopRewindState, "available" | "status" | "sources"> | undefined,
  desktop: boolean,
): RewindRow {
  const idle = { hint: t("sidebarModel.recordConversation"), busy: false };
  if (!desktop || !recorder?.available) return { ...idle, hint: t("rewind.yourRewindsNotesTranscriptsOne") };
  if (recorder.status === "recording" || recorder.status === "ending")
    return {
      hint: recorder.status === "ending" ? t("driveWriting.saving")
        : t(rewindCapturing(recorder) ? "sidebarModel.recording" : "localRewind.noInput"),
      control: "stop",
      busy: recorder.status === "ending",
    };
  return { hint: recorder.status === "starting" ? t("desktop.rewind.starting") : idle.hint,
    control: "start", busy: recorder.status === "starting" };
}

export function moreMark(momentsNew: boolean, attention: number): boolean {
  return momentsNew || attention > 0;
}

export function moreLabel(momentsNew: boolean, attention: number): string {
  return [
    t("app.more"),
    momentsNew ? t("sidebarModel.newPosts") : "",
    attention > 0 ? reconnectNotice(attention) : "",
  ]
    .filter(Boolean)
    .join(", ");
}

export function matchingTasks<T extends { title: string }>(
  tasks: readonly T[],
  query: string,
): T[] {
  const wanted = query.trim().toLowerCase();
  return wanted
    ? tasks.filter((task) => task.title.toLowerCase().includes(wanted))
    : [...tasks];
}

export type SidebarSwipe = "fromEdge" | "leftward" | "rightward";
export type SwipeDecision = "wait" | "take" | "leave";

export const swipeEdge = 28;
export const swipeThreshold = 10;

export function swipeDecision(
  swipe: SidebarSwipe,
  startX: number,
  dx: number,
  dy: number,
): SwipeDecision {
  if (swipe === "fromEdge" && startX > swipeEdge) return "leave";
  if (Math.max(Math.abs(dx), Math.abs(dy)) < swipeThreshold) return "wait";
  if (Math.abs(dx) <= Math.abs(dy) * 1.3) return "leave";
  return (swipe !== "leftward") === dx > 0 ? "take" : "leave";
}

export const predicted = (translation: number, velocity: number) =>
  translation + velocity * 0.25;

export function settlesOpen(
  width: number,
  translation: number,
  velocity: number,
): boolean {
  return width + predicted(translation, velocity) > width * 0.5;
}

export function goesBack(translation: number, velocity: number): boolean {
  return translation > 110 || predicted(translation, velocity) > 260;
}
