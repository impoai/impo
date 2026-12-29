import { appendAgentMention, containsAgentMention } from "../../contracts/main-chat-mentions";
import { interfaceLanguage, interfaceNumber, t } from "./i18n/runtime";
import { chineseInterface } from "./i18n/languages";
import type { MessageTrace, MessageUsage } from "./api/types";
import { replyLinksAsLabels } from "./reply-parts";

const QUOTE_LIMIT = 1500;

function count(value: number) {
  if (Math.abs(value) < 1000) return interfaceNumber(value);
  const compact = interfaceNumber(value, { notation: "compact", minimumFractionDigits: 1, maximumFractionDigits: 1 });
  return compact.endsWith("K") ? compact.slice(0, -1) + "k" : compact;
}

/** The Debug usage line under a reply, formatted as contracts/message-actions.md shows. */
export function usageLine(usage: MessageUsage): string {
  const parts = [
    chineseInterface(interfaceLanguage()) ? "" : usage.model ?? "",
    t("replyText.tokensIn", { count: count(usage.inputTokens), cache: usage.cachedInputTokens ? "present" : "absent", cached: count(usage.cachedInputTokens ?? 0) }),
    t("replyText.tokensOut", { count: count(usage.outputTokens), reasoning: usage.reasoningTokens ? "present" : "absent", reason: count(usage.reasoningTokens ?? 0) }),
  ];
  if (usage.credits !== null)
    parts.push(
      t("replyText.credits", { credits: usage.credits, count: count(usage.credits) }),
      interfaceNumber(usage.costUsd ?? usage.credits / 100, { style: "currency", currency: "USD" }),
    );
  return parts.filter(Boolean).join(" · ");
}

export function traceLine(trace: MessageTrace): { text: string; copy: string } {
  return trace.turnId
    ? { text: trace.turnId, copy: trace.turnId }
    : {
        text: t("replyText.notSentRebyteSubmissionid", { submissionId: trace.submissionId }),
        copy: trace.submissionId,
      };
}

export function outgoingTraceLine(trace: MessageTrace | undefined, clientId: string | undefined): { text: string; copy: string } | undefined {
  if (trace?.turnId) return { text: trace.turnId, copy: trace.turnId };
  if (trace) return { text: trace.submissionId, copy: trace.submissionId };
  return clientId ? { text: t("replyText.messageId", { id: clientId }), copy: clientId } : undefined;
}

function graphemes(text: string): string[] {
  return typeof Intl.Segmenter === "function"
    ? Array.from(new Intl.Segmenter().segment(text), (s) => s.segment)
    : Array.from(text);
}

export function replyDraft(quote: string, draft: string, agentName?: string): string {
  const characters = graphemes(quote);
  const excerpt = characters
    .slice(0, QUOTE_LIMIT)
    .join("")
    .split(/\r\n|[\n\r\u000B\u000C\u0085\u2028\u2029]/)
    .map((line) => `> ${line}`)
    .join("\n");
  const mention = agentName && !draft.split("\n").some((line) => !line.startsWith(">") && containsAgentMention(line))
    ? appendAgentMention("", agentName)
    : "";
  return excerpt + (characters.length > QUOTE_LIMIT ? "\n> …" : "") + "\n\n" + mention + draft;
}

export function groupReplyLinkText(reply: string, label: string): string {
  const quote = replyLinksAsLabels(reply).trim();
  return quote ? replyDraft(quote, label) : label;
}
