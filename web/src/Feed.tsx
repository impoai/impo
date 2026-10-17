import { useState } from "react";
import { useNavigate } from "react-router";
import { useInfiniteQuery, useQueryClient } from "@tanstack/react-query";
import {
  ArrowUpRight,
  Ellipsis,
  MoonStar,
  Printer,
  Quote,
  Settings2,
  Sparkles,
  Sun,
  SunMedium,
  Sunrise,
  Trash2,
} from "lucide-react";
import { DropdownMenu } from "@astryxdesign/core/DropdownMenu";
import {
  Page,
  VStack,
  HStack,
  Button,
  CheckboxInput,
  Empty,
  Loading,
  ErrorNotice,
  Dialog,
  DialogHeader,
  DialogBody,
  Confirm,
  DateInput,
  type DateInputProps,
} from "./ui";
import { useSession } from "./session";
import type { Brief, FeedCard, FeedAction } from "./api/types";
import { safeHTTPS } from "./api/client";
import { Markdown } from "./content";
import { SettingsLink } from "./SettingsLink";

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
/** The brief's time of day, as the iOS Today screen picks its symbol. */
function briefIcon(label: string) {
  const kind = label.toLowerCase();
  if (kind.includes("early")) return Sunrise;
  if (kind.includes("morning")) return Sun;
  if (kind.includes("midday")) return SunMedium;
  if (kind.includes("evening")) return MoonStar;
  return Sparkles;
}
const briefStatusTitle = (status: string) =>
  status === "withdrawn"
    ? "This brief is no longer available"
    : status === "failed"
      ? "This brief couldn't be finished"
      : "Your brief is taking shape";
const briefStatusDetail = (status: string) =>
  status === "withdrawn"
    ? "A source was removed or changed."
    : status === "failed"
      ? "Your earlier briefs are still here. The next scheduled brief will run as usual."
      : "You can close the app. It will appear here when it's ready.";

