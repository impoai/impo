import { t } from "./i18n/runtime";
import { usePageWork } from "./page-activity";
import { OutgoingRows, OutgoingRecoveryNotice } from "./OutgoingMessages";
import { OutgoingCommands, drainOutgoing, type OutgoingCommand } from "./api/outgoing-commands";
import { marksFailure } from "./outgoing-presentation";
import { chatOutgoingCommands } from "./api/chat-delivery";
import { useDebugMode } from "./debug-mode";
import { rewindUsageText, type RewindTranscriptionUsage } from "../../contracts/rewind-usage";
import { memo, useEffect, useMemo, useRef, useState, useSyncExternalStore, type KeyboardEvent, type MouseEvent } from "react";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useNavigate } from "react-router";
import { TextInput } from "@astryxdesign/core/TextInput";
import { ArrowUp, Check, MessageCircle, User, X } from "lucide-react";
import {
  VStack,
  HStack,
  Button,
  Loading,
  ErrorNotice,
  Eyebrow,
  Row,
  TopBar,
} from "./ui";
import { useAccountRequests, useSession } from "./session";
import { rewindCompletion, rewindEmptyText } from "./rewind-completion";
import { transcriptParagraphs, type TranscriptParagraph } from "./rewind-reading";
import { activeParagraph, paragraphSpans } from "./rewind-audio";
import type { RewindPlayer } from "./rewind-player";
import { revealParagraph, scrollParent, useRewindPlayerValue } from "./RewindPlayer";
import { rewindAudioCopy } from "./RewindAudioChoice";
import { ApiError, clientContext } from "./api/client";
import { Outbox, outgoingStorage, type PendingCommand } from "./api/outbox";
import type { MessageAuthor, Receipt, RewindAudioChoice, Task } from "./api/types";
import type { NoteChapter, NoteSource } from "./EchoNotes";

export interface EchoSpeakerLabel {
  speaker: string;
  sample: string;
  nameId?: string | null;
  name?: string | null;
  /** A name the model read in the conversation; only a person's choice names the label (contracts/echo-speaker-names.md, Suggestions). */
  suggestion?: { name: string; evidence: string } | null;
}
/** A yes/no check under the Note: did the speaker who said `sample` go by `name` (or is it you, when `owner`)? */
export interface EchoSpeakerQuestion {
  speaker: string;
  name: string;
  sample: string;
  owner?: boolean | null;
}
export interface EchoSpeakerLabels {
  revision: number;
  passRevision: number;
  items: EchoSpeakerLabel[];
  questions?: EchoSpeakerQuestion[] | null;
}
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
  speakers?: { status: string; count?: number | null } | null;
  speakerLabels?: EchoSpeakerLabels | null;
  transcription?: NoteSource[] | null;
  transcriptionIncomplete?: boolean | null;
  missingBatchCount?: number | null;
  chaptersIncomplete?: boolean | null;
  timeZone?: string;
  audioRetention?: RewindAudioChoice | null;
  audioAvailable?: boolean;
  canRetry?: boolean;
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

/** What the transcript calls a voice: a saved name, you, a session speaker, or unknown. */
export function transcriptSpeaker(
  source: NoteSource,
  speakersDone: boolean,
): string {
  if (source.speakerName) return source.speakerName;
  if (source.isSelf) return t("settings.you");
  if (!speakersDone || !source.speaker || source.speaker === t("rewind.speakerAbbreviation"))
    return t("echoNoteSession.unknownSpeaker");
  return speakerPlaceholder(source.speaker);
}
/** "Speaker N" for a session speaker id such as "S0" or "pass:0", as iOS shows it. */
export function speakerPlaceholder(identifier: string) {
  const digits = identifier.startsWith("S")
    ? identifier.slice(1)
    : (identifier.split(":").at(-1) ?? "");
  const index = Number(digits);
  return /^\d+$/.test(digits) && Number.isInteger(index)
    ? t("echoNoteSession.speakerValue", { value: index + 1 })
    : t("echoNoteSession.unknownSpeaker");
}
/** hh:mm:ss into the Rewind. */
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
  speaker,
  offset,
  active,
  playable,
  focusable,
}: {
  paragraph: TranscriptParagraph;
  speaker: string | undefined;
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
      {speaker !== undefined && <mark className="speaker-badge">{speaker}</mark>}
      <p title={offset}>{paragraph.text}</p>
    </VStack>
  );
});

