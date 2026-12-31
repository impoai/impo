import { useEffect, useState } from "react";
import { useInfiniteQuery } from "@tanstack/react-query";
import { ApiError } from "./api/client";
import { t } from "./i18n/runtime";
import { useSession } from "./session";
import { Button, Confirm, ErrorNotice, HStack, Loading, TopBar, VStack, dateTime } from "./ui";
import { primeRewindAudio } from "./rewind-player";
import { RewindPlayerDock, useRewindPlayer, useRewindPlayerValue } from "./RewindPlayer";
import { recordingDuration } from "./rewind-reading";

interface SyncedVolume {
  sessionId: string;
  source: "phone" | "watch" | "desktop";
  startedAt: string;
  endedAt: string | null;
  complete: boolean;
}
interface VolumePage { sessions: SyncedVolume[]; nextCursor: string | null }

function SyncedPlayer({ volume }: { volume: SyncedVolume }) {
  const player = useRewindPlayer(volume.sessionId, true);
  const phase = useRewindPlayerValue(player, value => value.phase, "loading");
  useEffect(() => {
    if (!player) return;
    player.attach();
    player.cue(Date.parse(volume.startedAt));
    return () => player.detach();
  }, [player, volume.startedAt]);
  if (phase === "unavailable") return <p className="status attention" role="alert">{t("localRewind.gone")}</p>;
  return player ? <RewindPlayerDock player={player} /> : null;
}

export function SyncedRewinds({ back }: { back: () => void }) {
  const { api, account } = useSession();
  const [playing, setPlaying] = useState<string>();
  const [deleted, setDeleted] = useState<ReadonlySet<string>>(new Set());
  const [failed, setFailed] = useState<string>();
  const [busy, setBusy] = useState(false);
  const query = useInfiniteQuery({
    queryKey: ["synced-rewind-audio", api.scope],
    enabled: !api.owner,
    gcTime: 0,
    retry: false,
    networkMode: "always",
    initialPageParam: "",
    queryFn: async ({ pageParam, signal }) => {
      if (api.owner) throw new Error(t("desktop.main.rewindRecordsOnlyYourOwn"));
      const path = "/listening/device-audio" + (pageParam ? "?" + new URLSearchParams({ cursor: pageParam }) : "");
      const page = await api.get<VolumePage>(path, signal);
      if (!Array.isArray(page.sessions) || page.sessions.some(v => !/^[a-f0-9-]{36}$/i.test(v.sessionId)))
        throw new Error(t("client.requestCouldNotComplete"));
      return page;
    },
    getNextPageParam: (page, _pages, cursor) => page.nextCursor && page.nextCursor !== cursor ? page.nextCursor : undefined,
  });
  if (api.owner) return null;
  const rows = Array.from(new Map(query.data?.pages.flatMap(page => page.sessions.map(row => [row.sessionId, row] as const))).values())
    .filter(row => !deleted.has(row.sessionId));
  const selected = rows.find(row => row.sessionId === playing);
  async function remove(id: string) {
    if (api.owner || busy) return;
    setBusy(true);
    if (playing === id) setPlaying(undefined);
    try {
      const result = await api.response(`/listening/sessions/${encodeURIComponent(id)}/device-audio`, {
        method: "DELETE", signal: AbortSignal.timeout(30_000),
      });
      if (result.status !== 204) throw new Error();
      setDeleted(previous => new Set([...previous, id]));
      setFailed(undefined);
      await window.impoDesktop?.rewindRemoved?.({ account, id }).catch(() => undefined);
    } catch { setFailed(id); }
    finally { setBusy(false); }
  }
  return (
    <>
      <TopBar title={t("localRewind.cloud")} onBack={back} trailing={
        <Button label={t("connections.refresh")} variant="ghost" isLoading={query.isRefetching}
          isDisabled={query.isFetching || busy} onClick={() => { setPlaying(undefined); void query.refetch(); }} />
      } />
      <VStack className="page rewind-reader" gap={5}>
        <p className="muted">{t("localRewind.cloudHint")}</p>
        {query.isPending && <Loading />}
        {query.error && <ErrorNotice error={query.error instanceof ApiError && query.error.status === 404
          ? t("localRewind.oldServer") : query.error}
          retry={() => void (query.isFetchNextPageError ? query.fetchNextPage() : query.refetch())} />}
        {!rows.length && query.isSuccess && !query.hasNextPage && <p>{t("localRewind.cloudEmpty")}</p>}
        {rows.map(row => (
          <VStack as="section" key={row.sessionId} gap={2}>
            <h3>{dateTime(row.startedAt)} · {t(`localRewind.${row.source}` as const)}</h3>
            <p className="muted">{[recordingDuration(row.startedAt, row.endedAt),
              t(row.complete ? "localRewind.full" : "localRewind.partial")].filter(Boolean).join(" · ")}</p>
            <HStack gap={2} wrap="wrap">
              <Button label={t("rewindPlayer.play")} variant={row.sessionId === playing ? "primary" : "secondary"}
                isDisabled={busy || row.sessionId === playing}
                onClick={() => { primeRewindAudio(); setPlaying(row.sessionId); }} />
              <Confirm label={t("localRewind.revoke")} title={t("localRewind.revoke")}
                description={t("localRewind.removeCloud")} isDisabled={busy} action={() => remove(row.sessionId)} />
            </HStack>
            {failed === row.sessionId && <ErrorNotice error={t("localRewind.deleteFailed")} retry={() => void remove(row.sessionId)} />}
          </VStack>
        ))}
        {query.hasNextPage && !query.isFetchNextPageError && <Button label={t("localRewind.more")}
          isLoading={query.isFetchingNextPage} isDisabled={query.isFetching} variant="secondary"
          onClick={() => void query.fetchNextPage()} />}
      </VStack>
      {selected && <SyncedPlayer key={selected.sessionId} volume={selected} />}
    </>
  );
}
