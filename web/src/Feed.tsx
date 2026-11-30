import { useSpaceLine } from "./FamilyContext";
import { taskDraftPath } from "./task-draft";
import { Fragment, useEffect, useRef, useState } from "react";
import { useNavigate } from "react-router";
import { usePageWork } from "./page-activity";
import { useVisitSnapshot } from "./page-visits";
import { ShareDialog } from "./ShareDialog";
import {
  useInfiniteQuery,
  useQueryClient,
  type InfiniteData,
} from "@tanstack/react-query";
import {
  Printer,
  Share,
  Quote,
  Settings2,
  SunMedium,
  Trash2,
} from "lucide-react";
import {
  Page,
  VStack,
  HStack,
  Button,
  Empty,
  Loading,
  ErrorNotice,
  Dialog,
  DialogHeader,
  DialogBody,
  Confirm,
  Text,
} from "./ui";
import { useProfile, useSession } from "./session";
import type { Brief, FeedCard, FeedAction } from "./api/types";
import { safeHTTPS } from "./api/client";
import { Markdown } from "./content";
import { SettingsLink } from "./SettingsLink";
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
import { briefListPath, cardMedia } from "./moments";
import { MomentsMedia } from "./MomentsMedia";
import { MomentsCardFooter, MomentsPostHeader } from "./MomentsPost";

/** "Today", "Yesterday" or the date, as the iOS Today screen labels each brief. */
function briefDateLabel(localDate: string) {
  const day = (offset: number) => {
    const date = new Date();
    date.setDate(date.getDate() - offset);
    return `${date.getFullYear()}-${String(date.getMonth() + 1).padStart(2, "0")}-${String(date.getDate()).padStart(2, "0")}`;
  };
  if (localDate === day(0)) return "Today";
  if (localDate === day(1)) return "Yesterday";
  return new Date(`${localDate}T12:00:00`).toLocaleDateString(undefined, {
    month: "short",
    day: "numeric",
    year: "numeric",
  });
}

const briefStatusTitle = (status: string) =>
  status === "withdrawn"
    ? "This post is no longer available"
    : status === "failed"
      ? "This post couldn't be finished"
      : "Your post is taking shape";
const briefStatusDetail = (status: string) =>
  status === "withdrawn"
    ? "A source was removed or changed."
    : status === "failed"
      ? "Your earlier posts are still here. The next one will arrive as usual."
      : "You can close the app. It will appear here when it's ready.";

type FeedPage = { briefs: Brief[]; nextCursor: string | null };
const feedKey = ["feed"] as const;

