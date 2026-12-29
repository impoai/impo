import { interfaceLanguage, t } from "./i18n/runtime";
import { useState } from "react";
import { useNavigate } from "react-router";
import { useInfiniteQuery, useQuery, useQueryClient } from "@tanstack/react-query";
import {
  Brain, Briefcase, ChevronLeft, Crown, FileVideo, Flag, Footprints, Heart, MapPin, Monitor, Music, Palette,
  Plane, Plug, Shirt, Star, Trash2, User, Users, Utensils,
} from "lucide-react";
import {
  VStack,
  HStack,
  Button,
  Empty,
  Loading,
  ErrorNotice,
  TextInput,
  Dialog,
  DialogHeader,
  DialogBody,
  Confirm,
  Select,
  CheckboxInput,
  RewindMark,
  dateTime,
  humanStatus,
} from "./ui";
import { useSession, useApiQuery, useProfile } from "./session";
import type { Memory, Recording, SpeakerReview } from "./api/types";
import { personalAgentName } from "./personal-agent";
import { Markdown, CopyText } from "./content";
import { macDesktop, useNativeConfirm } from "./desktop-chrome";

const memoryFolders = [
  { id: "personal_details", icon: User },
  { id: "user_preferences", icon: Star },
  { id: "family", icon: Users },
  { id: "professional_details", icon: Briefcase },
  { id: "hobbies", icon: Palette },
  { id: "travel", icon: Plane },
  { id: "food", icon: Utensils },
  { id: "sports", icon: Footprints },
  { id: "music", icon: Music },
  { id: "entertainment", icon: FileVideo },
  { id: "technology", icon: Monitor },
  { id: "fashion", icon: Shirt },
  { id: "milestones", icon: Flag },
  { id: "misc", icon: Plug },
] as const;

const memoryCategoryTitle = (id: string, name: string) =>
  id === "personal_details" ? t("library.aboutName", { name }) : t("library.memoryFolder", { category: id, fallback: humanStatus(id) });

const echoIds = (memory: Memory) =>
  [...new Set(memory.sourceIds.flatMap((source) => source.startsWith("echo:") ? [source.slice(5).split(":")[0]] : []))].sort();

const memoryDay = (value: string) => {
  const date = new Date(value);
  return Number.isNaN(date.getTime()) ? undefined : date.toLocaleDateString(interfaceLanguage(), { month: "short", day: "numeric", year: "numeric" });
};

function memoryCaption(memory: Memory) {
  const updated = memoryDay(memory.updatedAt);
  const until = memory.expiresAt ? memoryDay(memory.expiresAt) : undefined;
  return [
    updated && t("library.updatedValue", { value: updated }),
    until && t("library.untilValue", { value: until }),
    memory.sourceIds.some((source) => source.startsWith("chat:")) && t("library.fromChat"),
  ].filter(Boolean).join(" · ");
}

function useMemoryPage(category: string, limit: number) {
  const { api } = useSession();
  return useQuery({
    queryKey: ["memories", "preview", category],
    queryFn: ({ signal }) => api.get<{ memories: Memory[]; nextCursor: string | null }>(
      `/memories?limit=${limit}&category=${encodeURIComponent(category)}`, signal),
  });
}

export function AboutYou() {
  const [open, setOpen] = useState<string>();
  return open ? <MemoryCategory id={open} back={() => setOpen(undefined)} /> : <MemoriesHome open={setOpen} />;
}

