import { t, interfaceLanguage } from "./i18n/runtime";
import { recordedBy } from "./family";
import { useDebugMode } from "./debug-mode";
import { useSlowRequest } from "./use-slow-request";
import { rewindUsageText } from "../../contracts/rewind-usage";
import { useCallback, useEffect, useRef, useState } from "react";
import {
  useInfiniteQuery,
  useQuery,
  useQueryClient,
} from "@tanstack/react-query";
import { AudioLines, BookOpen, FileText, Share } from "lucide-react";
import { ShareDialog } from "./ShareDialog";
import {
  VStack,
  HStack,
  Button,
  Loading,
  Empty,
  ErrorNotice,
  Eyebrow,
  Row,
  TopBar,
  dateTime,
  Confirm,
} from "./ui";
import { useSession } from "./session";
import { ApiError } from "./api/client";
import { RecordingDetail } from "./Library";
import type { Recording } from "./api/types";
import { CopyText } from "./content";
import { Widget } from "./Widget";
import {
  EchoPeople,
  EchoPersonPage,
  EchoSpeakerQuestions,
  EchoTranscript,
  RewindCompletionNotices,
  NoteConversations,
  NoteQuestion,
  RewindRetry,
  sessionStatusLabel,
  transcriptSpeaker,
  transcriptOffset,
  useEchoSession,
  type EchoSession,
  type EchoSpeakerLabel,
  type RewindCue,
} from "./EchoNoteSession";
import { RewindPlayerDock, useRewindPlayer } from "./RewindPlayer";
import { primeRewindAudio } from "./rewind-player";
import { bridgeError } from "./DesktopRewind";

import { rewindCompletion, rewindVisible } from "./rewind-completion";
import { recordingDuration, transcriptParagraphs, transcriptPlainText } from "./rewind-reading";

export interface NoteParagraph {
  text: string;
  sourceIds: string[];
}
/** One bullet: an optional bold lead, its text, and up to one level of sub-bullets. */
export interface NoteItem {
  lead?: string;
  text: string;
  sourceIds: string[];
  children?: NoteItem[];
  widget?: unknown;
}
/** One table cell: short text with its citations; empty text is an empty cell. */
export interface NoteTableCell {
  text: string;
  sourceIds: string[];
}
/** A comparison table under a section: items as rows sharing the same few columns. */
export interface NoteTable {
  caption?: string;
  columns: string[];
  rows: NoteTableCell[][];
}
export interface NoteSection {
  heading: string;
  kind: string;
  items?: NoteItem[];
  table?: NoteTable;
  /** Flattened items for readers written before items; ignored here. */
  paragraphs?: NoteParagraph[];
}
/** One chapter of the live timeline (contracts/echo-notes.md, Live entries). */
export interface NoteChapterItem extends NoteItem {
  startedAt: string;
  endedAt: string;
}
export interface NoteChapter {
  heading: string;
  startedAt: string;
  endedAt: string;
  items: NoteChapterItem[];
}
export interface NoteDocument {
  title: string;
  overview: NoteParagraph[];
  highlights?: NoteItem[];
  chapters?: NoteChapter[];
  sections: NoteSection[];
}
export interface NoteSource {
  id: string;
  recordingId: string;
  utteranceId: string | null;
  speaker: string | null;
  /** The saved name for this voice, when one is assigned in this Rewind. */
  speakerName?: string | null;
  isSelf: boolean;
  excludedFromMemory: boolean;
  text: string;
  startedAt: string;
  endedAt: string;
  timePrecision: "utterance" | "recording";
}
export interface EchoNote {
  id: string;
  /** The session the Note summarizes; equals `id` for Notes written per session. */
  sessionId?: string | null;
  status: "pending" | "ready" | "failed";
  title: string;
  summary: string | null;
  startedAt: string;
  endedAt: string;
  updatedAt: string;
  document?: NoteDocument | null;
  sources?: NoteSource[];
}
const noteTime = (value: string) =>
  new Date(value).toLocaleString(interfaceLanguage(), {
    dateStyle: "medium",
    timeStyle: "medium",
  });
const clockTime = (value: string) =>
  new Date(value).toLocaleTimeString(interfaceLanguage(), { timeStyle: "short" });
