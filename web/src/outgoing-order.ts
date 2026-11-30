import type { Message } from "./api/types";

export const displayOrder = (a: Message, b: Message) =>
  a.sequence - b.sequence || (a.role === "user" ? 0 : 1) - (b.role === "user" ? 0 : 1);

export function splitAfterOutgoing(messages: Message[], holdAfter: number | undefined) {
  const shown = [...messages].sort(displayOrder);
  if (holdAfter === undefined) return { listed: shown, held: [] as Message[] };
  return {
    listed: shown.filter((message) => message.sequence <= holdAfter),
    held: shown.filter((message) => message.sequence > holdAfter),
  };
}