export default function Feed() {
  const { api } = useSession();
  const navigate = useNavigate();
  const cache = useQueryClient();
  const [date, setDate] = useState<DateInputProps["value"]>();
  const [source, setSource] = useState<{ title: string; text?: string } | null>(
    null,
  );
  const [error, setError] = useState<unknown>();
  const query = useInfiniteQuery({
    queryKey: ["feed", date],
    initialPageParam: "",
    queryFn: ({ pageParam, signal }) =>
      api.get<{ briefs: Brief[]; nextCursor: string | null }>(
        `/today/briefs?limit=10&cardVersion=3${date ? `&date=${date}` : ""}${pageParam ? `&cursor=${encodeURIComponent(pageParam)}` : ""}`,
        signal,
      ),
    getNextPageParam: (p) => p.nextCursor || undefined,
    refetchInterval: 60000,
  });
  async function action(brief: Brief, card: FeedCard) {
    try {
      const { action: a } = await api.mutate<{ action: FeedAction }>(
        `/today/briefs/${brief.id}/cards/${card.id}/action`,
      );
      if (a.kind === "chat_draft" && a.prompt)
        navigate("/", { state: { draft: a.prompt } });
      else if (a.kind === "connect")
        navigate(`/connections?app=${encodeURIComponent(a.target)}`);
      else if (a.kind === "open_resource" && /^[0-9a-f-]{36}$/i.test(a.target))
        navigate(`/tasks/${a.target}`);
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
  async function complete(brief: Brief, item: FeedCard, completed: boolean) {
    setError(undefined);
    try {
      await api.mutate(
        `/today/briefs/${brief.id}/cards/${item.id}/state`,
        { completed, revision: item.revision ?? 0 },
        "PATCH",
      );
    } catch (e) {
      setError(e);
    } finally {
      await cache.invalidateQueries({ queryKey: ["feed"] });
    }
  }
  const briefs = query.data?.pages.flatMap((p) => p.briefs) ?? [];
  return (
    <Page
      title="Today"
      eyebrow={new Date().toLocaleDateString(undefined, {
        weekday: "long",
        month: "long",
        day: "numeric",
      })}
      trailing={
        <Button
          label="Today preferences"
          icon={<Settings2 />}
          isIconOnly
          variant="ghost"
          href="/app/settings#feed"
          as={SettingsLink}
        />
      }
      actions={
        <DateInput
          label="Browse by date"
          isLabelHidden
          placeholder="All dates"
          presentation="native"
          format="date"
          value={date}
          onChange={setDate}
          hasClear
          width="var(--impo-field-min-width)"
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
            label="Today preferences"
            variant="primary"
            href="/app/settings#feed"
            as={SettingsLink}
          />
        </Empty>
      ) : (
        briefs.map((brief, index) => {
          const day = briefDateLabel(brief.localDate);
          const BriefIcon = briefIcon(brief.label);
          return (
            <VStack key={brief.id} as="section" className="brief" gap={5}>
              {(index === 0 ||
                briefDateLabel(briefs[index - 1].localDate) !== day) && (
                <time className="eyebrow brief-day" dateTime={brief.localDate}>
                  {day}
                </time>
              )}
              <VStack className="surface feed-card" gap={4}>
                <HStack
                  className="brief-masthead"
                  hAlign="between"
                  vAlign="center"
                  gap={3}
                >
                  <HStack gap={2} vAlign="center" className="grow">
                    <BriefIcon className="row-icon" strokeWidth={1.5} />
                    <p className="eyebrow">{brief.label}</p>
                  </HStack>
                  <HStack gap={1} className="no-print" vAlign="center">
                    <Button
                      label="Capture this day"
                      isIconOnly
                      icon={<Printer />}
                      tooltip="Print or save as PDF"
                      variant="ghost"
                      isDisabled={!brief.content}
                      onClick={() => window.print()}
                    />
                    <Confirm
                      label="Delete brief"
                      icon={<Trash2 />}
                      title="Delete this brief?"
                      description="This removes the brief from your timeline. Your original conversations and transcripts stay saved."
                      action={async () => {
                        await api.mutate(
                          `/today/briefs/${brief.id}`,
                          {},
                          "DELETE",
                        );
                        await cache.invalidateQueries({ queryKey: ["feed"] });
                      }}
                    />
                  </HStack>
                </HStack>
                {brief.content && brief.status === "completed" ? (
                  <>
                    <h2>{brief.content.title}</h2>
                    <p className="brief-summary">{brief.content.summary}</p>
                  </>
                ) : (
                  <VStack gap={2} role="status">
                    <h2>{briefStatusTitle(brief.status)}</h2>
                    <p className="muted">{briefStatusDetail(brief.status)}</p>
                  </VStack>
                )}
              </VStack>
              {brief.content &&
                brief.status === "completed" &&
                brief.content.cards.map((card, index) => {
                  const open =
                    card.kind === "action_list" &&
                    card.items?.some((item) => !item.completed);
                  return (
                    <VStack
                      as="article"
                      key={card.id || index}
                      className="surface feed-card"
                      gap={4}
                    >
                      <p className={open ? "status attention" : "status"}>
                        {card.eyebrow}
                      </p>
                      <h2>{card.title}</h2>
                      {card.kind === "action_list" && (
                        <VStack gap={4} role="list" aria-label={card.title}>
                          <small className="muted" aria-live="polite">
                            {card.items?.filter((item) => item.completed)
                              .length ?? 0}{" "}
                            of {card.items?.length ?? 0} completed
                          </small>
                          {card.items?.map((item) => (
                            <VStack key={item.id} role="listitem" gap={2}>
                              <CheckboxInput
                                label={item.title}
                                value={item.completed ?? false}
                                changeAction={(completed) =>
                                  complete(brief, item, completed)
                                }
                              />
                              <Markdown text={item.body} />
                              <HStack gap={2} wrap="wrap">
                                {item.action && (
                                  <Button
                                    label={item.action.label}
                                    icon={<ArrowUpRight />}
                                    clickAction={() => action(brief, item)}
                                  />
                                )}
                                {item.links.map(
                                  (link) =>
                                    safeHTTPS(link.url) && (
                                      <Button
                                        key={link.url}
                                        label={link.title}
                                        variant="ghost"
                                        href={safeHTTPS(link.url)}
                                        target="_blank"
                                        rel="noopener noreferrer"
                                      />
                                    ),
                                )}
                              </HStack>
                            </VStack>
                          ))}
                        </VStack>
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
                      {card.id &&
                        (card.action ||
                          card.type === "suggestion" ||
                          card.kind === "suggestion") && (
                          <HStack gap={2} vAlign="center">
                            {card.action && (
                              <VStack className="grow">
                                <Button
                                  label={card.action.label}
                                  variant="primary"
                                  icon={<ArrowUpRight />}
                                  width="100%"
                                  clickAction={() => action(brief, card)}
                                />
                              </VStack>
                            )}
                            {(card.type === "suggestion" ||
                              card.kind === "suggestion") && (
                              <HStack
                                className={`no-print ${card.action ? "" : "grow"}`}
                                hAlign="end"
                              >
                                <DropdownMenu
                                  button={{
                                    label: "Suggestion options",
                                    isIconOnly: true,
                                    icon: <Ellipsis />,
                                    variant: "toolbar",
                                  }}
                                  hasChevron={false}
                                  items={[
                                    {
                                      label: "Hide for a week",
                                      onClick: () =>
                                        void feedback(brief, card, "snooze"),
                                    },
                                    {
                                      label: "Hide this suggestion",
                                      onClick: () =>
                                        void feedback(brief, card, "dismiss"),
                                    },
                                  ]}
                                />
                              </HStack>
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
                    </VStack>
                  );
                })}
            </VStack>
          );
        })
      )}
      {query.hasNextPage && (
        <Button
          label="Earlier briefs"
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
    </Page>
  );
}
