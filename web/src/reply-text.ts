import type { MessageUsage } from "./api/types";

const QUOTE_LIMIT = 1500;

function count(value: number) {
  if (Math.abs(value) < 1000) return String(value);
  const k = Math.round(value / 100) / 10;
  if (Math.abs(k) < 1000) return `${k.toFixed(1)}k`;
  return `${(Math.round(value / 100_000) / 10).toFixed(1)}M`;
}

/** The Debug usage line under a reply, formatted as contracts/message-actions.md shows. */
export function usageLine(usage: MessageUsage): string {
  const parts = [
    usage.model ?? "",
    `${count(usage.inputTokens)} in${usage.cachedInputTokens ? ` (${count(usage.cachedInputTokens)} cached)` : ""}`,
    `${count(usage.outputTokens)} out${usage.reasoningTokens ? ` (${count(usage.reasoningTokens)} reasoning)` : ""}`,
  ];
  if (usage.credits !== null)
    parts.push(
      `${count(usage.credits)} credit${usage.credits === 1 ? "" : "s"}`,
      `$${(usage.costUsd ?? usage.credits / 100).toFixed(2)}`,
    );
  return parts.filter(Boolean).join(" · ");
}

function graphemes(text: string): string[] {
  return typeof Intl.Segmenter === "function"
    ? Array.from(new Intl.Segmenter().segment(text), (s) => s.segment)
    : Array.from(text);
}

/** Quotes a reply ahead of the existing draft, as iOS and Android Reply do. */
export function replyDraft(quote: string, draft: string): string {
  const characters = graphemes(quote);
  const excerpt = characters
    .slice(0, QUOTE_LIMIT)
    .join("")
    .split(/\r\n|[\n\r\u000B\u000C\u0085\u2028\u2029]/)
    .map((line) => `> ${line}`)
    .join("\n");
  return (
    excerpt + (characters.length > QUOTE_LIMIT ? "\n> …" : "") + "\n\n" + draft
  );
}
