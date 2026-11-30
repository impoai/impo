import type { FeedTaskSource } from "./api/types";

/** Keep the source in the route so a reload retains the draft and its outbox lane. */
export function taskDraftSource(search: string): FeedTaskSource | undefined {
  const params = new URLSearchParams(search);
  const briefId = params.get("brief"), cardId = params.get("item");
  if (!briefId || !cardId || !/^[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$/i.test(briefId) || !/^[0-9a-f]{24}$/.test(cardId)) return undefined;
  return { briefId, cardId };
}
export function taskDraftPath(source: FeedTaskSource): string {
  return `/tasks/new?${new URLSearchParams({ brief: source.briefId, item: source.cardId })}`;
}
export function taskDraftKey(source?: FeedTaskSource): string {
  return source ? `new-task:${source.briefId}:${source.cardId}` : "new-task";
}