const sameDay = (a: Date, b: Date) => a.toDateString() === b.toDateString();
/** Today, Yesterday, or the weekday and date, as iOS labels a Rewind's day. */
export function rewindDay(value: string) {
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) return "";
  const today = new Date();
  if (sameDay(date, today)) return t("messageTime.today");
  const yesterday = new Date(today);
  yesterday.setDate(today.getDate() - 1);
  if (sameDay(date, yesterday)) return t("messageTime.yesterday");
  return date.toLocaleDateString(interfaceLanguage(), {
    weekday: "long",
    month: "long",
    day: "numeric",
  });
}
/** "4:15 PM – 4:39 PM", with the end date when the Rewind crosses midnight. */
const timeSpan = (startedAt: string, endedAt?: string | null) => {
  const start = new Date(startedAt);
  if (!endedAt) return clockTime(startedAt);
  const end = new Date(endedAt);
  return `${clockTime(startedAt)} – ${
    sameDay(start, end)
      ? clockTime(endedAt)
      : end.toLocaleString(interfaceLanguage(), {
          dateStyle: "medium",
          timeStyle: "short",
        })
  }`;
};
/**
 * Speaker references in note text become inline badges, as iOS draws them: "Speaker N" and every
 * saved name, matched on word boundaries so a short name never matches inside another word.
 */
