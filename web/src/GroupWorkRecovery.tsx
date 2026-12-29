import { useEffect, useRef, useState } from "react";
import { useQuery } from "@tanstack/react-query";
import { useLocation, useNavigate } from "react-router";
import { CircleAlert } from "lucide-react";
import { t } from "./i18n/runtime";
import { type OwnerContext } from "./family";
import { useActiveOwner } from "./FamilyContext";
import { useAccountRequests } from "./session";
import { useAccountDriveWriting } from "./drive-writing-view";
import { writeInProgress } from "./drive-writing";
import { bridgeError } from "./DesktopRewind";
import { discardGroupChatWork, groupChatWork, restoredGroup, retryGroupChat } from "./group-recovery";
import { revokeChatOwner } from "./api/chat-delivery";
import { forgetGroupRecovery } from "./spaces";
import { useMessageSync } from "./message-sync-view";
import { Button, Confirm, Empty, ErrorNotice, HStack, Page, Row, VStack } from "./ui";

export const GROUP_RECOVERY_PATH = "/group-recovery";

function useLostGroupWork() {
  const { spaces } = useActiveOwner();
  const { api } = useAccountRequests();
  const { entries } = useAccountDriveWriting();
  const groups = Object.entries(spaces.recoveryGroups ?? {});
  const bridge = window.impoDesktop;
  const query = useQuery({
    queryKey: ["group-work", api.account, spaces.recoveryGroups],
    networkMode: "always",
    enabled: groups.length > 0,
    refetchInterval: bridge?.rewindLocalList ? 5000 : false,
    retry: false,
    queryFn: () => Promise.all(groups.map(async ([ownerId, name]) => {
      const scope = { account: api.account, ownerId };
      const chat = groupChatWork(localStorage, api.account, ownerId);
      const rewinds = await bridge?.rewindLocalList?.(scope).catch(() => []);
      return { scope, name: name || t("settings.group"), chat, rewinds: rewinds ?? [] };
    })),
  });
  useEffect(() => {
    if (!groups.length) return;
    const refresh = () => void query.refetch();
    window.addEventListener("storage", refresh);
    window.addEventListener("focus", refresh);
    return () => {
      window.removeEventListener("storage", refresh);
      window.removeEventListener("focus", refresh);
    };
  }, [groups.length, query.refetch]);
  const rows = (query.data ?? []).map((row) => ({
    ...row, files: entries.some((entry) => entry.account === api.account && entry.owner === row.scope.ownerId && writeInProgress(entry)),
  })).filter((row) => row.chat.queued.length || row.chat.drafts || row.files || row.rewinds.length);
  return { rows, query, tracked: groups.length > 0 };
}

export function GroupWorkLink() {
  const { rows } = useLostGroupWork();
  return rows.length > 0 ? <Row title={t("groupRecovery.title")} icon={CircleAlert} href={GROUP_RECOVERY_PATH} /> : null;
}

export function GroupWorkRecovery({ allowRetry = true }: { allowRetry?: boolean }) {
  const { rows, query, tracked } = useLostGroupWork();
  const { api, cache } = useAccountRequests();
  const { store } = useAccountDriveWriting();
  const { cacheForOwner, keep, keepMemberships, switchTo } = useActiveOwner();
  const sync = useMessageSync();
  const navigate = useNavigate();
  const { key } = useLocation();
  const bridge = window.impoDesktop;
  const [retrying, setRetrying] = useState<string>();
  const [error, setError] = useState<unknown>();
  const active = useRef(false);
  useEffect(() => {
    active.current = true;
    return () => { active.current = false; };
  }, []);

  async function retry(row: typeof rows[number]) {
    if (retrying) return;
    const ownerId = row.scope.ownerId;
    setRetrying(ownerId);
    setError(undefined);
    try {
      const { contexts } = await api.get<{ contexts: OwnerContext[] }>("/contexts");
      api.controller.signal.throwIfAborted();
      const group = restoredGroup(contexts, ownerId);
      if (!group) {
        setError(t("groupRecovery.stillUnavailable", { name: row.name }));
        return;
      }
      await retryGroupChat(api, group);
      for (const item of row.rewinds) {
        await bridge?.rewindLocalRetry?.({ ...row.scope, id: item.id }).catch((failure) => { throw bridgeError(failure); });
      }
      api.controller.signal.throwIfAborted();
      if (row.files) await store?.resumeOwner(ownerId);
      else store?.releaseOwner(ownerId);
      api.controller.signal.throwIfAborted();
      keepMemberships(contexts);
      cache.setQueryData(["family", "contexts"], { contexts });
      sync?.joined(ownerId);
      void cacheForOwner?.(ownerId).invalidateQueries();
      keep((spaces) => forgetGroupRecovery(spaces, ownerId));
      if (active.current) {
        switchTo(ownerId);
        navigate("/", { replace: true });
      }
    } catch (failure) {
      if (!api.controller.signal.aborted) setError(failure);
    } finally {
      setRetrying(undefined);
      void query.refetch();
    }
  }

  return <Page title={t("groupRecovery.title")} description={t("groupRecovery.description")}
    onBack={() => key === "default" ? navigate("/", { replace: true }) : navigate(-1)}>
    {error != null && <ErrorNotice error={error} />}
    {query.error && <ErrorNotice error={query.error} retry={() => void query.refetch()} />}
    {!rows.length && (!tracked || query.isSuccess) && <Empty title={t("groupRecovery.empty")} body={t("groupRecovery.emptyDetail")} />}
    {rows.map((row) => <VStack key={row.scope.ownerId} gap={2}>
      <strong>{t("groupRecovery.waitingFrom", { name: row.name })}</strong>
      <small className="muted">{[
        row.chat.queued.length || row.chat.drafts ? t("groupRecovery.messages") : "",
        row.files ? t("groupRecovery.files") : "",
        row.rewinds.length ? t("app.rewind") : "",
      ].filter(Boolean).join(" · ")}</small>
      <HStack gap={2} wrap="wrap">
        <Confirm title={t("groupRecovery.deleteTitle", { name: row.name })}
          description={t("groupRecovery.deleteDescription")} triggerVariant="secondary" isDisabled={!!retrying}
          action={async () => {
            api.controller.signal.throwIfAborted();
            revokeChatOwner(api, row.scope.ownerId);
            await discardGroupChatWork(api.account, row.scope.ownerId);
            if (row.files) await store?.deleteOwnerDrafts(row.scope.ownerId);
            for (const item of row.rewinds) {
              await bridge?.rewindLocalDelete?.({ ...row.scope, id: item.id }).catch((failure) => { throw bridgeError(failure); });
            }
            api.controller.signal.throwIfAborted();
            store?.releaseOwner(row.scope.ownerId);
            keep((spaces) => forgetGroupRecovery(spaces, row.scope.ownerId));
            setError(undefined);
            void query.refetch();
          }} />
        {allowRetry && <Button label={t("app.retry")} variant="secondary" isLoading={retrying === row.scope.ownerId}
          isDisabled={!!retrying} onClick={() => void retry(row)} />}
      </HStack>
    </VStack>)}
  </Page>;
}
