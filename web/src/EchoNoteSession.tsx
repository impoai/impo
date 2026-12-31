import { t } from "./i18n/runtime";
import { useDebugMode } from "./debug-mode";
import { rewindUsageText, type RewindTranscriptionUsage } from "../../contracts/rewind-usage";
import { memo, useEffect, useMemo, useRef, type KeyboardEvent, type MouseEvent } from "react";
import { useQuery } from "@tanstack/react-query";
import { MessageCircle } from "lucide-react";
import { VStack, ErrorNotice, Eyebrow, Row } from "./ui";
import { useSession } from "./session";
import { rewindCompletion, rewindEmptyText } from "./rewind-completion";
import { transcriptParagraphs, type TranscriptParagraph } from "./rewind-reading";
import { activeParagraph, paragraphSpans } from "./rewind-audio";
import type { RewindPlayer } from "./rewind-player";
import { revealParagraph, scrollParent, useRewindPlayerValue } from "./RewindPlayer";
import { rewindAudioCopy } from "./RewindAudioChoice";
import type { MessageAuthor, RewindAudioChoice, Task } from "./api/types";
import type { NoteChapter, NoteSource } from "./EchoNotes";

/** `GET /listening/sessions/:id`; see contracts/echo-sessions.md. */
export interface EchoSession {
  transcriptionRoute?: "device" | "cloud";
  deviceAudio?: boolean;
  deviceSummary?: boolean;
  id: string;
  /** Who recorded it, in a Family context (contracts/family.md, Authorship). */
  author?: MessageAuthor;
  transcriptionUsage?: RewindTranscriptionUsage;
  startedAt: string;
  endedAt: string | null;
  status: string;
  noteId: string | null;
  title?: string | null;
  summary?: string | null;
  transcription?: NoteSource[] | null;
  transcriptionIncomplete?: boolean | null;
  missingBatchCount?: number | null;
  chaptersIncomplete?: boolean | null;
  timeZone?: string;
  audioRetention?: RewindAudioChoice | null;
  audioAvailable?: boolean;
  /** While there is no Note: the chapters written so far and the speech up to the watermark. */
  live?: {
    chapters: NoteChapter[];
    transcription: NoteSource[];
    coveredUntil: string | null;
    watermark: string | null;
  } | null;
}

/** Same wording as the iOS Recordings list. */
export function sessionStatusLabel(status: string, session?: EchoSession) {
  if (session?.transcriptionRoute === "device") {
    if (status === "failed") return t("localRewind.syncFailed");
    if (status === "ended" || status === "recording") return t("localRewind.waiting");
    if (status === "empty" && session.audioAvailable) return t("localRewind.synced");
  }
  const message = session && rewindCompletion(session).messages[0];
  if (message) return message;
  switch (status) {
    case "recording":
      return t("echoNoteSession.rewindNotesAreWrittenAs");
    case "ended":
    case "summarizing":
      return t("echoNoteSession.preparingSummary");
    case "empty":
      return t("echoNoteSession.noSpeechWasDetected");
    case "failed":
      return t("echoNoteSession.summaryCouldnTBeCompleted");
    default:
      return t("echoNoteSession.summaryReady");
  }
}
export const sessionProcessing = (status: string) =>
  ["recording", "ended", "summarizing"].includes(status);

export function useEchoSession(id: string) {
  const { api } = useSession();
  const debug = useDebugMode();
  return useQuery({
    queryKey: ["echo-session", id, debug],
    queryFn: ({ signal }) =>
      api.get<{ session: EchoSession }>(`/listening/sessions/${id}${debug ? "?usage=true" : ""}`, signal),
    refetchInterval: query => {
      const item = query.state.data?.session;
      return item?.transcriptionRoute === "device" && sessionProcessing(item.status) ? 8000 : false;
    },
  });
}

export function transcriptOffset(startedAt: string, at: string) {
  const seconds = Math.max(
    0,
    Math.floor((Date.parse(at) - Date.parse(startedAt)) / 1000) || 0,
  );
  const part = (n: number) => String(n).padStart(2, "0");
  return `${part(Math.floor(seconds / 3600))}:${part(Math.floor(seconds / 60) % 60)}:${part(seconds % 60)}`;
}

