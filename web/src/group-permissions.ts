import { isManager, type Family } from "./family";
import type { Message } from "./api/types";

const serverMessageId = /^[a-f\d]{8}(?:-[a-f\d]{4}){3}-[a-f\d]{12}$/i;

export function groupPermissions(owner: string | undefined, role: Family["role"] | undefined) {
  const editsAgent = !owner || isManager(role);
  const ownsItem = (author?: { self?: boolean } | null) => !owner || author?.self === true;
  return { editsAgent, ownsItem, managesItem: (author?: { self?: boolean } | null) => editsAgent || ownsItem(author) };
}

export function mayDeleteMainChatMessage(inGroup: boolean, role: Family["role"] | undefined,
  message: Pick<Message, "id" | "role" | "author" | "sequence">) {
  return message.sequence > 0 && serverMessageId.test(message.id) && message.role !== "system" &&
    (!inGroup || isManager(role) || (role === "member" && message.role === "user" && message.author?.self === true));
}