function MemoriesHome({ open }: { open: (category: string) => void }) {
  const navigate = useNavigate();
  const agent = personalAgentName();
  const displayName = useProfile().data?.displayName?.trim();
  const name = displayName || t("library.you");
  const summary = useApiQuery<{ total: number; categories: Record<string, number> }>("/memories/summary");
  const personal = useMemoryPage("personal_details", 2);
  const preferences = useMemoryPage("user_preferences", 2);
  const health = useMemoryPage("health", 3);
  const count = (id: string) => summary.data?.categories[id] ?? 0;
  const seen = new Set<string>();
  const highlights = [...(personal.data?.memories ?? []).slice(0, 2), ...(preferences.data?.memories ?? []).slice(0, 2)]
    .filter((memory) => !seen.has(memory.id) && !!seen.add(memory.id));
  const healthRows = (health.data?.memories ?? []).slice(0, 3);
  const error = summary.error ?? personal.error ?? preferences.error ?? health.error;
  return (
    <VStack gap={4}>
      <button type="button" className="memory-card memory-profile" onClick={() => open("personal_details")} data-testid="memories.profile">
        <Crown size={20} className="memory-profile-icon" aria-hidden="true" />
        <h2>{t("library.whatIKnowAbout", { name })}</h2>
        <ul>
          {highlights.length ? highlights.map((memory) => <li key={memory.id}>{memory.content}</li>) : <>
            {displayName && <li>{t("library.nameValue", { name: displayName })}</li>}
            <li>{t("library.nothingYetChatWith", { agent })}</li>
          </>}
        </ul>
        <span className="memory-card-action">{t("library.viewMore")}</span>
      </button>
      {!!error && <ErrorNotice error={error} retry={() => { void summary.refetch(); void personal.refetch(); void preferences.refetch(); void health.refetch(); }} />}
      <h2 className="memory-section-title">{t("library.allMemories")}</h2>
      <button type="button" className="memory-card memory-health" onClick={() => open("health")} data-testid="memories.category.health">
        <HStack hAlign="between" vAlign="center">
          <span className="memory-health-icon"><Heart size={14} aria-hidden="true" /></span>
          <small className="muted">{t("library.itemCount", { count: count("health") })}</small>
        </HStack>
        <h2>{t("library.memoryFolder", { category: "health", fallback: "Health" })}</h2>
        {healthRows.length
          ? <ul>{healthRows.map((memory) => <li key={memory.id}>{memory.content}</li>)}</ul>
          : <p className="muted">{t("library.healthEmpty")}</p>}
      </button>
      <div className="memory-folders">
        {memoryFolders.map(({ id, icon: Icon }) => (
          <button key={id} type="button" className="memory-card memory-folder" data-empty={count(id) === 0 || undefined}
            onClick={() => open(id)} data-testid={`memories.category.${id}`}>
            <Icon size={26} aria-hidden="true" />
            <span className="memory-folder-title">{memoryCategoryTitle(id, name)}</span>
            <small className="muted">{t("library.itemCount", { count: count(id) })}</small>
          </button>
        ))}
      </div>
      <Button
        label={t("aboutYou.tellAgentMoreAboutYou", { agent })}
        icon={<Brain />}
        variant="secondary"
        width="100%"
        className="about-you-compose"
        onClick={() => navigate("/")}
      />
      <small className="muted about-you-footnote">
        {agent} {t("library.updatesTheseEachNightFrom")}
      </small>
    </VStack>
  );
}