export interface RewindCue {
  time: number;
}

const scrollKeys = new Set(["ArrowUp", "ArrowDown", "PageUp", "PageDown", "Home", "End", " "]);
const passageOf = (target: EventTarget | null) =>
  target instanceof Element ? target.closest<HTMLElement>("[data-paragraph]") : null;

const TranscriptPassage = memo(function TranscriptPassage({
  paragraph,
  offset,
  active,
  playable,
  focusable,
}: {
  paragraph: TranscriptParagraph;
  offset: string;
  active: boolean;
  playable: boolean;
  focusable: boolean;
}) {
  return (
    <VStack
      gap={2}
      className="transcript-passage"
      data-paragraph={paragraph.id}
      data-playable={playable ? "" : undefined}
      data-active={active ? "" : undefined}
      aria-current={active ? "true" : undefined}
      tabIndex={playable ? (focusable ? 0 : -1) : undefined}
    >
      <p title={offset}>{paragraph.text}</p>
    </VStack>
  );
});

export function EchoTranscript({
  session,
  player,
  cue,
  marked,
  onCue,
}: {
  session: EchoSession;
  player?: RewindPlayer;
  cue?: RewindCue;
  marked?: string;
  onCue?: (paragraph: string | undefined) => void;
}) {
  const sources = session.transcription ?? session.live?.transcription;
  const partial = !session.transcription;
  const paragraphs = useMemo(() => transcriptParagraphs(sources ?? [], false), [sources]);
  const rows = useMemo(
    () =>
      paragraphs.map((paragraph) => ({
        paragraph,
        offset: transcriptOffset(session.startedAt, paragraph.source.startedAt),
      })),
    [paragraphs, session.startedAt],
  );
  const spans = useMemo(() => paragraphSpans(paragraphs, sources ?? []), [paragraphs, sources]);
  const played = useRewindPlayerValue(player, (state) => state.paragraph, undefined);
  const following = useRewindPlayerValue(player, (state) => state.following, true);
  const ready = useRewindPlayerValue(player, (state) => state.phase === "ready", false);
  const active = ready ? played : marked;
  const list = useRef<HTMLDivElement>(null);
  const revealed = useRef<string>(undefined);
  const reveal = (id: string) => {
    const passage = list.current?.querySelector<HTMLElement>(
      `[data-paragraph="${CSS.escape(id)}"]`,
    );
    if (!passage) return false;
    revealed.current = id;
    revealParagraph(passage);
    return true;
  };
  useEffect(() => {
    player?.setParagraphs(paragraphs, sources ?? []);
  }, [player, paragraphs, sources]);
  useEffect(() => {
    if (!player) return;
    player.attach();
    return () => player.detach();
  }, [player]);
  useEffect(() => {
    if (!cue) return;
    const paragraph = activeParagraph(spans, cue.time);
    if (player) player.cue(cue.time);
    else if (paragraph) reveal(paragraph);
    onCue?.(paragraph);
  }, [cue, player, spans, onCue]);
  useEffect(() => {
    if (!following) revealed.current = undefined;
    else if (active && revealed.current !== active) reveal(active);
  }, [active, following]);
  useEffect(() => {
    const scroller = player && scrollParent(list.current);
    if (!player || !scroller) return;
    const outside = (target: EventTarget | null) =>
      !(target instanceof Element && target.closest(".rewind-player-dock"));
    const moved = (event: Event) => {
      if (outside(event.target)) player.follow(false);
    };
    const pressed = (event: PointerEvent) => {
      if (event.target === scroller) player.follow(false);
    };
    const scrolled = (event: globalThis.KeyboardEvent) => {
      if (scrollKeys.has(event.key) && outside(event.target)) player.follow(false);
    };
    scroller.addEventListener("wheel", moved, { passive: true });
    scroller.addEventListener("touchmove", moved, { passive: true });
    scroller.addEventListener("pointerdown", pressed);
    scroller.addEventListener("keydown", scrolled);
    return () => {
      scroller.removeEventListener("wheel", moved);
      scroller.removeEventListener("touchmove", moved);
      scroller.removeEventListener("pointerdown", pressed);
      scroller.removeEventListener("keydown", scrolled);
    };
  }, [player]);
  const focusable = active ?? paragraphs[0]?.id;
  const clicked = (event: MouseEvent<HTMLElement>) => {
    const id = passageOf(event.target)?.dataset.paragraph;
    const selection = window.getSelection();
    if (!id || (selection && !selection.isCollapsed && selection.toString().trim())) return;
    player?.playParagraph(id);
  };
  const keyed = (event: KeyboardEvent<HTMLElement>) => {
    const passage = event.target instanceof HTMLElement && event.target.dataset.paragraph ? event.target : null;
    if (!passage || event.metaKey || event.ctrlKey || event.altKey) return;
    if (event.key === "Enter" || event.key === " ") {
      event.preventDefault();
      player?.playParagraph(passage.dataset.paragraph!);
      return;
    }
    if (event.key !== "ArrowDown" && event.key !== "ArrowUp") return;
    let next = event.key === "ArrowDown" ? passage.nextElementSibling : passage.previousElementSibling;
    while (next && !(next instanceof HTMLElement && next.dataset.paragraph))
      next = event.key === "ArrowDown" ? next.nextElementSibling : next.previousElementSibling;
    if (!(next instanceof HTMLElement)) return;
    event.preventDefault();
    next.focus();
  };
  return (
    <VStack
      gap={6}
      aria-label={t("echoNoteSession.transcript")}
      className="echo-transcript"
      ref={list}
      onClick={player ? clicked : undefined}
      onKeyDown={player ? keyed : undefined}
    >
      <RewindUsage session={session} />
      <RewindCompletionNotices session={session} />
      {!session.audioAvailable && session.audioRetention === "delete" && (
        <p className="note-hint">{rewindAudioCopy.notKept}</p>
      )}
      {partial && sources && (
        <p className="muted" role="status">
          {session.status === "recording"
            ? t("echoNoteSession.transcriptionSoFarContinuesWhile")
            : t("echoNoteSession.transcriptionSoFarRestStill")}
        </p>
      )}
      {!rows.length && (
        <p className="muted">
          {rewindCompletion(session).sourceIncomplete || !sessionProcessing(session.status)
            ? rewindEmptyText(session)
            : sources ? t("echoNoteSession.nothingTranscribedYet") : t("echoNoteSession.fullTranscriptionWillAppearHere")}
        </p>
      )}
      {rows.map(({ paragraph, offset }) => (
        <TranscriptPassage
          key={paragraph.id}
          paragraph={paragraph}
          offset={offset}
          active={paragraph.id === active}
          playable={!!player}
          focusable={paragraph.id === focusable}
        />
      ))}
    </VStack>
  );
}

