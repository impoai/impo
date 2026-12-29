import { isAtConversationBottom } from "./chat-message-list/messageListLogic";

export function measuredBottomScroll(
  { scrollHeight, clientHeight, scrollTop }: { scrollHeight: number; clientHeight: number; scrollTop: number },
  following: boolean,
): number | undefined {
  if (!following || !clientHeight) return;
  const bottom = scrollHeight - clientHeight;
  if (!isAtConversationBottom(bottom - scrollTop)) return bottom;
}

export function followsAfterScroll(following: boolean, distance: number, readerMovedUp: boolean): boolean {
  if (isAtConversationBottom(distance)) return true;
  return readerMovedUp ? false : following;
}

export function scrollsUp(key: string, target: EventTarget | null): boolean {
  if (key === "ArrowUp" || key === "PageUp" || key === "Home") return true;
  const closest = (target as Element | null)?.closest;
  return key === " " && !(typeof closest === "function" && closest.call(target, "button, a, input, textarea, select, [contenteditable]"));
}
