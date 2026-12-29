import { createContext, useContext, useEffect, useState } from "react";
import { chatStorageBytes } from "./api/conversation-cache";
import { downloadBytes } from "./api/download-cache";
import type { DesktopLocalStorage } from "./desktop-local-storage";
import { formatChatFileSize } from "./file-types";
import { interfaceLanguage, t } from "./i18n/runtime";
import { useMessageSync } from "./message-sync-view";
import { useSession } from "./session";
import { Button, ConfirmDialog, ErrorNotice, HStack, VStack } from "./ui";

export const LocalStorageActions = createContext<{
  clearFiles: () => Promise<void>;
  resetChats: () => Promise<void>;
} | null>(null);

async function measure(account: string, syncBytes: Promise<number>) {
  const desktop = window.impoDesktop as Partial<DesktopLocalStorage> | undefined;
  const [legacyChat, files, estimate, rewind, syncedChat] = await Promise.all([
    chatStorageBytes(account),
    downloadBytes(account),
    navigator.storage?.estimate?.().catch(() => undefined),
    desktop?.localRewindBytes?.().catch(() => undefined),
    syncBytes,
  ]);
  const chat = legacyChat + syncedChat;
  const other = Math.max(0, (estimate?.usage ?? 0) - chat - files) + (rewind ?? 0);
  return { chat, files, other, total: chat + files + other };
}

export function StorageSettings() {
  const { account } = useSession();
  const actions = useContext(LocalStorageActions);
  const messageSync = useMessageSync();
  const [sizes, setSizes] = useState<Awaited<ReturnType<typeof measure>>>();
  const [error, setError] = useState<unknown>();
  const [confirm, setConfirm] = useState<"clearFiles" | "resetChats">();
  const [note, setNote] = useState<typeof confirm>();
  const [working, setWorking] = useState<typeof confirm>();
  const [failure, setFailure] = useState<unknown>();
  const [revision, refresh] = useState(0);
  useEffect(() => {
    let active = true;
    setError(undefined);
    void measure(account, messageSync?.bytes() ?? Promise.resolve(0)).then((value) => { if (active) setSizes(value); }, (failure) => { if (active) setError(failure); });
    return () => { active = false; };
  }, [account, messageSync, revision]);
  const clear = confirm === "clearFiles";
  const clearLabel = t("storage.clearFiles");
  const resetLabel = t("storage.resetChat");
  const locale = interfaceLanguage();

  return <VStack gap={4}>
    <VStack gap={1}>
      <strong>{sizes ? t("storage.approximate", { size: formatChatFileSize(sizes.total, locale) }) : error ? "—" : t("storage.calculating")}</strong>
      <small className="muted">{t("storage.deviceData")}</small>
    </VStack>
    {!!error && <ErrorNotice error={error} retry={() => refresh((current) => current + 1)} />}
    <VStack className="settings-list-group" gap={0}>
      {([
        [t("storage.chat"), t("storage.chatDetail"), sizes?.chat],
        [t("storage.files"), t("storage.filesDetail"), sizes?.files],
        [t("storage.other"), t(window.impoDesktop ? "storage.otherMac" : "storage.otherDetail"), sizes?.other],
      ] as const).map(([title, detail, bytes]) =>
        <HStack key={title} padding={3} gap={3} hAlign="between" vAlign="center">
          <VStack gap={1}>
            <strong>{title}</strong>
            <small className="muted">{detail}</small>
          </VStack>
          <span style={{ whiteSpace: "nowrap" }}>{bytes === undefined ? "—" : formatChatFileSize(bytes, locale)}</span>
        </HStack>)}
    </VStack>
    <HStack gap={2} wrap="wrap">
      <Button variant="secondary" label={clearLabel} isLoading={working === "clearFiles"} isDisabled={!!working}
        onClick={() => setConfirm("clearFiles")} />
      <Button variant="secondary" className="settings-signout" label={resetLabel} isLoading={working === "resetChats"} isDisabled={!!working}
        onClick={() => setConfirm("resetChats")} />
    </HStack>
    {note && <small role="status" className="muted">{t(note === "clearFiles" ? "storage.filesCleared" : "storage.chatReset")}</small>}
    {!!failure && <ErrorNotice error={failure} />}
    <ConfirmDialog open={!!confirm} onOpenChange={(open) => { if (!open) setConfirm(undefined); }}
      title={clear ? clearLabel : resetLabel} label={clear ? clearLabel : resetLabel}
      description={t(clear ? "storage.confirmFiles" : "storage.confirmChat")}
      action={async () => {
        if (!actions || !confirm || working) return;
        const chosen = confirm;
        setNote(undefined);
        setFailure(undefined);
        setWorking(chosen);
        void actions[chosen]().then(() => setNote(chosen), setFailure).finally(() => {
          setWorking(undefined);
          refresh((current) => current + 1);
        });
      }} />
  </VStack>;
}