/** Original speech in readable paragraphs; a voice label appears when the speaker changes. */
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
  const done = session.speakers?.status === "done";
  const partial = !session.transcription;
  const paragraphs = useMemo(() => transcriptParagraphs(sources ?? [], done), [sources, done]);
  const rows = useMemo(
    () =>
      paragraphs.map((paragraph) => ({
        paragraph,
        speaker: paragraph.showSpeaker ? transcriptSpeaker(paragraph.source, done) : undefined,
        offset: transcriptOffset(session.startedAt, paragraph.source.startedAt),
      })),
    [paragraphs, done, session.startedAt],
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
      {!sources?.length && (
        <p className="muted">
          {rewindCompletion(session).sourceIncomplete || !sessionProcessing(session.status)
            ? rewindEmptyText(session)
            : sources ? t("echoNoteSession.nothingTranscribedYet") : t("echoNoteSession.fullTranscriptionWillAppearHere")}
        </p>
      )}
      {rows.map(({ paragraph, speaker, offset }) => (
        <TranscriptPassage
          key={paragraph.id}
          paragraph={paragraph}
          speaker={speaker}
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
    {messages.length > 0 && <RewindRetry session={session} />}
  </>;
}

export function RewindRetry({ session: { id, canRetry } }: { session: EchoSession }) {
  const { api } = useSession();
  const cache = useQueryClient();
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>();
  if (!canRetry) return null;
  const retry = async () => {
    setBusy(true);
    setError(undefined);
    try {
      await cache.cancelQueries({ queryKey: ["echo-session", id] });
      const { session } = await api.mutate<{ session: EchoSession }>(`/listening/sessions/${encodeURIComponent(id)}/retry`, {});
      cache.setQueriesData<{ session: EchoSession }>({ queryKey: ["echo-session", id] },
        (shown) => shown && { ...shown, session: { ...shown.session, ...session } });
    } catch (failure) {
      setError(failure);
    } finally {
      setBusy(false);
      void cache.invalidateQueries({ queryKey: ["echo-session", id] });
      void cache.invalidateQueries({ queryKey: ["echo-notes"] });
    }
  };
  return (
    <VStack gap={2} hAlign="start">
      <Button label={t("app.tryAgain")} isLoading={busy} isDisabled={busy} onClick={() => void retry()} data-testid="rewind.retry" />
      {!!error && <ErrorNotice error={error} />}
    </VStack>
  );
}

/** Names describe voices in this Rewind; the saved-name library belongs to the account. */
export function EchoPeople({
  session,
  edit,
}: {
  session: EchoSession;
  edit: (person: EchoSpeakerLabel) => void;
}) {
  const labels = session.speakerLabels;
  if (!labels?.items.length) return null;
  return (
    <VStack gap={2} aria-label={t("echoNoteSession.speakers")} className="echo-people">
      <Eyebrow>{t("echoNoteSession.speakers")}</Eyebrow>
      <HStack gap={2} wrap="wrap">
        {labels.items.map((person) => (
          <button
            key={person.speaker}
            type="button"
            className="speaker-chip"
            aria-label={t("echoNoteSession.speakerNameOption", { speaker: speakerPlaceholder(person.speaker), name: person.name ?? (person.suggestion ? t('echoNoteSession.speakerMaybe', { name: person.suggestion.name }) : t('echoNoteSession.addName')) })}
            title={t("echoNoteSession.chooseNameThisSpeakerThroughout")}
            onClick={() => edit(person)}
          >
            {speakerPlaceholder(person.speaker)}
            {person.name
              ? t("echoNoteSession.name", { name: person.name })
              : person.suggestion
                ? t("echoNoteSession.name2", { name: person.suggestion.name })
                : ""}
          </button>
        ))}
      </HStack>
    </VStack>
  );
}

/** At most two yes/no checks at the top of the Note; "Yes" names the speaker, "No" and ✕ (not sure) drop the guess (contracts/echo-speaker-names.md, Questions). */
export function EchoSpeakerQuestions({
  session,
  changed,
}: {
  session: EchoSession;
  changed: () => Promise<void>;
}) {
  const { api } = useSession();
  const [busy, setBusy] = useState<string>();
  const [error, setError] = useState<string>();
  const labels = session.speakerLabels;
  if (!labels?.questions?.length) return null;
  async function answer(question: EchoSpeakerQuestion, yes: boolean) {
    setBusy(question.speaker);
    setError(undefined);
    try {
      await api.mutate(
        `/listening/sessions/${session.id}/speaker-names`,
        {
          speaker: question.speaker,
          ...(yes ? { name: question.name } : { reject: true }),
          revision: labels!.revision,
          passRevision: labels!.passRevision,
        },
        "PATCH",
      );
      await changed();
    } catch (failure) {
      setError(
        failure instanceof ApiError && failure.status === 409
          ? t("echoNoteSession.thisRewindChangedAnotherDevice")
          : t("echoNoteSession.couldnTSaveYourAnswer"),
      );
    } finally {
      setBusy(undefined);
    }
  }
  return (
    <VStack gap={3} as="section" aria-label={t("echoNoteSession.whoSaidThis")} className="speaker-questions">
      <Eyebrow>{t("echoNoteSession.whoSaidThis2")}</Eyebrow>
      {labels.questions.map((question) => (
        <VStack gap={3} key={question.speaker} className="surface speaker-question">
          <HStack gap={2} vAlign="start">
            <p className="speaker-sample">“{question.sample}”</p>
            <Button
              label={t("echoNoteSession.notSureSkip")}
              isIconOnly
              icon={<X />}
              variant="ghost"
              size="sm"
              isDisabled={!!busy}
              clickAction={() => answer(question, false)}
            />
          </HStack>
          <HStack gap={2} vAlign="center" wrap="wrap">
            <p className="speaker-question-text">
              {question.owner ? t("echoNoteSession.didYouSayThis") : t("echoNoteSession.didNameSayThis", { name: question.name })}
            </p>
            <Button
              label={t("echoNoteSession.no")}
              variant="secondary"
              isDisabled={!!busy}
              clickAction={() => answer(question, false)}
            />
            <Button
              label={t("echoNoteSession.yes")}
              variant="primary"
              isDisabled={!!busy}
              clickAction={() => answer(question, true)}
            />
          </HStack>
        </VStack>
      ))}
      {error && <p className="status attention" role="status">{error}</p>}
    </VStack>
  );
}

/** Name one voice of this Rewind, as its own page in the reader. */
export function EchoPersonPage({
  sessionId,
  person,
  labels,
  close,
  changed,
}: {
  sessionId: string;
  person: EchoSpeakerLabel;
  labels: EchoSpeakerLabels;
  close: () => void;
  changed: () => Promise<void>;
}) {
  const { api } = useSession();
  const [draft, setDraft] = useState(person.name ?? "");
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState<string>();
  const [stale, setStale] = useState(false);
  const trimmed = draft.trim();
  const tooLong = [...trimmed].length > 80;
  const names = useQuery({
    queryKey: ["echo-speaker-names", trimmed.slice(0, 80)],
    queryFn: ({ signal }) =>
      api.get<{ names: { id: string; name: string }[] }>(
        `/listening/speaker-names?q=${encodeURIComponent(trimmed.slice(0, 80))}`,
        signal,
      ),
    // Typing refines the saved-name search after a short pause.
    staleTime: 60000,
    retry: false,
  });
  async function save(name: string | null) {
    setSaving(true);
    setError(undefined);
    try {
      await api.mutate(
        `/listening/sessions/${sessionId}/speaker-names`,
        {
          speaker: person.speaker,
          name,
          revision: labels.revision,
          passRevision: labels.passRevision,
        },
        "PATCH",
      );
      await changed();
      close();
    } catch (failure) {
      if (failure instanceof ApiError && failure.status === 409) {
        setStale(true);
        setError(
          t("echoNoteSession.thisRewindChangedAnotherDevice"),
        );
      } else if (failure instanceof ApiError && failure.status === 400)
        setError(failure.message);
      else setError(t("echoNoteSession.couldnTSaveThisName"));
    } finally {
      setSaving(false);
    }
  }
  const canSave = !saving && trimmed.length > 0 && !tooLong;
  return (
    <>
      <TopBar title={t("echoNoteSession.nameSpeaker")} onBack={close} />
      <VStack className="page" gap={6}>
        <VStack gap={5}>
          <h2 className="page-title">
            {t("echoNoteSession.who")} {speakerPlaceholder(person.speaker)}?
          </h2>
          {person.sample && (
            <p className="surface speaker-sample">“{person.sample}”</p>
          )}
        </VStack>
        {!person.name && person.suggestion && (
          <VStack gap={1}>
            <Eyebrow>{t("echoNoteSession.suggested")}</Eyebrow>
            <p className="muted">“{person.suggestion.evidence}”</p>
            <Row
              title={t("echoNoteSession.thisName", { name: person.suggestion.name })}
              icon={User}
              onClick={() => void save(person.suggestion!.name)}
            />
          </VStack>
        )}
        <form
          onSubmit={(event) => {
            event.preventDefault();
            if (canSave) void save(trimmed);
          }}
        >
          <VStack gap={2}>
            <TextInput
              label={t("echoNoteSession.speakerName")}
              placeholder={t("requiredName.name")}
              value={draft}
              onChange={setDraft}
              hasAutoFocus
              width="100%"
            />
            <small className="note-hint">
              {t("echoNoteSession.updatesNoteTranscriptionNamesAre")}
            </small>
            {tooLong && (
              <small className="note-hint">{t("echoNoteSession.use80CharactersOrFewer")}</small>
            )}
          </VStack>
        </form>
        {error && (
          <VStack gap={2} className="notice">
            <p role="alert">{error}</p>
            {stale && (
              <Button
                label={t("echoNoteSession.refreshRewind")}
                size="sm"
                clickAction={async () => {
                  await changed();
                  close();
                }}
              />
            )}
          </VStack>
        )}
        <Button
          label={saving ? t("languageRegionForm.saving") : t("settings.save")}
          variant="primary"
          width="100%"
          isDisabled={!canSave}
          onClick={() => void save(trimmed)}
        />
        <VStack gap={1}>
          <Eyebrow>{t("echoNoteSession.savedNames")}</Eyebrow>
          {names.isPending ? (
            <Loading label={t("echoNoteSession.loadingNames")} />
          ) : names.error ? (
            <ErrorNotice
              error={new Error(t("echoNoteSession.couldnTLoadSavedNames"))}
              retry={() => void names.refetch()}
            />
          ) : !names.data.names.length ? (
            <p className="muted">
              {trimmed
                ? t("echoNoteSession.noSavedNamesMatch")
                : t("echoNoteSession.namesYouAddWillAppear")}
            </p>
          ) : (
            names.data.names.map((saved) => (
              <Row
                key={saved.id}
                title={saved.name}
                icon={User}
                detail={saved.id === person.nameId ? t("echoNoteSession.currentName") : undefined}
                end={
                  saved.id === person.nameId ? (
                    <Check className="row-chevron" strokeWidth={1.5} />
                  ) : undefined
                }
                onClick={() => void save(saved.name)}
              />
            ))
          )}
        </VStack>
        <HStack gap={2} wrap="wrap" hAlign="center">
          {person.name && (
            <Button
              label={t("echoNoteSession.removeNameFromThisRewind")}
              variant="ghost"
              isDisabled={saving}
              onClick={() => void save(null)}
            />
          )}
          <Button label={t("settings.cancel")} variant="ghost" onClick={close} />
        </HStack>
      </VStack>
    </>
  );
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

/**
 * "Ask about this note…": the question opens a Conversation bound to the note.
 * The command is saved before sending so an uncertain acceptance is retried
 * with the same clientMessageId, exactly as chat messages are.
 */
export function NoteQuestion({ noteId }: { noteId: string }) {
  const { api } = useSession();
  const { api: accountApi } = useAccountRequests();
  const navigate = useNavigate();
  const cache = useQueryClient();
  const deliveryStorage = useMemo(outgoingStorage, []);
  const outbox = useMemo(
    () => new Outbox(api.scope, `note:${noteId}`, deliveryStorage),
    [api, noteId],
  );
  const deliveries = useMemo(() => new OutgoingCommands(outbox, `${api.scope}:note:${noteId}`, deliveryStorage, api.controller.signal), [outbox, api.scope, noteId]);
  const outgoing = useSyncExternalStore(deliveries.subscribe, deliveries.get);
  const nextQuestion = useSyncExternalStore(deliveries.subscribe, deliveries.next);
  const deliveryRecovery = useSyncExternalStore(deliveries.subscribe, deliveries.getRecovery);
  const [draft, setDraft] = useState("");
  const [error, setError] = useState<unknown>();
  const pageWork = usePageWork();
  useEffect(() => { setDraft(""); setError(undefined); }, [outbox]);
  const target = useMemo(() => ({}), [api, noteId]);
  const currentTarget = useRef(target);
  currentTarget.current = target;
  const alive = useRef(true);
  useEffect(() => {
    alive.current = true;
    return () => {
      alive.current = false;
    };
  }, []);
  async function deliver(command: PendingCommand, visible: () => boolean, origin: object) {
    const clientId = String(command.body.clientMessageId);
    try {
      const receipt = await deliveries.dispatch(clientId, (frozen) => api.mutate<Receipt>(frozen.path, frozen.body));
      if (!("submissionId" in receipt)) return;
      if (receipt.taskId) {
        const accepted = deliveries.get().find((row) => row.delivery.clientId === command.body.clientMessageId);
        if (accepted) chatOutgoingCommands(accountApi, api.owner, receipt.taskId, deliveryStorage).adopt(accepted);
      }
      if (!alive.current || currentTarget.current !== origin || api.controller.signal.aborted || !visible()) return;
      await cache.invalidateQueries({
        queryKey: ["echo-note-conversations", noteId],
      });
      if (!alive.current || currentTarget.current !== origin || api.controller.signal.aborted || !visible()) return;
      if (receipt.taskId) navigate(`/tasks/${receipt.taskId}`);
    } catch (failure) {
      if (alive.current && currentTarget.current === origin && !api.controller.signal.aborted && !marksFailure(deliveries.get(), clientId)) setError(failure);
    }
  }
  function drain() {
    const visible = pageWork();
    const origin = target;
    return drainOutgoing(deliveries, () => api.controller.signal.aborted ? undefined : deliveries.next(),
      (row) => deliver(row.command, visible, origin));
  }
  useEffect(() => { if (nextQuestion) void drain(); }, [nextQuestion]);
  function send() {
    const text = draft.trim();
    if (!text || deliveryRecovery) return;
    const command: PendingCommand = {
      path: "/tasks",
      body: {
        clientMessageId: crypto.randomUUID(),
        text,
        clientContext: clientContext(),
        echoNoteId: noteId,
      },
      createdAt: new Date().toISOString(),
    };
    try {
      deliveries.capture(command);
      setDraft("");
    } catch (failure) {
      setError(failure);
      return;
    }
    setError(undefined);
    void drain();
  }
  function retry(row: OutgoingCommand) {
    try {
      if (deliveries.retry(row.delivery.clientId)) void drain();
    } catch (failure) { setError(failure); }
  }
  return (
    <VStack gap={2} className="note-question">
      <OutgoingRecoveryNotice message={deliveryRecovery} reload={deliveries.reload} />
      <OutgoingRows rows={outgoing} retry={retry} dismiss={deliveryRecovery ? undefined : (row) => deliveries.dismiss(row.delivery.clientId)} />
      {!!error && <ErrorNotice error={error} />}
      <HStack className="note-composer" gap={2} vAlign="center">
        <TextInput
          label={t("echoNoteSession.askAboutThisNote")}
          isLabelHidden
          value={draft}
          onChange={setDraft}
          onEnter={send}
          placeholder={t("echoNoteSession.askAboutThisNote2")}
          size="lg"
          width="100%"
        />
        <Button
          label={t("echoNoteSession.ask")}
          tooltip={t("echoNoteSession.askAboutThisNote")}
          isIconOnly
          icon={<ArrowUp strokeWidth={2} />}
          variant="primary"
          isDisabled={!!deliveryRecovery || !draft.trim()}
          onClick={send}
        />
      </HStack>
    </VStack>
  );
}

export function RewindUsage({ session }: { session: EchoSession }) {
  const debug = useDebugMode();
  return debug ? <p className="rewind-usage" data-testid="echo.transcription-usage">{rewindUsageText(session.transcriptionUsage)}</p> : null;
}