function MemoryCategory({ id, back }: { id: string; back: () => void }) {
  const { api } = useSession();
  const cache = useQueryClient();
  const agent = personalAgentName();
  const name = useProfile().data?.displayName?.trim() || t("library.you");
  const [record, setRecord] = useState<Recording>();
  const [opening, setOpening] = useState(false);
  const [echoError, setEchoError] = useState<string>();
  const query = useInfiniteQuery({
    queryKey: ["memories", id],
    initialPageParam: "",
    queryFn: ({ pageParam, signal }) =>
      api.get<{ memories: Memory[]; nextCursor: string | null }>(
        `/memories?limit=30&category=${encodeURIComponent(id)}${pageParam ? `&cursor=${encodeURIComponent(pageParam)}` : ""}`,
        signal,
      ),
    getNextPageParam: (p) => p.nextCursor || undefined,
  });
  const rows = query.data?.pages.flatMap((p) => p.memories) || [];
  async function openEcho(ids: string[]) {
    setOpening(true);
    setEchoError(undefined);
    try {
      const { segments } = await api.get<{ segments: Recording[] }>(`/listening/segments?ids=${ids.map(encodeURIComponent).join(",")}`);
      const latest = segments.reduce<Recording | undefined>((last, item) => !last || item.startedAt > last.startedAt ? item : last, undefined);
      if (latest) setRecord(latest);
      else setEchoError(t("library.rewindDeleted"));
    } catch {
      setEchoError(t("library.couldNotOpenRewind"));
    } finally {
      setOpening(false);
    }
  }
  return (
    <VStack gap={4}>
      <HStack gap={2} vAlign="center">
        <Button label={t("ui.back")} icon={<ChevronLeft />} isIconOnly variant="ghost" onClick={back} />
        <h2 className="memory-section-title">{id === "health" ? t("library.memoryFolder", { category: "health", fallback: "Health" }) : memoryCategoryTitle(id, name)}</h2>
      </HStack>
      {echoError && <ErrorNotice error={echoError} />}
      {query.isPending ? (
        <Loading />
      ) : query.error ? (
        <ErrorNotice error={query.error} retry={() => void query.refetch()} />
      ) : !rows.length ? (
        <Empty title={t("aboutYou.nothingHereYet")} body={t("library.agentAddsMemoriesAfterYour", { agent })} />
      ) : (
        <VStack gap={0}>
          {rows.map((m) => {
            const others = m.categories.filter((category) => category !== id).map((category) => memoryCategoryTitle(category, name));
            const echoes = echoIds(m);
            return (
              <VStack key={m.id} className="memory-row" gap={2}>
                <Markdown text={m.content} />
                {others.length > 0 && <small className="memory-other-categories">{others.join(" · ")}</small>}
                {echoes.length > 0 && <Button
                  label={echoes.length === 1 ? t("library.fromRewind") : t("library.fromRewinds", { count: echoes.length })}
                  icon={<RewindMark size={16} />} variant="ghost" size="sm" isDisabled={opening}
                  onClick={() => void openEcho(echoes.slice(0, 20))} data-testid="memory.echo-source" />}
                <HStack hAlign="between" vAlign="center" gap={3}>
                  <small className="muted">{memoryCaption(m)}</small>
                  <Confirm
                    title={t("library.forgetThisMemory")}
                    description={t("library.agentWillNoLongerRemember", { agent })}
                    icon={<Trash2 />}
                    action={async () => {
                      await api.mutate(`/memories/${m.id}`, {}, "DELETE");
                      await cache.invalidateQueries({ queryKey: ["memories"] });
                      await cache.invalidateQueries({ queryKey: ["/memories/summary"] });
                    }}
                  />
                </HStack>
              </VStack>
            );
          })}
        </VStack>
      )}
      {query.hasNextPage && (
        <Button
          label={t("library.showMore")}
          isLoading={query.isFetchingNextPage}
          onClick={() => void query.fetchNextPage()}
        />
      )}
      {record && <RecordingDetail record={record} close={() => setRecord(undefined)} saved={async () => setRecord(undefined)} />}
    </VStack>
  );
}
type PlaceSpan = NonNullable<NonNullable<Recording["location"]>["spans"]>[number];

const placeName = (span: PlaceSpan) => [span.district, span.city].filter(Boolean).join(", ");

export function placeSpans(spans: readonly PlaceSpan[]) {
  const merged: PlaceSpan[] = [];
  for (const span of spans) {
    const last = merged.at(-1);
    if (last && placeName(last) === placeName(span) && last.country === span.country)
      merged[merged.length - 1] = { ...last, to: span.to };
    else merged.push(span);
  }
  return merged;
}

export function placeHeading(location: Recording["location"]) {
  if (location?.label) return location.label;
  const spans = location?.spans ?? [];
  if (new Set(spans.map((span) => `${placeName(span)}, ${span.country}`)).size > 1)
    return t("library.multipleLocations");
  return spans[0] && t("library.nearPlace", { place: placeName(spans[0]) });
}

function placeTime(span: PlaceSpan) {
  const clock = (value?: string) => {
    const date = value ? new Date(value) : undefined;
    return date && !Number.isNaN(date.getTime())
      ? date.toLocaleTimeString(undefined, { hour: "numeric", minute: "2-digit" })
      : undefined;
  };
  const first = clock(span.from), last = clock(span.to);
  return !first || !last ? t("library.rewindTime") : first === last ? first : `${first} – ${last}`;
}

