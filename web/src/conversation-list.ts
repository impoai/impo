import { t, interfaceLanguage } from "./i18n/runtime";
import type { Gadget, Task } from "./api/types";

/** Rows per `GET /tasks` page in conversation lists. */
export const CONVERSATION_PAGE_SIZE = 30;

export interface TaskPage {
  tasks: Task[];
  nextCursor?: string | null;
}

export function lastModifiedAt(task: Task): string {
  return (
    task.updatedAt ||
    task.lastRunCompletedAt ||
    task.lastRunStartedAt ||
    task.createdAt
  );
}

/** iOS `lastModifiedLabel`: "Just now", "5m ago", "3h ago", "2d ago", then a relative date. */
export function lastModifiedLabel(task: Task, now = Date.now()): string {
  return relativeTimeLabel(lastModifiedAt(task), now);
}

/** Shared relative wording for conversation changes and Today publication times. */
export function relativeTimeLabel(value: string, now = Date.now()): string {
  const at = Date.parse(value);
  if (!Number.isFinite(at)) return "";
  const seconds = Math.max(0, Math.floor((now - at) / 1000));
  if (seconds < 60) return t("conversationList.justNow");
  if (seconds < 3600) return t("conversationList.minutesAgo", { minutes: Math.floor(seconds / 60) });
  if (seconds < 86_400) return t("conversationList.hoursAgo", { hours: Math.floor(seconds / 3600) });
  if (seconds < 604_800) return t("conversationList.daysAgo", { days: Math.floor(seconds / 86_400) });
  const relative = new Intl.RelativeTimeFormat(interfaceLanguage(), { numeric: "auto" });
  const days = (at - now) / 86_400_000;
  if (days > -31) return relative.format(Math.round(days / 7), "week");
  if (days > -365) return relative.format(Math.round(days / 30.44), "month");
  return relative.format(Math.round(days / 365.25), "year");
}

/**
 * The listed conversations of loaded pages: newest first, without legacy idle rows,
 * gadget conversations, or a row repeated because it moved between page reads.
 */
export function listedConversations(
  pages: TaskPage[],
  gadgets?: Pick<Gadget, "conversation">[],
): Task[] {
  const gadgetTaskIds = new Set(gadgets?.flatMap((gadget) =>
    gadget.conversation ? [gadget.conversation.taskId] : [],
  ));
  const seen = new Set<string>();
  return pages
    .flatMap((page) => page.tasks)
    .filter((task) => {
      if (task.status === "idle" || gadgetTaskIds.has(task.taskId)) return false;
      if (seen.has(task.taskId)) return false;
      seen.add(task.taskId);
      return true;
    });
}
