import type { MarkSession, SpaceUnread } from "./read-state-logic";
import type { SyncSpace } from "./api/message-sync-types";

export function syncedUnread(
  inventory: readonly SyncSpace[],
  spaces: readonly SpaceUnread[],
  sessions: readonly MarkSession[],
) {
  const ordered = [...inventory].sort((a, b) => Number(b.kind === "personal") - Number(a.kind === "personal"));
  const allowed = new Set(inventory.map((space) => space.ownerId.toLowerCase()));
  return {
    spaces: ordered.map(({ ownerId, unreadCount }) => {
      const previous = spaces.find((space) => space.ownerId.toLowerCase() === ownerId.toLowerCase());
      return { ...previous, ownerId, chatUnread: unreadCount, todayNew: previous?.todayNew ?? false };
    }),
    sessions: [
      ...sessions.filter((row) => (row.place ?? (row.taskId === null ? "mainChat" : "conversation")) !== "mainChat" &&
        !!row.ownerId && allowed.has(row.ownerId.toLowerCase())),
      ...inventory.flatMap(({ ownerId, conversationId, unreadCount }): MarkSession[] => conversationId ? [{
        ownerId, sessionId: conversationId, unreadCount, taskId: null, place: "mainChat",
      }] : []),
    ],
  };
}
