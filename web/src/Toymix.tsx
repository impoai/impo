import { useCallback, useEffect, useRef, useState } from "react";
import { useLoadMore } from "./SidebarConversations";
import { GroupWorkNotice } from "./GroupWorkNotice";
import { Dice5, ArrowUpRight, Play } from "lucide-react";
import { Spinner } from "@astryxdesign/core/Spinner";
import { useSession, useProfile } from "./session";
import { useMessageSync, useMessageSyncState } from "./message-sync-view";
import { sameGap, syncPageSize, validMessage, type StoredSpace, type SyncGap, type SyncHistory } from "./api/message-sync-types";
import { useActiveOwner, useOpenGroupWork, useSpaceLook } from "./FamilyContext";
import { mainChatPreview } from "./main-chat-preview";
import { gameName, MiniGameDialog } from "./MiniGameMessage";
import type { GameLaunch } from "./mini-game";
import { playsHere, toymixPage, useToymixCards } from "./toymix-cards";
import { latestGames, sharedGames, type ToymixShare } from "./toymix-shares";
import { Button, HStack, VStack } from "./ui";
import { t } from "./i18n/runtime";

function SharedGame({ entry, group, play, disabled }: {
  entry: ToymixShare; group: string; play: (url?: string) => void; disabled: boolean;
}) {
  const card = useToymixCards([entry.game]).get(entry.game);
  const internal = entry.kind || (!disabled && entry.link && playsHere(entry.link, card));
  const title = card?.title ?? entry.title ?? gameName(entry.game) ??
    (entry.game.startsWith("u-") ? t("circle.toymix") : entry.game.replaceAll("-", " "));
  const label = t(entry.kind === "invite" ? "miniGame.join" : entry.kind === "replay" ? "miniGame.inviteGroup" :
    internal ? "miniGame.play" : "circle.gameOpen");
  const notice = entry.kind && t(entry.kind === "score" ? "miniGame.soloNotice" : entry.kind === "replay" ? "miniGame.invite" : "miniGame.here", { group });
  return <HStack as="li" className="circle-game" vAlign="center" gap={3} paddingBlock={3} wrap="wrap">
    <HStack className="game-cover" hAlign="center" vAlign="center" aria-hidden>
      {card?.cover ? <img src={card.cover} alt="" /> : <Dice5 />}
    </HStack>
    <VStack className="circle-game-copy" gap={1}>
      <strong dir="auto">{title}</strong>
      {notice && <small>{notice}</small>}
    </VStack>
    {internal
      ? <Button label={label} icon={<Play />} aria-label={label + " · " + title} variant="primary"
        onClick={() => play(card?.url)} isDisabled={disabled} />
      : <Button label={label} icon={<ArrowUpRight />} aria-label={label + " · " + title}
        href={entry.link && toymixPage(entry.link, card)} target="_blank" rel="noreferrer noopener" />}
  </HStack>;
}

function Earlier({ load }: { load: () => void }) {
  const ref = useLoadMore(load, 0, "0px");
  return <VStack ref={ref} hAlign="center"><Button variant="ghost" label={t("circle.older")} onClick={load} /></VStack>;
}

interface Shelf {
  games: ToymixShare[];
  gap?: SyncGap;
  conversation?: string;
}