export function speakerSegments(text: string, names: string[]) {
  const ranges: [number, number][] = [];
  for (const match of text.matchAll(
    /(?<![A-Za-z0-9_])Speaker [0-9]+(?![A-Za-z0-9_])/g,
  ))
    ranges.push([match.index, match.index + match[0].length]);
  const word = (c?: string) => !!c && /[A-Za-z0-9_]/.test(c);
  for (const name of new Set(names)) {
    if (!name || name.startsWith("Speaker ")) continue;
    for (
      let at = text.indexOf(name);
      at >= 0;
      at = text.indexOf(name, at + name.length)
    ) {
      const end = at + name.length;
      if (
        !(word(name[0]) && word(text[at - 1])) &&
        !(word(name.at(-1)) && word(text[end]))
      )
        ranges.push([at, end]);
    }
  }
  ranges.sort((a, b) => a[0] - b[0] || b[1] - a[1]);
  const segments: { text: string; speaker: boolean }[] = [];
  let cursor = 0;
  for (const [from, to] of ranges) {
    if (from < cursor) continue;
    if (cursor < from)
      segments.push({ text: text.slice(cursor, from), speaker: false });
    segments.push({ text: text.slice(from, to), speaker: true });
    cursor = to;
  }
  if (cursor < text.length)
    segments.push({ text: text.slice(cursor), speaker: false });
  return segments;
}
/** The Rewind library as iOS shows it: every session, newest first, with its summary or status. */
export function EchoNoteList({ open }: { open: (id: string) => void }) {
  const { api, account } = useSession();
  const bridge = window.impoDesktop;
  const scope = { account, ownerId: api.owner };
  const local = useQuery({
    queryKey: ["rewind-local", api.scope],
    queryFn: () => bridge?.rewindLocalList?.(scope).catch((error) => { throw bridgeError(error); }) ?? [],
    enabled: !!bridge?.rewindLocalList,
    networkMode: "always",
    refetchInterval: 5000,
    retry: false,
  });
  const [retryingLocal, setRetryingLocal] = useState<string>();
  const [localError, setLocalError] = useState<unknown>();
  const debug = useDebugMode();
  const query = useInfiniteQuery({
    queryKey: ["echo-notes", debug],
    initialPageParam: "",
    queryFn: ({ pageParam, signal }) =>
      api.get<{ sessions: EchoSession[]; nextCursor: string | null }>(
        `/listening/sessions?${new URLSearchParams({ ...(pageParam ? { cursor: pageParam } : {}), ...(debug ? { usage: "true" } : {}) })}`,
        signal,
      ),
    getNextPageParam: (page, _pages, cursor) =>
      page.nextCursor && page.nextCursor !== cursor
        ? page.nextCursor
        : undefined,
    retry: false,
  });
  const nextPage = useRef<HTMLDivElement>(null);
  useEffect(() => {
    if (
      !nextPage.current ||
      !query.hasNextPage ||
      query.isFetching ||
      query.isFetchNextPageError
    )
      return;
    // AppShell scrolls its content panel, not the window. Prefetch relative to
    // that panel so its clipping does not hide the observer's look-ahead area.
    let root = nextPage.current.parentElement;
    while (root && !/(auto|scroll)/.test(getComputedStyle(root).overflowY)) {
      root = root.parentElement;
    }
    const observer = new IntersectionObserver(
      ([entry]) => {
        if (entry?.isIntersecting) {
          observer.disconnect();
          void query.fetchNextPage({ cancelRefetch: false });
        }
      },
      { root, rootMargin: "300px 0px" },
    );
    observer.observe(nextPage.current);
    return () => observer.disconnect();
  }, [
    query.hasNextPage,
    query.isFetching,
    query.isFetchNextPageError,
    query.fetchNextPage,
  ]);
  const sessions =
    query.data?.pages
      .flatMap((page) => page.sessions)
      .filter(rewindVisible) ?? [];
  // Consecutive Rewinds of one calendar day share an eyebrow, as on iOS; order is unchanged.
  const days: { label: string; sessions: EchoSession[] }[] = [];
  for (const session of sessions) {
    const label = rewindDay(session.startedAt);
    const last = days.at(-1);
    if (last && last.label === label) last.sessions.push(session);
    else days.push({ label, sessions: [session] });
  }
  async function retryLocal(id: string) {
    if (!bridge?.rewindLocalRetry || retryingLocal) return;
    setRetryingLocal(id);
    setLocalError(undefined);
    try {
      await bridge.rewindLocalRetry({ ...scope, id });
      void query.refetch();
    } catch (error) {
      setLocalError(bridgeError(error));
    } finally {
      setRetryingLocal(undefined);
      void local.refetch();
    }
  }
  return (
    <VStack gap={1} className="rewind-library">
      {!!local.data?.length && <VStack gap={3} className="rewind-day">
        <Eyebrow>{t("localRewind.legacy")}</Eyebrow>
        {local.data.map((item) => <HStack key={item.id} gap={3} vAlign="center" wrap="wrap" data-testid={`echo.local.${item.id}`}>
          <AudioLines className="row-icon" size={20} strokeWidth={1.5} aria-hidden="true" />
          <VStack className="grow" gap={1}>
            <small className="muted">{[
              dateTime(new Date(item.startedAt).toISOString()),
              recordingDuration(new Date(item.startedAt).toISOString(), new Date(item.endedAt).toISOString()),
            ].filter(Boolean).join(" · ")}</small>
            <span className="row-title">{t("app.rewind")}</span>
            <small className="muted">{t(item.syncing ? "rewind.localSyncing" : item.blocked ? "rewind.localBlocked" : "localRewind.legacyWaiting")}</small>
          </VStack>
          {bridge?.rewindLocalRetry && <Confirm label={t("localRewind.legacySend")} triggerVariant="secondary"
            title={t("localRewind.legacySend")} description={t("localRewind.legacyConsent")}
            isDisabled={item.syncing || !!retryingLocal} action={() => retryLocal(item.id)} />}
          {bridge?.rewindLocalDelete && <Confirm label={t("ui.delete")} title={t("rewind.localDeleteTitle")}
            description={t("rewind.localDeleteDescription")}
            triggerVariant="secondary" isDisabled={item.syncing || retryingLocal === item.id}
            action={async () => {
              try {
                await bridge.rewindLocalDelete?.({ ...scope, id: item.id });
                setLocalError(undefined);
                void local.refetch();
              } catch (error) { throw bridgeError(error); }
            }} />}
        </HStack>)}
      </VStack>}
      {localError != null && <ErrorNotice error={localError} />}
      {local.error && <ErrorNotice error={local.error} retry={() => void local.refetch()} />}
      {query.isPending ? (
        <Loading label={t("echoNotes.loadingRewinds")} />
      ) : query.error && !query.data ? (
        <ErrorNotice error={query.error} retry={() => void query.refetch()} />
      ) : !sessions.length && !local.data?.length ? (
        <Empty
          icon={AudioLines}
          title={t("echoNotes.placeYourConversations")}
          body={t("echoNotes.startRewindWhenEndsFind")}
        />
      ) : (
        days.map((day) => (
          <VStack key={day.label} gap={1} className="rewind-day">
            <Eyebrow>{day.label}</Eyebrow>
            {day.sessions.map((session) => (
              <Row
                key={session.id}
                icon={BookOpen}
                title={session.title ?? t("app.rewind")}
                detail={
                  <>
                    {[
                      clockTime(session.startedAt),
                      recordingDuration(session.startedAt, session.endedAt),
                      // contracts/family.md, Authorship: who recorded it, when someone else did.
                      recordedBy(session.author),
                    ].filter(Boolean).join(" · ")}
                    <span className="rewind-row-summary">
                      {rewindCompletion(session).messages[0] ?? session.summary ?? sessionStatusLabel(session.status, session)}
                    </span>
                    {debug && <span className="rewind-row-summary">{rewindUsageText(session.transcriptionUsage)}</span>}
                  </>
                }
                onClick={() => open(session.id)}
              />
            ))}
          </VStack>
        ))
      )}
      {query.hasNextPage && (
        <VStack
          ref={nextPage}
          minHeight="var(--spacing-1)"
          data-testid="echo.notes-next"
        >
          {query.isFetchingNextPage && <Loading label={t("echoNotes.loadingRewinds")} />}
          {query.isFetchNextPageError && (
            <ErrorNotice
              error={query.error}
              retry={() => void query.fetchNextPage({ cancelRefetch: false })}
            />
          )}
        </VStack>
      )}
      {query.isRefetchError && (
        <ErrorNotice error={query.error} retry={() => void query.refetch()} />
      )}
    </VStack>
  );
}
const sectionItems = (section: NoteSection): NoteItem[] =>
  section.items ??
  (section.paragraphs ?? []).map((p) => ({
    text: p.text,
    sourceIds: p.sourceIds,
  }));
