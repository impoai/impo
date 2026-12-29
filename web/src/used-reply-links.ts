import { useCallback, useSyncExternalStore } from "react";

const none: ReadonlySet<string> = new Set();
const used = new Map<string, ReadonlySet<string>>();
const listeners = new Set<() => void>();
const subscribe = (listener: () => void) => {
  listeners.add(listener);
  return () => { listeners.delete(listener); };
};

export const usedReplyLinks = (scope: string) => used.get(scope) ?? none;

export function markReplyLinksUsed(scope: string, messageId: string) {
  used.set(scope, new Set(usedReplyLinks(scope)).add(messageId));
  for (const listener of listeners) listener();
}

export function useUsedReplyLinks(scope: string) {
  const current = useCallback(() => usedReplyLinks(scope), [scope]);
  return useSyncExternalStore(subscribe, current, current);
}
