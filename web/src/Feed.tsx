import { interfaceLanguage, t } from "./i18n/runtime";
import { useInFamily, useOpenGroupWork, useSpaceLine } from "./FamilyContext";
import { taskDraftPath } from "./task-draft";
import { Fragment, useEffect, useRef, useState, type ComponentProps } from "react";
import { useLocation, useNavigate } from "react-router";
import { DropdownMenu } from "@astryxdesign/core/DropdownMenu";
import { usePageWork } from "./page-activity";
import { useVisitSnapshot } from "./page-visits";
import { ShareDialog } from "./ShareDialog";
import {
  useInfiniteQuery,
  useQuery,
  useQueryClient,
  type InfiniteData,
} from "@tanstack/react-query";
import {
  CalendarDays,
  Copy,
  Printer,
  Ellipsis,
  Share,
  Quote,
  SlidersHorizontal,
  SunMedium,
  Trash2,
} from "lucide-react";
import {
  TopBar,
  VStack,
  HStack,
  Button,
  Empty,
  Loading,
  ErrorNotice,
  Dialog,
  DialogHeader,
  DialogBody,
  ConfirmDialog,
  DateInput,
  Text,
} from "./ui";
import { useAccountRequests, useSession } from "./session";
import type { Brief, FeedCard, FeedAction } from "./api/types";
import { safeHTTPS } from "./api/client";
import { Markdown } from "./content";
import { LinkedText } from "./MessageText";
import { SettingsLink } from "./SettingsLink";
import { spaceSettingsRoute } from "./wide-navigation";
import {
  useMarkTodayRead,
  useReadState,
  useRefreshReadState,
} from "./read-state";
import {
  forwardItems,
  itemKey,
  itemStates,
  withItem,
  withStar,
} from "./feed-items";
import {
  briefIsNew,
  todayReadTarget,
  type TodayPosition,
} from "./read-state-logic";
import { featureNames } from "./feature-names";
import { briefListPath, cardMedia, momentGame, MOMENTS_CARD_VERSION, printMomentPost } from "./moments";
import { MomentsGameCover, MomentsMedia } from "./MomentsMedia";
import { MomentGameDialog, type MomentGameLaunch } from "./MomentGame";
import { MomentsCardFooter, MomentsPostHeader } from "./MomentsPost";
import { useConnectors } from "./connectors";

const briefStatusTitle = (status: string) =>
  status === "withdrawn"
    ? t("feed.thisPostNoLongerAvailable")
    : status === "failed"
      ? t("feed.thisPostCouldnTBe")
      : t("feed.yourPostTakingShape");
const briefStatusDetail = (status: string) =>
  status === "withdrawn"
    ? t("feed.sourceWasRemovedOrChanged")
    : status === "failed"
      ? t("feed.yourEarlierPostsAreStill")
      : t("feed.youCanCloseAppWill");

type FeedPage = { briefs: Brief[]; nextCursor: string | null };
const feedKey = ["feed"] as const;

const localToday = () => {
  const now = new Date();
  return `${now.getFullYear()}-${String(now.getMonth() + 1).padStart(2, "0")}-${String(now.getDate()).padStart(2, "0")}`;
};

const momentsDay = (date: string) =>
  new Date(`${date}T12:00:00`).toLocaleDateString(interfaceLanguage(), { month: "long", day: "numeric", year: "numeric" });

