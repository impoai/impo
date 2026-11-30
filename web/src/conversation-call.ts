/** Call entry points always retain the source conversation (contracts/message-actions.md). */
export function conversationCallTarget({
  mainChat = false,
  taskId,
  name,
  gadgetId,
  gadgetView,
  family = false,
}: {
  mainChat?: boolean;
  taskId?: string | null;
  name: string;
  gadgetId?: string;
  gadgetView?: "device";
  family?: boolean;
}) {
  if (family || (!mainChat && !taskId)) return undefined;
  const params = new URLSearchParams();
  if (!mainChat && taskId) params.set("taskId", taskId);
  params.set("name", name);
  if (gadgetId) params.set("gadget", gadgetId);
  if (gadgetId && gadgetView) params.set("view", gadgetView);
  return {
    taskId: mainChat ? undefined : (taskId ?? undefined),
    name,
    path: `/call?${params}`,
  };
}

export function callReturnPath(
  taskId: string | null,
  gadgetId: string | null,
  gadgetView?: string | null,
) {
  return gadgetId
    ? `/gadgets/${encodeURIComponent(gadgetId)}${gadgetView === "device" ? "?view=device" : ""}`
    : taskId
      ? `/tasks/${encodeURIComponent(taskId)}`
      : "/";
}