const bullets = (items: NoteItem[], depth = 0): string[] =>
  items.flatMap((item) => [
    `${"  ".repeat(depth)}${depth ? "– " : "• "}${item.lead ? `${item.lead}: ` : ""}${item.text}`,
    ...bullets(item.children ?? [], depth + 1),
  ]);
/** A table row as one line: the first cell, then each filled column as "column: text". */
const tableRowText = (table: NoteTable, row: NoteTableCell[]) => {
  const rest = row
    .slice(1)
    .flatMap((cell, index) =>
      cell.text ? [`${table.columns[index + 1]}: ${cell.text}`] : [],
    );
  return rest.length
    ? `${row[0]?.text} — ${rest.join(" · ")}`
    : (row[0]?.text ?? "");
};
const tableLines = (table?: NoteTable) =>
  table
    ? [
        ...(table.caption ? [table.caption] : []),
        ...table.rows.map((row) => `• ${tableRowText(table, row)}`),
      ]
    : [];
export const notePlainText = (document: NoteDocument) =>
  [
    document.title,
    ...document.overview.map((p) => p.text),
    ...bullets(document.highlights ?? []),
    ...(document.chapters ?? []).flatMap((chapter) => [
      chapter.heading,
      ...bullets(chapter.items),
    ]),
    ...document.sections.flatMap((section) => [
      section.heading,
      ...bullets(sectionItems(section)),
      ...tableLines(section.table),
    ]),
  ].join("\n\n");
/** Chapters cycle through five tones so the timeline reads as distinct topics. */
export const chapterTone = (index: number) => index % 5;
/** Citation numbers in first-appearance order across the whole document. */
const citationNumbers = (document: NoteDocument) => {
  const numbers = new Map<string, number>();
  const add = (ids: string[]) =>
    ids.forEach((id) => {
      if (!numbers.has(id)) numbers.set(id, numbers.size + 1);
    });
  const walk = (items: NoteItem[]) =>
    items.forEach((item) => {
      add(item.sourceIds);
      walk(item.children ?? []);
    });
  document.overview.forEach((p) => add(p.sourceIds));
  walk(document.highlights ?? []);
  (document.chapters ?? []).forEach((chapter) => walk(chapter.items));
  document.sections.forEach((section) => {
    walk(sectionItems(section));
    section.table?.rows.forEach((row) =>
      row.forEach((cell) => add(cell.sourceIds)),
    );
  });
  return numbers;
};
/** Live chapters before the Note exists are numbered the same way. */
const liveDocument = (chapters: NoteChapter[]): NoteDocument => ({
  title: "",
  overview: [],
  chapters,
  sections: [],
});
const speakerLabel = (source: NoteSource, sources: NoteSource[]) =>
  source.speakerName
    ? source.speakerName
    : source.isSelf
      ? t("settings.you")
      : source.speaker
        ? t("echoNoteSession.speakerValue", { value: [...new Set(sources.filter((s) => s.recordingId === source.recordingId).flatMap((s) => (s.speaker ? [s.speaker] : [])))].indexOf(source.speaker) + 1 })
        : t("echoNoteSession.unknownSpeaker");