function RecordingPlace({ record: r, saved, failed }: {
  record: Recording;
  saved: () => Promise<void>;
  failed: (error: unknown) => void;
}) {
  const { api } = useSession();
  const [editing, setEditing] = useState(false);
  const [label, setLabel] = useState(r.location?.label || "");
  const heading = placeHeading(r.location);
  const spans = placeSpans(r.location?.spans ?? []);
  return (
    <VStack gap={2} as="section" aria-label={t("library.placeLabel")}>
      <HStack gap={3} vAlign="center">
        {heading && <HStack gap={2} vAlign="center" className="grow" data-testid="echo.detail.location">
          <MapPin size={18} aria-hidden="true" /><b>{heading}</b>
        </HStack>}
        <Button
          label={r.location?.label ? t("library.editLabel") : heading ? t("library.addLabel") : t("library.addLocation")}
          variant="secondary"
          size="sm"
          onClick={() => setEditing(!editing)}
          data-testid="echo.location.edit"
        />
      </HStack>
      {r.location?.label && <span className="eyebrow">{t("library.yourLabel")}</span>}
      {(spans.length > 1 || (!!r.location?.label && spans.length > 0)) && spans.map((span, index) => (
        <VStack key={index} gap={0}>
          <span>{t("library.nearPlaceCountry", { place: placeName(span), country: span.country ?? "" })}</span>
          <small className="muted">{placeTime(span)}</small>
        </VStack>
      ))}
      {editing && <VStack gap={2}>
        <TextInput
          label={t("library.placeLabel")}
          value={label}
          onChange={setLabel}
          description={t("library.addNameSuchAsHome")}
          width="100%"
        />
        <Button
          label={t("library.savePlace")}
          variant="primary"
          clickAction={async () => {
            try {
              await api.mutate(`/listening/segments/${r.id}/location`, { label }, "PATCH");
              setEditing(false);
              await saved();
            } catch (e) {
              failed(e);
            }
          }}
        />
      </VStack>}
    </VStack>
  );
}