export default function Feed() {
  const feed = useRef<HTMLDivElement>(null);
  const space = useSpaceLine();
  const group = useInFamily();
  const { locked } = useOpenGroupWork();
  const { api } = useSession();
  const { api: accountApi } = useAccountRequests();
  const [playing, setPlaying] = useState<MomentGameLaunch>();
  const navigate = useNavigate();
  const location = useLocation();
  const post = new URLSearchParams(location.search).get("post");
  const postKey = ["feed-notice", post] as const;
  const opened = useRef<string>(undefined);
  const pageWork = usePageWork();
  const cache = useQueryClient();
  const [source, setSource] = useState<{ title: string; text?: string } | null>(
    null,
  );
  const [error, setError] = useState<unknown>();
  // Checklist toggles not yet answered, by item: the value the user chose and the send queue.
  const wanted = useRef(new Map<string, boolean>());
  const sending = useRef(
    new Map<string, { last: Promise<void>; waiting: number }>(),
  );
  const knownBriefs = () =>
    cache
      .getQueriesData<InfiniteData<FeedPage>>({ queryKey: feedKey })
      .flatMap(([, data]) => data?.pages.flatMap((p) => p.briefs) ?? [])
      .concat(cache.getQueryData<Brief[]>(postKey) ?? []);
  const [filterDate, setFilterDate] = useState<string>();
  const [choosingDate, setChoosingDate] = useState(false);
  const query = useInfiniteQuery({
    queryKey: [...feedKey, filterDate ?? ""],
    initialPageParam: "",
    queryFn: async ({ pageParam, signal }) => {
      const page = await api.get<FeedPage>(
        briefListPath({ limit: 10, cursor: pageParam || undefined, date: filterDate }),
        signal,
      );
      // A read that started before a checklist write landed must not undo it.
      return {
        ...page,
        briefs: forwardItems(knownBriefs(), page.briefs, wanted.current),
      };
    },
    getNextPageParam: (p) => p.nextCursor || undefined,
  });
  const history = query.data?.pages.flatMap((page) => page.briefs) ?? [];
  const inHistory = history.some((brief) => brief.id === post);
  const notified = useQuery({
    queryKey: postKey,
    queryFn: async ({ signal }) => forwardItems(knownBriefs(), [
      await api.get<Brief>(`/today/briefs/${encodeURIComponent(post!)}?cardVersion=${MOMENTS_CARD_VERSION}`, signal),
    ], wanted.current),
    enabled: !!post && !inHistory,
    retry: false,
  });
  const briefs = (!filterDate && !inHistory && notified.data ? [...notified.data, ...history] : history)
    .map(brief => !brief.content ? brief : { ...brief, content: { ...brief.content,
      cards: brief.content.cards.filter(card => card.action?.target !== "echo-speakers"),
    } });
  const connectors = useConnectors(briefs.some((brief) => brief.content?.cards.some((card) => card.action?.kind === "connect"))).data?.connectors;
  const targetPost = briefs.find((brief) => brief.id === post)?.id;
  useEffect(() => {
    if (!targetPost || opened.current === location.key) return;
    const element = document.getElementById(`moments-post-${targetPost}`);
    if (!element) return;
    opened.current = location.key;
    element.scrollIntoView({ block: "start" });
  }, [targetPost, location.key]);
  /** A card's action, or Discuss: the same answer, a new conversation draft that quotes the card. */
  async function action(
    brief: Brief,
    card: FeedCard,
    route: "action" | "discuss" = "action",
  ) {
    if (locked) return;
    const currentPage = pageWork();
    try {
      const { action: a } = await api.mutate<{ action: FeedAction }>(
        `/today/briefs/${brief.id}/cards/${card.id}/${route}`,
      );
      if (!currentPage()) return;
      if (a.kind === "chat_draft" && a.prompt)
        navigate("/", { state: { draft: a.prompt } });
      else if (a.kind === "task_draft" && a.prompt && a.feedSource)
        navigate(taskDraftPath(a.feedSource), { state: { draft: a.prompt } });
      else if (a.kind === "connect")
        navigate(`/connections?connector=${encodeURIComponent(a.target)}`);
      else if (a.kind === "open_resource" && /^[0-9a-f-]{36}$/i.test(a.target))
        // contracts/brief.md: a non-null prompt opens as the task's editable draft.
        navigate(
          `/tasks/${a.target}`,
          a.prompt ? { state: { draft: a.prompt } } : undefined,
        );
      else if (a.kind === "open_rewind" && /^[0-9a-f-]{36}$/i.test(a.target))
        navigate(`/rewind?note=${encodeURIComponent(a.target)}`);
      else if (a.kind === "open_feature" && a.target === "scheduled-tasks")
        navigate("/tasks");
      else if (a.kind === "open_game" && !api.owner && card.id && momentGame({ action: a }))
        setPlaying({ post: brief.id, card: card.id, game: a.target, scope: api.scope });
      else throw new Error(t("feed.updateImpoOpenThisSuggestion"));
    } catch (e) {
      setError(e);
    }
  }
  async function feedback(brief: Brief, card: FeedCard, value: string) {
    try {
      await api.mutate(`/today/briefs/${brief.id}/cards/${card.id}/feedback`, {
        action: value,
      });
      await Promise.all([query.refetch(), brief.id === post && !inHistory ? notified.refetch() : undefined]);
    } catch (e) {
      setError(e);
    }
  }
  function setStar(cardId: string, starred: boolean) {
    cache.setQueryData<Brief[]>(postKey, (data) => data && withStar(data, cardId, starred));
    cache.setQueriesData<InfiniteData<FeedPage>>(
      { queryKey: feedKey },
      (data) =>
        data && {
          ...data,
          pages: data.pages.map((page) => ({
            ...page,
            briefs: withStar(page.briefs, cardId, starred),
          })),
        },
    );
  }
  /** Star is a signal for the agent: shown at once, put back if the save fails. */
  async function star(brief: Brief, card: FeedCard) {
    const cardId = card.id;
    if (!cardId) return;
    const starred = !card.starred;
    setError(undefined);
    await cache.cancelQueries({ queryKey: feedKey });
    setStar(cardId, starred);
    try {
      await api.mutate(`/today/briefs/${brief.id}/cards/${cardId}/feedback`, {
        action: starred ? "star" : "unstar",
      });
    } catch (e) {
      setStar(cardId, !starred);
      setError(e);
    }
  }
  function setItem(
    briefId: string,
    itemId: string,
    next: { completed: boolean; revision?: number },
  ) {
    cache.setQueryData<Brief[]>(postKey, (data) => data && withItem(
      data, briefId, itemId, next, wanted.current.get(itemKey(briefId, itemId)),
    ));
    cache.setQueriesData<InfiniteData<FeedPage>>(
      { queryKey: feedKey },
      (data) =>
        data && {
          ...data,
          pages: data.pages.map((page) => ({
            ...page,
            briefs: withItem(
              page.briefs,
              briefId,
              itemId,
              next,
              wanted.current.get(itemKey(briefId, itemId)),
            ),
          })),
        },
    );
  }
  /**
   * Shows the check at once and sends toggles of one item one at a time, each with the
   * revision the previous answer left in the cache (contracts/brief.md, PATCH .../state).
   */
  async function complete(brief: Brief, item: FeedCard, completed: boolean) {
    const itemId = item.id;
    if (!itemId) return;
    setError(undefined);
    const key = itemKey(brief.id, itemId);
    wanted.current.set(key, completed);
    const queue = sending.current.get(key) ?? {
      last: Promise.resolve(),
      waiting: 0,
    };
    queue.waiting++;
    sending.current.set(key, queue);
    await cache.cancelQueries({ queryKey: feedKey });
    setItem(brief.id, itemId, { completed });
    const run = queue.last.then(async () => {
      const revision =
        itemStates(knownBriefs()).get(key)?.revision ?? item.revision ?? 0;
      try {
        const answer = await api.mutate<{
          id: string;
          completed: boolean;
          revision: number;
        }>(
          `/today/briefs/${brief.id}/cards/${itemId}/state`,
          { completed, revision },
          "PATCH",
        );
        await cache.cancelQueries({ queryKey: feedKey });
        setItem(brief.id, itemId, answer);
      } catch (e) {
        setError(e);
      }
    });
    queue.last = run;
    await run;
    if (--queue.waiting) return;
    sending.current.delete(key);
    wanted.current.delete(key);
    await cache.invalidateQueries({ queryKey: feedKey });
  }
  // contracts/read-state.md: the position when the screen appeared marks this visit's new posts.
  const readState = useReadState();
  const refreshReadState = useRefreshReadState();
  const markRead = useMarkTodayRead(readState.data?.today);
  const seen = useVisitSnapshot<TodayPosition>(readState.data?.today);
  const [sharing, setSharing] = useState<{ id: string; text: string }>();
  const [deleting, setDeleting] = useState<string>();
  useEffect(() => {
    if (query.dataUpdatedAt) refreshReadState();
  }, [query.dataUpdatedAt, refreshReadState]);
  const target = readState.data
    ? todayReadTarget(briefs, readState.data.today)
    : undefined;
  useEffect(() => {
    if (!target) return;
    let timer: ReturnType<typeof setTimeout> | undefined;
    const arm = () => {
      clearTimeout(timer);
      if (document.visibilityState === "visible")
        timer = setTimeout(() => void markRead(target), 1000);
    };
    arm();
    document.addEventListener("visibilitychange", arm);
    return () => {
      clearTimeout(timer);
      document.removeEventListener("visibilitychange", arm);
    };
  }, [target?.id, markRead]);
  const preferences = t("feed.momentsPreferences", { moments: featureNames.moments });
  const preferencesItem = {
    label: preferences,
    icon: <SlidersHorizontal />,
    onClick: () => navigate(spaceSettingsRoute("today"), { state: { settingsBackground: location } }),
  };
  function sharePost(brief: Brief) {
    const text = (brief.content?.cards ?? []).map((card) =>
      [card.eyebrow, card.title, card.body, ...card.bullets.map((bullet) => `- ${bullet}`)]
        .filter(Boolean).join("\n\n"),
    ).join("\n\n");
    setSharing({ id: brief.id, text });
  }
  async function deletePost(id: string) {
    await api.mutate(`/today/briefs/${id}`, {}, "DELETE");
    if (id === post) {
      cache.removeQueries({ queryKey: postKey });
      navigate("/feed", { replace: true });
    }
    await cache.invalidateQueries({ queryKey: feedKey });
  }
  const optionsLabel = t("feed.momentsOptions", { moments: featureNames.moments });
  const content = <VStack ref={feed} gap={6}>
      {group && !briefs.length && <HStack hAlign="end">
        <DropdownMenu button={{ label: optionsLabel, icon: <Ellipsis />, isIconOnly: true, variant: "ghost" }}
          hasChevron={false} alignment="end" items={[preferencesItem]} />
      </HStack>}
      {filterDate && <HStack hAlign="between" vAlign="center" gap={2} className="no-print" data-testid="today.active-filter">
        <Button label={momentsDay(filterDate)} aria-label={`${t("feed.filterByDate")}: ${momentsDay(filterDate)}`}
          icon={<CalendarDays />} variant="ghost" onClick={() => setChoosingDate(true)} />
        <Button label={t("feed.allDates")} variant="ghost" onClick={() => setFilterDate(undefined)} />
      </HStack>}
      {choosingDate && <Dialog isOpen width={360} onOpenChange={setChoosingDate}>
        <DialogHeader title={t("feed.filterByDate")} onOpenChange={setChoosingDate} />
        <DialogBody>
          <DateInput label={t("feed.filterByDate")} value={filterDate as ComponentProps<typeof DateInput>["value"]}
            max={localToday() as ComponentProps<typeof DateInput>["max"]}
            onChange={(date) => { setFilterDate(date); setChoosingDate(false); }} />
        </DialogBody>
      </Dialog>}
      {!!error && <ErrorNotice error={error} />}
      {query.error && <ErrorNotice error={query.error} retry={() => void query.refetch()} />}
      {!briefs.length && (query.isPending || (!!post && notified.isLoading)) ? (
        <Loading />
      ) : !briefs.length && !query.data ? null : !briefs.length && filterDate ? (
        <p className="muted">{t("feed.noPostsThisDay")}</p>
      ) : !briefs.length ? (
        <Empty
          icon={SunMedium}
          title={group ? t("smartGroup.momentsTitle") : t("feed.startYourDayWithClear")}
          body={group ? t("groupRules.momentsEmpty") : t("feed.morningActionItemsFromYour")}
        >
          {group && <Button label={t("groupRules.momentsConnect")} variant="secondary" onClick={() => navigate("/connections")} />}
          {!group && <Button
            label={preferences}
            variant="primary"
            href={`/app${spaceSettingsRoute("today")}`}
            as={SettingsLink}
          />}
        </Empty>
      ) : (
        briefs.map((brief, index) => {
          const finished = !!brief.content && brief.status === "completed";
          return (
            <Fragment key={brief.id}>
              <VStack as="section" id={`moments-post-${brief.id}`} className="brief moments-post" gap={5} data-moment-post-id={brief.id}>
                <MomentsPostHeader
                  brief={brief}
                  isNew={!!seen && briefIsNew(brief, seen)}
                  actions={
                    <DropdownMenu
                      button={{ label: optionsLabel, icon: <Ellipsis />, isIconOnly: true, variant: "ghost" }}
                      alignment="end"
                      hasChevron={false}
                      items={[
                        ...(index === 0 ? [
                          { label: t("feed.filterByDate"), icon: <CalendarDays />, onClick: () => setChoosingDate(true) },
                          {
                            label: t("feed.captureFullPage"), icon: <Copy />,
                            isDisabled: !briefs.some((item) => item.localDate === brief.localDate && item.content),
                            onClick: () => {
                              if (feed.current) printMomentPost(feed.current,
                                briefs.filter((item) => item.localDate === brief.localDate).map((item) => item.id));
                            },
                          },
                          preferencesItem,
                          { type: "divider" as const },
                        ] : []),
                        {
                          label: t("feed.captureThisPost"), icon: <Printer />, isDisabled: !brief.content,
                          onClick: () => { if (feed.current) printMomentPost(feed.current, brief.id); },
                        },
                        {
                          label: t("messageActionSurface.share"), icon: <Share />, isDisabled: !brief.content?.cards.length,
                          onClick: () => sharePost(brief),
                        },
                        {
                          label: t("feed.deletePost"), icon: <Trash2 />, variant: "destructive",
                          onClick: () => setDeleting(brief.id),
                        },
                      ]}
                    />
                  }
                />
                {!finished && (
                  <VStack gap={2} role="status">
                    <h2 className="moments-title">
                      {briefStatusTitle(brief.status)}
                    </h2>
                    <p className="muted">{briefStatusDetail(brief.status)}</p>
                  </VStack>
                )}
                {finished &&
                  brief.content!.cards.map((card, cardIndex) => {
                    const open = !locked && !!card.intent && !card.completed;
                    return (
                      <VStack
                        as="article"
                        key={card.id || cardIndex}
                        className={
                          card.completed
                            ? "feed-card moments-card is-done"
                            : "feed-card moments-card"
                        }
                        gap={3}
                      >
                        {card.eyebrow && (
                          <Text
                            as="p"
                            type="supporting"
                            className={
                              open
                                ? "moments-eyebrow status attention"
                                : "moments-eyebrow"
                            }
                          >
                            {card.eyebrow}
                          </Text>
                        )}
                        {momentGame(card) ? (
                          <HStack gap={3} vAlign="center" className="moments-game">
                            <MomentsGameCover media={cardMedia(card)[0]} />
                            <VStack gap={1} className="grow">
                              {card.title && (
                                <h2 className="moments-title"><LinkedText text={card.title} phonesOnly /></h2>
                              )}
                              {card.body && <Markdown text={card.body} linkPhones />}
                            </VStack>
                          </HStack>
                        ) : (
                          <>
                            <MomentsMedia
                              media={cardMedia(card)}
                              title={card.title}
                            />
                            {card.title && (
                              <h2 className="moments-title"><LinkedText text={card.title} phonesOnly /></h2>
                            )}
                            {card.body && <Markdown text={card.body} linkPhones />}
                          </>
                        )}
                        {card.bullets?.length > 0 && (
                          <ul className="feed-bullets">
                            {card.bullets.map((b, i) => (
                              <li key={i}><LinkedText text={b} phonesOnly /></li>
                            ))}
                          </ul>
                        )}
                        {card.links?.some((link) => safeHTTPS(link.url)) && (
                          <HStack gap={3} wrap="wrap">
                            {card.links.map(
                              (link) =>
                                safeHTTPS(link.url) && (
                                  <a
                                    key={link.url}
                                    href={safeHTTPS(link.url)}
                                    target="_blank"
                                    rel="noopener noreferrer"
                                  >
                                    {link.title} ↗
                                  </a>
                                ),
                            )}
                          </HStack>
                        )}
                        {card.sourceIds?.length > 0 && (
                          <HStack gap={1} wrap="wrap" className="feed-sources">
                            {card.sourceIds.map((id) => {
                              const s = brief.sources.find((x) => x.id === id);
                              return s ? (
                                <Button
                                  key={id}
                                  label={s.title}
                                  icon={<Quote />}
                                  size="sm"
                                  variant="ghost"
                                  clickAction={async () => {
                                    try {
                                      setSource(
                                        await api.get(
                                          `/today/briefs/${brief.id}/sources/${encodeURIComponent(s.recordId)}`,
                                        ),
                                      );
                                    } catch (e) {
                                      setError(e);
                                    }
                                  }}
                                />
                              ) : null;
                            })}
                          </HStack>
                        )}
                        {card.id && (
                          <MomentsCardFooter
                            card={card}
                            feedback={!brief.kind.startsWith("post-") && !brief.kind.startsWith("moments-")}
                            connector={card.action?.kind === "connect" ? connectors?.find((app) => app.toolkit === card.action?.target) : undefined}
                            locked={locked}
                            discuss={() => action(brief, card, "discuss")}
                            star={() => star(brief, card)}
                            action={() => action(brief, card)}
                            complete={(completed) =>
                              void complete(brief, card, completed)
                            }
                            hide={(value) => void feedback(brief, card, value)}
                          />
                        )}
                      </VStack>
                    );
                  })}
              </VStack>
            </Fragment>
          );
        })
      )}
      {query.hasNextPage && (
        <Button
          label={t("feed.earlierPosts")}
          isLoading={query.isFetchingNextPage}
          onClick={() => void query.fetchNextPage()}
        />
      )}
      <Dialog
        isOpen={!!source}
        onOpenChange={(v) => !v && setSource(null)}
        width={680}
      >
        <DialogHeader
          title={source?.title || t("feed.source")}
          onOpenChange={(v) => !v && setSource(null)}
        />
        <DialogBody>
          {source && (
            <Markdown
              text={
                source.text ||
                t("feed.thisSourceUnavailableMayHave")
              }
            />
          )}
        </DialogBody>
      </Dialog>
      {deleting && (
        <ConfirmDialog
          open
          onOpenChange={(open) => { if (!open) setDeleting(undefined); }}
          label={t("feed.deletePost")}
          title={t("feed.deleteThisPost")}
          description={t("feed.thisRemovesPostFromMoments", { moments: featureNames.moments })}
          action={() => deletePost(deleting)}
        />
      )}
      {playing && !api.owner && playing.scope === api.scope && (
        <MomentGameDialog key={`${playing.post}/${playing.card}`} api={api} account={accountApi}
          launch={playing} close={() => setPlaying(undefined)} />
      )}
      {sharing && (
        <ShareDialog
          source={{
            path: `/today/briefs/${encodeURIComponent(sharing.id)}/share`,
            noun: "post",
          }}
          text={sharing.text}
          onClose={() => setSharing(undefined)}
        />
      )}
    </VStack>;
  if (group) return <VStack className="page" gap={6}>{content}</VStack>;
  return (
    <>
      <TopBar title={featureNames.moments} space={space} trailing={null} />
      <VStack className="page" gap={6}>{content}</VStack>
    </>
  );
}