function Games({ space, legacy, revision }: { space?: StoredSpace; legacy: boolean; revision: number }) {
  const { api } = useSession();
  const sync = useMessageSync();
  const { spaces } = useActiveOwner();
  const { locked } = useOpenGroupWork();
  const profile = useProfile().data;
  const look = useSpaceLook();
  const group = look.kind === "family" ? look.name || t("settings.group") : t("settings.group");
  const canPlay = !locked && mainChatPreview(profile, spaces.families[api.owner!.toLowerCase()] ?? {});
  const [playing, setPlaying] = useState<GameLaunch>();
  const close = useCallback(() => setPlaying(undefined), []);
  const [shelf, setShelf] = useState<Shelf>();
  const [attempt, setAttempt] = useState(0);
  const [failed, setFailed] = useState(false);
  const [pending, setPending] = useState(true);
  const [emptyPages, setEmptyPages] = useState(0);
  const earlier = useRef<SyncGap | undefined>(undefined);
  const loaded = useRef<Shelf | undefined>(undefined);
  const read = useCallback((gap?: SyncGap) => {
    earlier.current = gap;
    setFailed(false);
    setPending(true);
    setAttempt((n) => n + 1);
  }, []);
  useEffect(() => {
    const controller = new AbortController();
    const { signal } = controller;
    const prior = loaded.current;
    const gap = earlier.current;
    async function fetchShelf(): Promise<Shelf | undefined> {
      if (legacy) {
        const before = gap?.beforeSequence;
        const query = new URLSearchParams({ limit: String(syncPageSize) });
        if (before) query.set("beforeSequence", String(before));
        const page = await api.get<SyncHistory>("/conversation?" + query, signal);
        if (!Array.isArray(page.messages) || !page.messages.every(validMessage) || page.taskId ||
            (prior?.conversation && page.conversationId !== prior.conversation) ||
            (page.hasMore && (!Number.isSafeInteger(page.nextBeforeSequence) || page.nextBeforeSequence <= 0 ||
              page.nextBeforeSequence >= (before ?? Number.MAX_SAFE_INTEGER)))) throw new Error(t("circle.gameError"));
        return {
          games: latestGames([...(before ? prior?.games ?? [] : []), ...page.messages.flatMap(sharedGames)]),
          gap: page.hasMore ? { afterSequence: 0, beforeSequence: page.nextBeforeSequence } : undefined,
          conversation: page.conversationId,
        };
      }
      if (!space || !sync) return;
      if (gap && space.gaps.some((item) => sameGap(item, gap)) && !await sync.fill(space, gap)) throw new Error(t("circle.gameError"));
      if (signal.aborted) return;
      const result = await sync.collect(space, sharedGames, signal);
      if (result) return { games: latestGames(result.rows), gap: result.gap };
    }
    void fetchShelf().then((next) => {
      if (signal.aborted) return;
      if (!next || (gap && gap.beforeSequence === next.gap?.beforeSequence && gap.afterSequence === next.gap.afterSequence))
        throw new Error(t("circle.gameError"));
      if (gap) setEmptyPages((n) => next.games.length > (prior?.games.length ?? 0) ? 0 : n + 1);
      earlier.current = undefined;
      loaded.current = next;
      setShelf(next);
      setFailed(false);
    }).catch(() => {
      if (!signal.aborted) setFailed(true);
    }).finally(() => {
      if (!signal.aborted) setPending(false);
    });
    return () => controller.abort();
  }, [api, sync, space, legacy, revision, attempt]);
  const more = useCallback(() => read(shelf?.gap), [read, shelf?.gap]);
  return <VStack as="section" gap={4} className="page circle-games" data-testid="group.toymix">
    <h2>{t("circle.toymix")}</h2>
    {locked && <GroupWorkNotice />}
    {shelf?.games.length ? <VStack as="ul" gap={0} className="circle-game-list">
      {shelf.games.map((entry) => <SharedGame key={entry.game} entry={entry} group={group} disabled={!canPlay}
        play={(url) => { if (canPlay) setPlaying({ game: entry.game, id: entry.id, kind: entry.kind ?? "toymix", scope: api.scope, url }); }} />)}
    </VStack> : !pending && !failed && <VStack className="circle-games-empty" gap={2} hAlign="center" padding={5}>
      <img src="/app/assets/toymix-mark.png" alt="" />
      <h3>{t("circle.none")}</h3>
      <p>{t("circle.share")}</p>
    </VStack>}
    <VStack hAlign="center" gap={2}>
      {failed ? <>
        <small role="alert">{t("circle.gameError")}</small>
        <Button label={t("circle.retry")} onClick={() => read(earlier.current)} />
      </> : pending ? <HStack gap={2} vAlign="center" role="status"><Spinner size="sm" /><small>{t("circle.gameLoading")}</small></HStack>
        : shelf?.gap && (emptyPages >= 5
          ? <Button label={t("circle.older")} onClick={() => { setEmptyPages(0); more(); }} />
          : <Earlier load={more} />)}
    </VStack>
    {playing && playing.scope === api.scope && canPlay &&
      <MiniGameDialog key={playing.id} api={api} launch={playing} group={group} close={close} />}
  </VStack>;
}

export default function Toymix() {
  const { api, fixture } = useSession();
  const sync = useMessageSync();
  const { phase, revision } = useMessageSyncState();
  const space = sync?.space(api.owner);
  const legacy = !!fixture || phase === "unsupported";
  if (!api.owner) return null;
  if (!legacy && !space) return <VStack className="page" hAlign="center" gap={2} role="status">
    {phase === "opening" || phase === "syncing" ? <Spinner /> : <>
      <small>{t("circle.gameError")}</small><Button label={t("circle.retry")} onClick={() => sync?.wake()} />
    </>}
  </VStack>;
  return <Games key={JSON.stringify([api.scope, space?.membershipId, space?.conversationId, legacy])}
    space={space} legacy={legacy} revision={revision} />;
}