export function RecordingDetail({
  record: r,
  close,
  saved,
}: {
  record: Recording;
  close: () => void;
  saved: () => Promise<void>;
}) {
  const { api } = useSession();
  const [review, setReview] = useState<SpeakerReview>(
    r.speakerReview || {
      revision: 0,
      status: "unconfirmed",
      selfSpeakerIds: [],
      excludedUtteranceIds: [],
    },
  );
  const [error, setError] = useState<unknown>();
  const speakers = [
    ...new Set(
      r.utterances?.flatMap((u) => (u.speaker ? [u.speaker] : [])) || [],
    ),
  ];
  const [deleting, setDeleting] = useState(false);
  useNativeConfirm(deleting && macDesktop, { title: t("library.deleteThisRewindItsTranscript"), confirm: t("library.deleteRewind") }, async () => {
    await api.mutate(`/listening/segments/${r.id}`, {}, "DELETE");
    await saved();
  }, () => setDeleting(false));
  const sample = (speaker: string) =>
    r.utterances?.find((u) => u.speaker === speaker);
  const clock = (ms: number) =>
    `${Math.floor(ms / 60000)}:${String(Math.floor(ms / 1000) % 60).padStart(2, "0")}`;
  return (
    <Dialog
      isOpen
      onOpenChange={(v) => !v && close()}
      width={760}
      maxHeight="90dvh"
      purpose="form"
    >
      <DialogHeader
        title={t("app.rewind")}
        subtitle={dateTime(r.startedAt)}
        onOpenChange={(v) => !v && close()}
      />
      <DialogBody gap={5}>
        {!!error && <ErrorNotice error={error} />}
        <HStack gap={2}>
          <CopyText text={r.transcript || ""} />
          <Button
            label={t("library.deleteRewind")}
            variant="ghost"
            icon={<Trash2 />}
            onClick={() => setDeleting(!deleting)}
          />
        </HStack>
        {deleting && !macDesktop && (
          <VStack className="surface rewind-confirm" gap={4}>
            <Trash2 className="rewind-confirm-icon" strokeWidth={1.65} />
            <h3>{t("library.deleteThisRewindItsTranscript")}</h3>
            <Button
              label={t("library.deleteRewind")}
              variant="destructive"
              width="100%"
              clickAction={async () => {
                try {
                  await api.mutate(`/listening/segments/${r.id}`, {}, "DELETE");
                  await saved();
                } catch (e) {
                  setError(e);
                }
              }}
            />
            <Button
              label={t("settings.cancel")}
              variant="ghost"
              width="100%"
              onClick={() => setDeleting(false)}
            />
          </VStack>
        )}
        <RecordingPlace record={r} saved={saved} failed={setError} />
        {speakers.length > 0 && (
          <VStack gap={3}>
            <h3>
              {review.status === "confirmed"
                ? t("library.yourVoiceSelected")
                : review.status === "not_present"
                  ? t("library.youAreNotThisRewind")
                  : t("library.whichVoiceYours")}
            </h3>
            <p className="muted">
              {review.status === "confirmed"
                ? t("library.onlyYourSelectedSpeechCan")
                : t("library.thisRewindNotUsedMemories")}
            </p>
            <VStack gap={3}>
              {speakers.map((s) => (
                <VStack key={s} gap={2} className="surface rewind-voice">
                  <CheckboxInput
                    label={t("echoNoteSession.speakerValue", { value: speakers.indexOf(s) + 1 })}
                    value={review.selfSpeakerIds.includes(s)}
                    onChange={(checked) =>
                      setReview((v) => {
                        const ids = checked
                          ? [...v.selfSpeakerIds, s]
                          : v.selfSpeakerIds.filter((x) => x !== s);
                        return {
                          ...v,
                          selfSpeakerIds: ids,
                          status: ids.length ? "confirmed" : "unconfirmed",
                          excludedUtteranceIds: ids.length
                            ? v.excludedUtteranceIds
                            : [],
                        };
                      })
                    }
                  />
                  {sample(s) && <p>“{sample(s)!.text}”</p>}
                  {sample(s) && (
                    <small className="timestamp">
                      {clock(sample(s)!.startMs)}
                    </small>
                  )}
                </VStack>
              ))}
            </VStack>
            <Select
              label={t("library.yourVoice")}
              value={review.status}
              onChange={(v) =>
                setReview((x) => ({
                  ...x,
                  status: v as SpeakerReview["status"],
                  ...(v !== "confirmed"
                    ? { selfSpeakerIds: [], excludedUtteranceIds: [] }
                    : {}),
                }))
              }
              options={[
                { value: "unconfirmed", label: t("library.notSure") },
                { value: "confirmed", label: t("library.thisMe") },
                { value: "not_present", label: t("library.noneTheseMe") },
              ]}
            />
          </VStack>
        )}
        {r.utterances?.length ? (
          <VStack gap={4}>
            <hr className="rule" />
            {r.utterances.map((u) => (
              <VStack className="transcript-passage" gap={2} key={u.id}>
                <HStack gap={3} vAlign="center" wrap="wrap">
                  <mark className="speaker-badge">
                    {u.speaker
                      ? t("echoNoteSession.speakerValue", { value: speakers.indexOf(u.speaker) + 1 })
                      : t("echoNoteSession.unknownSpeaker")}
                  </mark>
                  <small className="timestamp">{clock(u.startMs)}</small>
                </HStack>
                <p>{u.text}</p>
                {u.speaker && review.selfSpeakerIds.includes(u.speaker) && (
                  <CheckboxInput
                    label={t("library.includeMemoriesMoments")}
                    value={!review.excludedUtteranceIds.includes(u.id)}
                    onChange={(checked) =>
                      setReview((v) => ({
                        ...v,
                        excludedUtteranceIds: checked
                          ? v.excludedUtteranceIds.filter((x) => x !== u.id)
                          : [...v.excludedUtteranceIds, u.id],
                      }))
                    }
                  />
                )}
              </VStack>
            ))}
          </VStack>
        ) : (
          <Markdown
            text={
              r.transcript ||
              (r.status === "transcribed"
                ? t("echoNoteSession.noSpeechWasDetected")
                : r.status === "failed"
                  ? t("library.couldnTTranscribeThisRewind")
                  : r.status === "pending"
                    ? t("library.queuedTranscription")
                    : t("chat.transcribing"))
            }
          />
        )}
        {speakers.length > 0 && (
          <Button
            label={t("settings.save")}
            variant="primary"
            width="100%"
            clickAction={async () => {
              try {
                await api.mutate(
                  `/listening/segments/${r.id}/speakers`,
                  review,
                  "PATCH",
                );
                await saved();
              } catch (e) {
                setError(e);
              }
            }}
          />
        )}
      </DialogBody>
    </Dialog>
  );
}
