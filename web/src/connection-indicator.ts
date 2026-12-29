export function connectionIndicator({
  listVisible, main, history, disconnected, receiving, reconnecting,
}: {
  listVisible: boolean;
  main: boolean;
  history: boolean;
  disconnected: boolean;
  receiving: boolean;
  reconnecting: boolean;
}) {
  if (listVisible) return;
  const status = disconnected ? "offline" : receiving ? "receiving" : reconnecting ? "reconnecting" : undefined;
  if (!status) return;
  return { status, slot: main && history ? "header" : "pill" } as const;
}