export function RewindCompletionNotices({ session }: { session: EchoSession }) {
  const { messages } = rewindCompletion(session);
  return <>
    {messages.map(message => <p key={message} className="status attention" role="status">{message}</p>)}
  </>;
}

/** Conversations started from this note, newest first. */
export function NoteConversations({ noteId }: { noteId: string }) {
  const { api } = useSession();
  const query = useQuery({
    queryKey: ["echo-note-conversations", noteId],
    queryFn: ({ signal }) =>
      api.get<{ tasks: Task[] }>(
        `/tasks?echoNoteId=${encodeURIComponent(noteId)}`,
        signal,
      ),
    retry: false,
  });
  const tasks = query.data?.tasks ?? [];
  if (!tasks.length && !query.error) return null;
  return (
    <VStack gap={1} aria-label={t("app.tasks")} className="note-conversations">
      <Eyebrow>{t("app.tasks")}</Eyebrow>
      {tasks.map((task) => (
        <Row
          key={task.taskId}
          title={task.title}
          icon={MessageCircle}
          href={`/tasks/${task.taskId}`}
        />
      ))}
      {query.error && (
        <ErrorNotice error={query.error} retry={() => void query.refetch()} />
      )}
    </VStack>
  );
}

export function RewindUsage({ session }: { session: EchoSession }) {
  const debug = useDebugMode();
  return debug ? <p className="rewind-usage" data-testid="echo.transcription-usage">{rewindUsageText(session.transcriptionUsage)}</p> : null;
}
