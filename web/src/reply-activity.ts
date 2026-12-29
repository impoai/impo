import { t } from "./i18n/runtime";
import type { Message, Part } from "./api/types";

const record = (value: unknown): Record<string, unknown> | undefined =>
  value && typeof value === "object"
    ? (value as Record<string, unknown>)
    : undefined;

const oneLine = (value: unknown): string =>
  typeof value === "string" ? value.trim().replace(/\s+/gu, " ") : "";

// Older servers use category titles and put the action summary in detail.
// Specific titles already contain the summary; results and input stay hidden.
function stepSummary(data: Record<string, unknown> | undefined): string {
  const title = oneLine(data?.title);
  const detail = oneLine(data?.detail);
  if (!detail) return title;
  switch (`${data?.kind}:${title.toLowerCase()}`) {
    case "command:run command": {
      const command = String(data?.detail)
        .split(/\r?\n/u)
        .find((line) => line.trim());
      return t("replyActivity.runningValue", { value: oneLine(command) });
    }
    case "tool:use tool":
      return t("replyActivity.usingDetail", { detail });
    case "search:search the web":
      return t("replyActivity.searchingWebDetail", { detail });
    case "reasoning:thinking":
    case "reasoning:thinking…":
    case "note:update":
      return detail;
    default:
      return title;
  }
}

/**
 * The one line shown while a reply runs: the latest step still in progress,
 * else the latest step, else what the text is doing. Mirrors iOS
 * `ReplyActivity`; steps never stack and the line disappears on completion.
 */
export function replyActivity(
  message: Pick<Message, "text" | "parts"> & Partial<Pick<Message, "status">>,
  connectionFallback?: string,
): string {
  const parts: Part[] = message.parts ?? [];
  const steps = parts.filter((part) => part.type === "data-instant-step");
  const waiting = message.status === "waiting_device" || parts.some(
    (part) => part.type === "data-instant-device-request",
  );
  const current =
    [...steps]
      .reverse()
      .find((part) =>
        ["running", "in_progress"].includes(String(record(part.data)?.status)),
      ) ?? steps.at(-1);
  const title = stepSummary(record(current?.data));
  if (title) return title;
  if (waiting) return t("replyActivity.waitingYourConnectedPhone");
  if (connectionFallback) return connectionFallback;
  return t("conversationHistory.thinking");
}