export default function Feed() {
  const space = useSpaceLine();
  const { api } = useSession();
  const profile = useProfile();
  const navigate = useNavigate();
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
      .flatMap(([, data]) => data?.pages.flatMap((p) => p.briefs) ?? []);
  const query = useInfiniteQuery({
    queryKey: feedKey,
    initialPageParam: "",
    queryFn: async ({ pageParam, signal }) => {
      const page = await api.get<FeedPage>(
        briefListPath({ limit: 10, cursor: pageParam || undefined }),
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
  /** A card's action, or Discuss: the same answer, a new conversation draft that quotes the card. */
  async function action(
    brief: Brief,
    card: FeedCard,
    route: "action" | "discuss" = "action",
  ) {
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
        navigate(`/connections?app=${encodeURIComponent(a.target)}`);
      else if (a.kind === "open_resource" && /^[0-9a-f-]{36}$/i.test(a.target))
        // contracts/brief.md: a non-null prompt opens as the task's editable draft.
        navigate(
          `/tasks/${a.target}`,
          a.prompt ? { state: { draft: a.prompt } } : undefined,
        );
      else if (a.kind === "open_rewind" && /^[0-9a-f-]{36}$/i.test(a.target))
        navigate(`/rewind?note=${encodeURIComponent(a.target)}`);
      else if (a.kind === "open_feature" && a.target === "scheduled-tasks")
        navigate("/triggers");
      else if (a.kind === "open_feature" && a.target === "echo-speakers")
        navigate("/rewind");
      else throw new Error("Update Impo to open this suggestion.");
    } catch (e) {
      setError(e);
    }
  }
  async function feedback(brief: Brief, card: FeedCard, value: string) {
    try {
      await api.mutate(`/today/briefs/${brief.id}/cards/${card.id}/feedback`, {
        action: value,
      });
      await query.refetch();
    } catch (e) {
      setError(e);
    }
  }
  function setStar(cardId: string, starred: boolean) {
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
  const briefs = query.data?.pages.flatMap((p) => p.briefs) ?? [];
  // contracts/read-state.md: the position when the screen appeared marks this visit's new posts.
  const readState = useReadState();
  const refreshReadState = useRefreshReadState();
  const markRead = useMarkTodayRead(readState.data?.today);
  const seen = useVisitSnapshot<TodayPosition>(readState.data?.today);
  const [sharing, setSharing] = useState<{ id: string; text: string }>();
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
  return (
    <Page
      title={featureNames.moments}
      space={space}
      eyebrow={new Date().toLocaleDateString(undefined, {
        weekday: "long",
        month: "long",
        day: "numeric",
      })}
      trailing={
        <Button
          label={`${featureNames.moments} preferences`}
          icon={<Settings2 />}
          isIconOnly
          variant="ghost"
          href="/app/settings#today"
          as={SettingsLink}
        />
      }
    >
      {!!error && <ErrorNotice error={error} />}
      {query.isPending ? (
        <Loading />
      ) : query.error ? (
        <ErrorNotice error={query.error} retry={() => void query.refetch()} />
      ) : !briefs.length ? (
        <Empty
          icon={SunMedium}
          title="Start your day with a clear next step."
          body="Morning action items from your connected mail and calendar, plus updates when your Rewinds are ready."
        >
          <Button
            label={`${featureNames.moments} preferences`}
            variant="primary"
            href="/app/settings#today"
            as={SettingsLink}
          />
        </Empty>
      ) : (
        briefs.map((brief, index) => {
          const day = briefDateLabel(brief.localDate);
          const finished = !!brief.content && brief.status === "completed";
          return (
            <Fragment key={brief.id}>
              {(index === 0 ||
                briefDateLabel(briefs[index - 1].localDate) !== day) && (
                <time className="eyebrow brief-day" dateTime={brief.localDate}>
                  {day}
                </time>
              )}
              <VStack as="section" className="brief moments-post" gap={5}>
                <MomentsPostHeader
                  brief={brief}
                  look={profile.data}
                  isNew={!!seen && briefIsNew(brief, seen)}
                  actions={
                    <>
                      <Button
                        label="Capture this day"
                        isIconOnly
                        icon={<Printer />}
                        tooltip="Print or save as PDF"
                        variant="ghost"
                        isDisabled={!brief.content}
                        onClick={() => window.print()}
                      />
                      <Button
                        label="Share"
                        isIconOnly
                        icon={<Share />}
                        tooltip="Share"
                        variant="ghost"
                        isDisabled={!brief.content?.cards.length}
                        onClick={() =>
                          setSharing({
                            id: brief.id,
                            text: (brief.content?.cards ?? [])
                              .map((card) =>
                                [
                                  card.eyebrow,
                                  card.title,
                                  card.body,
                                  ...card.bullets.map((b) => `- ${b}`),
                                ]
                                  .filter(Boolean)
                                  .join("\n\n"),
                              )
                              .join("\n\n"),
                          })
                        }
                      />
                      <Confirm
                        label="Delete post"
                        icon={<Trash2 />}
                        title="Delete this post?"
                        description={`This removes the post from ${featureNames.moments}. Your original conversations and transcripts stay saved.`}
                        action={async () => {
                          await api.mutate(
                            `/today/briefs/${brief.id}`,
                            {},
                            "DELETE",
                          );
                          await cache.invalidateQueries({ queryKey: feedKey });
                        }}
                      />
                    </>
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
                    const open = !!card.intent && !card.completed;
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
                        <MomentsMedia
                          media={cardMedia(card)}
                          title={card.title}
                        />
                        {card.title && (
                          <h2 className="moments-title">{card.title}</h2>
                        )}
                        <Markdown text={card.body} />
                        {card.bullets?.length > 0 && (
                          <ul className="feed-bullets">
                            {card.bullets.map((b, i) => (
                              <li key={i}>{b}</li>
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
          label="Earlier posts"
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
          title={source?.title || "Source"}
          onOpenChange={(v) => !v && setSource(null)}
        />
        <DialogBody>
          {source && (
            <Markdown
              text={
                source.text ||
                "This source is unavailable. It may have been removed."
              }
            />
          )}
        </DialogBody>
      </Dialog>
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
    </Page>
  );
}