export function EchoNoteReader({
  id,
  back,
  at,
  seen,
}: {
  id: string;
  back: () => void;
  at?: number;
  seen?: () => void;
}) {
  const { api } = useSession();
  const cache = useQueryClient();
  const [sharing, setSharing] = useState(false);
  const session = useEchoSession(id);
  const query = useQuery({
    queryKey: ["echo-note", id],
    enabled: !session.isPending && session.data?.session.transcriptionRoute !== "device",
    queryFn: ({ signal }) =>
      api.get<{ note: EchoNote }>(`/echo/notes/${id}`, signal),
    // A note is rewritten in place after a change; a `rewind` notice re-reads it (contracts/sync.md).
    retry: (count, error) =>
      !(error instanceof ApiError && error.status === 404) && count < 2,
  });
  const note =
    query.data?.note?.status === "ready" ? query.data.note : undefined;
  const [view, setView] = useState<"note" | "transcript">("note");
  const [editing, setEditing] = useState<EchoSpeakerLabel>();
  const refreshAll = async () => {
    await Promise.all([session.refetch(), query.refetch()]);
    await cache.invalidateQueries({ queryKey: ["echo-notes"] });
  };
  const current = session.data?.session;
  const waiting = (!current && !note && (session.isPending || query.isLoading))
    || (view === "transcript" && session.isPending);
  const waitingForNote = view === "note" && !!current?.noteId && !note && query.isPending;
  const [attempt, setAttempt] = useState(0);
  const slow = useSlowRequest(waiting || waitingForNote ? `${api.scope}:${id}:${attempt}` : undefined);
  function retryRead() {
    setAttempt(n => n + 1);
    if (session.isPending) void cache.cancelQueries({ queryKey: ["echo-session", id] });
    if (query.isPending) void cache.cancelQueries({ queryKey: ["echo-note", id] });
    void session.refetch();
    void query.refetch();
  }
  // One open citation at a time: the source id and the item it was opened under.
  const [open, setOpen] = useState<{ sourceId: string; key: string }>();
  const [record, setRecord] = useState<Recording>();
  const [error, setError] = useState<unknown>();
  const [cue, setCue] = useState<RewindCue>();
  const [marked, setMarked] = useState<string>();
  const [cuedAt, setCuedAt] = useState<number>();
  if (at !== cuedAt) {
    setCuedAt(at);
    if (at !== undefined) {
      setView("transcript");
      setEditing(undefined);
      setCue({ time: at });
    }
  }
  useEffect(() => {
    if (at !== undefined) seen?.();
  }, [at, seen]);
  const cueTaken = useCallback((paragraph: string | undefined) => {
    setCue(undefined);
    setMarked(paragraph);
  }, []);
  const incomplete = !!current && rewindCompletion(current).messages.length > 0;
  const preparing = current?.status === "ended" || current?.status === "summarizing";
  const player = useRewindPlayer(current?.id, !!current?.audioAvailable);
  const [activeDevicePlayer, setActiveDevicePlayer] = useState<typeof player>();
  useEffect(() => {
    if (current?.transcriptionRoute === "device") return () => player?.detach();
  }, [player, current?.transcriptionRoute]);
  const document = note?.document;
  // Before the Note exists, the live chapters cite the speech so far (contracts/echo-notes.md, Reading while live).
  const liveChapters =
    !note && current?.live?.chapters?.length
      ? current.live.chapters
      : undefined;
  const sources = note?.sources ?? current?.live?.transcription ?? [];
  const numbers = document
    ? citationNumbers(document)
    : liveChapters
      ? citationNumbers(liveDocument(liveChapters))
      : new Map<string, number>();
  const toggle = (sourceId: string, key: string) =>
    setOpen((current) =>
      current?.sourceId === sourceId && current.key === key
        ? undefined
        : { sourceId, key },
    );
  const cites = (ids: string[], key: string) => {
    const shown = ids.slice(0, 4);
    const rest = ids.slice(4);
    return (
      <span className="note-cites">
        {shown.map((sourceId) => (
          <button
            key={sourceId}
            type="button"
            className="note-cite"
            aria-label={t("echoNotes.sourceValue", { value: numbers.get(sourceId) ?? "?" })}
            aria-expanded={open?.sourceId === sourceId && open.key === key}
            onClick={() => toggle(sourceId, key)}
          >
            <span className="note-cite-ring">
              {numbers.get(sourceId) ?? "?"}
            </span>
          </button>
        ))}
        {rest.length > 0 && (
          <button
            type="button"
            className="note-cite"
            aria-label={t("echoNotes.moreSources", { count: rest.length })}
            aria-expanded={open?.sourceId === rest[0] && open.key === key}
            onClick={() => toggle(rest[0]!, key)}
          >
            +{rest.length}
          </button>
        )}
      </span>
    );
  };
  const speakerNames = (current?.speakerLabels?.items ?? []).flatMap(
    (person) => (person.name ? [person.name] : []),
  );
  const spoken = (text: string) =>
    speakerSegments(text, speakerNames).map((segment, index) =>
      segment.speaker ? (
        <mark key={index} className="speaker-badge">
          {segment.text}
        </mark>
      ) : (
        segment.text
      ),
    );
  const sourcePanel = (key: string) => {
    const source =
      open?.key === key
        ? sources.find((s) => s.id === open.sourceId)
        : undefined;
    if (!source) return null;
    return (
      <VStack gap={3} className="surface note-source">
        <HStack gap={3} wrap="wrap" vAlign="center">
          <small className="note-cite-ring note-source-number">
            {numbers.get(source.id)}
          </small>
          <mark className="speaker-badge">{speakerLabel(source, sources)}</mark>
          <small className="timestamp">
            {source.timePrecision === "utterance" ? t("echoNotes.around") : t("echoNotes.rewind")}
            {noteTime(source.startedAt)} – {noteTime(source.endedAt)}
          </small>
        </HStack>
        <p className="note-source-text">{source.text}</p>
        <HStack gap={2} wrap="wrap">
          <Button
            label={t("echoNotes.openOriginalRewind")}
            variant="secondary"
            size="sm"
            clickAction={async () => {
              try {
                const page = await api.get<{ segments: Recording[] }>(
                  `/listening/segments?ids=${source.recordingId}`,
                );
                if (!page.segments[0])
                  throw new Error(t("echoNotes.thisRewindCouldnTBe"));
                setRecord(page.segments[0]);
                setError(undefined);
              } catch (error) {
                setError(error);
                await query.refetch();
              }
            }}
          />
          <Button
            label={t("echoNotes.close")}
            variant="ghost"
            size="sm"
            onClick={() => setOpen(undefined)}
          />
        </HStack>
      </VStack>
    );
  };
  const paragraphs = (items: NoteParagraph[], chapter: string) =>
    items.map((p, index) => {
      const key = `${chapter}:${index}`;
      return (
        <div key={key}>
          <p className="note-paragraph">
            {spoken(p.text)}
            {cites(p.sourceIds, key)}
          </p>
          {sourcePanel(key)}
        </div>
      );
    });
  const list = (items: NoteItem[], chapter: string, depth = 0) => (
    <ul className={depth ? undefined : "note-list"}>
      {items.map((item, index) => {
        const key = `${chapter}:${index}`;
        return (
          <li key={key}>
            {item.lead && <strong>{item.lead}: </strong>}
            {spoken(item.text)}
            {cites(item.sourceIds, key)}
            {sourcePanel(key)}
            {item.widget ? <Widget json={JSON.stringify(item.widget)} readOnly /> : null}
            {item.children?.length ? list(item.children, key, depth + 1) : null}
          </li>
        );
      })}
    </ul>
  );
  const table = (table: NoteTable, key: string) => (
    <div className="note-table-wrap">
      {table.caption && <p className="note-table-caption">{table.caption}</p>}
      <table className="note-table">
        <thead>
          <tr>
            {table.columns.map((column, index) => (
              <th key={index} scope="col">
                {column}
              </th>
            ))}
          </tr>
        </thead>
        <tbody>
          {table.rows.map((row, rowIndex) => (
            <tr key={rowIndex}>
              {row.map((cell, cellIndex) => {
                const cellKey = `${key}:r${rowIndex}c${cellIndex}`;
                return cellIndex === 0 ? (
                  <th key={cellIndex} scope="row">
                    {cell.text}
                    {cites(cell.sourceIds, cellKey)}
                    {sourcePanel(cellKey)}
                  </th>
                ) : (
                  <td key={cellIndex}>
                    {cell.text ? (
                      <>
                        {cell.text}
                        {cites(cell.sourceIds, cellKey)}
                        {sourcePanel(cellKey)}
                      </>
                    ) : (
                      <span className="muted" aria-label={t("echoNotes.notSaid")}>
                        –
                      </span>
                    )}
                  </td>
                );
              })}
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
  const chapterList = (chapters: NoteChapter[], live: boolean) => (
    <VStack gap={6} className="note-chapters">
      {chapters.map((chapter, index) => (
        <section
          className="note-chapter"
          data-tone={chapterTone(index)}
          key={`chapter:${index}`}
        >
          <HStack gap={3} hAlign="between" vAlign="center">
            <h3 className="chapter-chip">{chapter.heading}</h3>
            <small className="timestamp">
              {current
                ? transcriptOffset(current.startedAt, chapter.startedAt)
                : noteTime(chapter.startedAt)}
            </small>
          </HStack>
          <div className="chapter-body">
            {list(chapter.items, `chapter:${index}`)}
          </div>
        </section>
      ))}
      {live && (
        <p className="note-hint" role="status">
          {chapters.length
            ? t("echoNotes.stillListeningNewNotesAre")
            : t("echoNotes.listeningFirstNotesAppearAfter")}
        </p>
      )}
    </VStack>
  );
  const highlights = document?.highlights ?? [];
  const title = note?.title ?? current?.title ?? t("echoNotes.rewinds");
  const startedAt = note?.startedAt ?? current?.startedAt;
  const endedAt = note ? note.endedAt : current?.endedAt;
  const changed = async () => {
    await refreshAll();
  };
  if (current?.transcriptionRoute === "device")
    return (
      <>
        <TopBar title={t("app.rewind")} onBack={back} trailing={<></>} />
        <VStack className="page rewind-reader" gap={4}>
          <h2 className="page-title">{current.title || dateTime(current.startedAt)}</h2>
          <p role="status">{sessionStatusLabel(current.status, current)}</p>
          {current.summary && <p style={{ whiteSpace: "pre-wrap" }}>{current.summary}</p>}
          <p className="muted">{t("localRewind.cloudHint")}</p>
          {player && player !== activeDevicePlayer && <Button label={t("rewindPlayer.play")} variant="secondary"
            onClick={() => { primeRewindAudio(); player.attach(); player.cue(Date.parse(current.startedAt)); setActiveDevicePlayer(player); }} />}
        </VStack>
        {player && player === activeDevicePlayer && <RewindPlayerDock player={player} timeZone={current.timeZone} />}
      </>
    );
  if (editing && current?.speakerLabels)
    return (
      <EchoPersonPage
        sessionId={current.id}
        person={editing}
        labels={current.speakerLabels}
        close={() => setEditing(undefined)}
        changed={changed}
      />
    );
  if (view === "transcript" && current)
    return (
      <>
        <TopBar title={t("echoNoteSession.transcript")} onBack={() => setView("note")} trailing={
          (current.transcription ?? current.live?.transcription)?.length ? <CopyText text={transcriptPlainText(
            transcriptParagraphs(current.transcription ?? current.live?.transcription ?? [], current.speakers?.status === "done"),
            source => transcriptSpeaker(source, current.speakers?.status === "done"),
          )} /> : undefined
        } />
        <VStack className="page rewind-reader" gap={6}>
          <VStack gap={2} className="page-heading">
            <h2 className="page-title">{title}</h2>
            {startedAt && (
              <p className="lede">
                {rewindDay(startedAt)} · {timeSpan(startedAt, endedAt)}
                {recordedBy(current.author) && ` · ${recordedBy(current.author)}`}
              </p>
            )}
          </VStack>
          <EchoPeople session={current} edit={setEditing} />
          <EchoTranscript
            session={current}
            player={player}
            cue={cue}
            marked={marked}
            onCue={cueTaken}
          />
        </VStack>
        {player && <RewindPlayerDock player={player} timeZone={current.timeZone} />}
      </>
    );
  const missing = query.error instanceof ApiError && query.error.status === 404;
  const deleted = missing && session.error instanceof ApiError && session.error.status === 404;
  const loadingFeedback = (
    <VStack hAlign="center" gap={2} className="rewind-wait">
      <Loading label={t(slow ? "echoNotes.delayed" : "echoNotes.loadingRewind")} />
      {slow && (
        <HStack gap={2} wrap="wrap" hAlign="center">
          <Button label={t("app.tryAgain")} variant="primary" size="lg" onClick={retryRead} />
          <Button label={t("ui.back")} variant="secondary" size="lg" onClick={back} />
        </HStack>
      )}
    </VStack>
  );
  return (
    <>
      <TopBar
        title={t("echoNotes.rewinds")}
        onBack={back}
        trailing={
          // A public link to the Note (contracts/shares.md). There is no Copy button: the Note's text is selectable.
          document ? (
            <Button
              className="reply-action"
              label={t("messageActionSurface.share")}
              tooltip={t("messageActionSurface.share")}
              variant="ghost"
              size="sm"
              isIconOnly
              icon={<Share />}
              onClick={() => setSharing(true)}
            />
          ) : (
            <></>
          )
        }
      />
      {sharing && document && (
        <ShareDialog
          source={{ path: `/echo/notes/${encodeURIComponent(id)}/share`, noun: "Rewind" }}
          text={notePlainText(document)}
          onClose={() => setSharing(false)}
        />
      )}
      <VStack className="page rewind-reader" gap={6}>
        {waiting ? loadingFeedback : !note && !current && !deleted && (session.error || (query.error && !missing)) ? (
          <ErrorNotice error={session.error ?? query.error} retry={retryRead} />
        ) : note || current ? (
          <VStack gap={6} className="note-document">
            {session.error && !current && <ErrorNotice error={session.error} retry={retryRead} />}
            {query.error && !missing && !note && <ErrorNotice error={query.error} retry={retryRead} />}
            {current && <EchoPeople session={current} edit={setEditing} />}
            {current && <RewindCompletionNotices session={current} />}
            <VStack gap={2} className="page-heading">
              {startedAt && <Eyebrow>{rewindDay(startedAt)}</Eyebrow>}
              <h2 className="page-title">{title}</h2>
              {startedAt && (
                <p className="lede">
                  {timeSpan(startedAt, endedAt)}
                  {recordedBy(current?.author) &&
                    ` · ${recordedBy(current?.author)}`}
                </p>
              )}
            </VStack>
            {current && (
              <VStack gap={3} className="note-session" data-testid="echo.open-transcript">
                <Row
                  icon={FileText}
                  title={t("echoNoteSession.transcript")}
                  detail={t("echoNotes.readFullConversation")}
                  onClick={() => setView("transcript")}
                />
              </VStack>
            )}
            {document && current && (
              <EchoSpeakerQuestions session={current} changed={changed} />
            )}
            {waitingForNote && loadingFeedback}
            {!waitingForNote && current && (preparing || (!note && !incomplete)) && (
              <p
                className={`status${current.status === "failed" ? " attention" : ""}`}
                role="status"
              >
                {sessionStatusLabel(current.status)}
              </p>
            )}
            {!incomplete && current && <RewindRetry session={current} />}
            {!note && current?.live && (
              <VStack as="article" gap={6} aria-label={t("echoNotes.liveRewindNote")}>
                {chapterList(
                  current.live.chapters,
                  current.status === "recording",
                )}
              </VStack>
            )}
            {!!error && <ErrorNotice error={error} />}
            {document && (
              <VStack as="article" gap={6} aria-label={t("echoNotes.rewindNoteDocument")}>
                {document.overview.length > 0 && (
                  <VStack as="section" gap={3}>
                    {paragraphs(document.overview, "overview")}
                  </VStack>
                )}
                {highlights.length > 0 && (
                  <div className="note-highlights" aria-label={t("echoNotes.highlights")}>
                    {list(highlights, "highlights")}
                  </div>
                )}
                {document.chapters?.length
                  ? chapterList(document.chapters, false)
                  : null}
                {document.sections.map((section, index) => (
                  <VStack as="section" gap={3} key={index}>
                    <h3 className="note-section-heading">{section.heading}</h3>
                    {sectionItems(section).length > 0 &&
                      list(sectionItems(section), String(index))}
                    {section.table && table(section.table, `table:${index}`)}
                  </VStack>
                ))}
                <small className="note-hint">
                  {t("echoNotes.fromYourRewindsUpdated")} {dateTime(note.updatedAt)}
                </small>
              </VStack>
            )}
            {note && <NoteConversations noteId={id} />}
          </VStack>
        ) : (
          <p className="muted">{t("echoNotes.thatRewindWasDeleted")}</p>
        )}
      </VStack>
      {note && (
        <div className="note-composer-dock">
          <NoteQuestion noteId={id} />
        </div>
      )}
      {record && (
        <RecordingDetail
          record={record}
          close={() => setRecord(undefined)}
          saved={async () => {
            setRecord(undefined);
            setOpen(undefined);
            await query.refetch();
            await cache.invalidateQueries({ queryKey: ["echo-notes"] });
          }}
        />
      )}
    </>
  );
}
