import { useSyncExternalStore } from "react";
import { Spinner } from "@astryxdesign/core/Spinner";
import { t } from "./i18n/runtime";
import { Button, HStack } from "./ui";

export type ChatConnectionStatus = "offline" | "receiving" | "reconnecting";
type Shown = { status: ChatConnectionStatus; reload: () => void };

let current: Shown | undefined;
const listeners = new Set<() => void>();
const notify = () => { for (const listener of listeners) listener(); };
const subscribe = (listener: () => void) => {
  listeners.add(listener);
  return () => { listeners.delete(listener); };
};

export function showChatHeaderStatus(next: Shown): () => void {
  current = next;
  notify();
  return () => {
    if (current !== next) return;
    current = undefined;
    notify();
  };
}

export function useChatHeaderStatus() {
  return useSyncExternalStore(subscribe, () => current, () => undefined);
}

export function ChatHeaderStatusText({ status, reload }: Shown) {
  if (status === "offline") return <Button className="chat-header-status-button" label={t("spacesPage.notConnected")}
    tooltip={t("chat.reload")} variant="ghost" size="sm" onClick={reload} />;
  return <HStack gap={1} vAlign="center" role="status">
    <Spinner size="sm" aria-hidden="true" />
    <small>{t(status === "receiving" ? "chat.receivingChatMessages" : "chat.reconnecting")}</small>
  </HStack>;
}

export function ChatConnectionLine({ status, reload, slow }: Shown & { slow?: boolean }) {
  return <HStack className="connection-status" gap={2} vAlign="center" role="status">
    {status === "offline" ? <>
      <small>{t("chat.canTReachImpo")}</small>
      <Button label={t("chat.reload")} variant="ghost" size="sm" onClick={reload} />
    </> : <>
      <Spinner size="sm" aria-hidden="true" />
      <small>{t(status === "receiving" ? "chat.receivingChatMessages" : slow ? "chat.reconnectHelp" : "chat.reconnecting")}</small>
      {slow && <Button label={t("app.tryAgain")} variant="ghost" size="sm" onClick={reload} />}
    </>}
  </HStack>;
}
