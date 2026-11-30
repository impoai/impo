import { usePageWork } from "./page-activity";
import { OutgoingRows, OutgoingRecoveryNotice } from "./OutgoingMessages";
import { OutgoingCommands } from "./api/outgoing-commands";
import { useDebugMode } from "./debug-mode";
import { rewindUsageText, type RewindTranscriptionUsage } from "../../contracts/rewind-usage";
import { useEffect, useMemo, useRef, useState, useSyncExternalStore } from "react";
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
import { useSession } from "./session";
import { rewindCompletion, rewindEmptyText } from "./rewind-completion";
import { transcriptParagraphs } from "./rewind-reading";
import { ApiError, clientContext } from "./api/client";
import { Outbox, outgoingStorage, type PendingCommand } from "./api/outbox";
import type { MessageAuthor, Receipt, Task } from "./api/types";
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
  speakers?: { status: string; count?: number | null; fallbackReason?: string | null } | null;
  speakerLabels?: EchoSpeakerLabels | null;
  transcription?: NoteSource[] | null;
  transcriptionIncomplete?: boolean | null;
  missingBatchCount?: number | null;
  chaptersIncomplete?: boolean | null;
  failedBatchIds?: string[] | null;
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
  const message = session && rewindCompletion(session).messages[0];
  if (message) return message;
  switch (status) {
    case "recording":
      return "Rewind is on · notes are written as you go";
    case "ended":
    case "summarizing":
      return "Preparing the summary…";
    case "empty":
      return "No speech was detected.";
    case "failed":
      return "Summary couldn't be completed. Open to view the transcription.";
    default:
      return "Summary ready";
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
    // Live entries and the summary arrive as `rewind` notices (contracts/sync.md), not on a timer.
  });
}

/** What the transcript calls a voice: a saved name, you, a session speaker, or unknown. */
export function transcriptSpeaker(
  source: NoteSource,
  speakersDone: boolean,
): string {
  if (source.speakerName) return source.speakerName;
  if (source.isSelf) return "You";
  if (!speakersDone || !source.speaker || source.speaker === "S?")
    return "Unknown speaker";
  return speakerPlaceholder(source.speaker);
}
/** "Speaker N" for a session speaker id such as "S0" or "pass:0", as iOS shows it. */
export function speakerPlaceholder(identifier: string) {
  const digits = identifier.startsWith("S")
    ? identifier.slice(1)
    : (identifier.split(":").at(-1) ?? "");
  const index = Number(digits);
  return /^\d+$/.test(digits) && Number.isInteger(index)
    ? `Speaker ${index + 1}`
    : "Unknown speaker";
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

/** Original speech in readable paragraphs; a voice label appears when the speaker changes. */
export function EchoTranscript({ session }: { session: EchoSession }) {
  const sources = session.transcription ?? session.live?.transcription;
  const done = session.speakers?.status === "done";
  const partial = !session.transcription;
  const paragraphs = useMemo(() => transcriptParagraphs(sources ?? [], done), [sources, done]);
  return (
    <VStack gap={6} aria-label="Transcript" className="echo-transcript">
      <RewindUsage session={session} />
      <RewindCompletionNotices session={session} />
      {partial && sources && (
        <p className="muted" role="status">
          {session.status === "recording"
            ? "Transcription so far. It continues while Rewind is on."
            : "Transcription so far. The rest is still being processed."}
        </p>
      )}
      {!sources?.length && (
        <p className="muted">
          {rewindCompletion(session).sourceIncomplete || !sessionProcessing(session.status)
            ? rewindEmptyText(session)
            : sources ? "Nothing transcribed yet." : "The full transcription will appear here when processing finishes."}
        </p>
      )}
      {paragraphs.map((paragraph) => (
        <VStack key={paragraph.id} gap={2} className="transcript-passage">
          {paragraph.showSpeaker && <mark className="speaker-badge">
            {transcriptSpeaker(paragraph.source, done)}
          </mark>}
          <p title={transcriptOffset(session.startedAt, paragraph.source.startedAt)}>{paragraph.text}</p>
        </VStack>
      ))}
    </VStack>
  );
}

export function RewindCompletionNotices({ session }: { session: EchoSession }) {
  return <>{rewindCompletion(session).messages.map(message => <p key={message} className="status attention" role="status">{message}</p>)}</>;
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
    <VStack gap={2} aria-label="Speakers" className="echo-people">
      <Eyebrow>Speakers</Eyebrow>
      <HStack gap={2} wrap="wrap">
        {labels.items.map((person) => (
          <button
            key={person.speaker}
            type="button"
            className="speaker-chip"
            aria-label={`${speakerPlaceholder(person.speaker)}, ${person.name ?? (person.suggestion ? `maybe ${person.suggestion.name}` : "Add name")}`}
            title="Choose a name for this speaker throughout this Rewind."
            onClick={() => edit(person)}
          >
            {speakerPlaceholder(person.speaker)}
            {person.name
              ? ` · ${person.name}`
              : person.suggestion
                ? ` · ${person.suggestion.name}?`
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
          ? "This Rewind changed on another device. Refresh it and try again."
          : "Couldn't save your answer. Try again.",
      );
    } finally {
      setBusy(undefined);
    }
  }
  return (
    <VStack gap={3} as="section" aria-label="Who said this" className="speaker-questions">
      <Eyebrow>Who said this?</Eyebrow>
      {labels.questions.map((question) => (
        <VStack gap={3} key={question.speaker} className="surface speaker-question">
          <HStack gap={2} vAlign="start">
            <p className="speaker-sample">“{question.sample}”</p>
            <Button
              label="Not sure, skip"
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
              {question.owner ? "Did you say this?" : `Did ${question.name} say this?`}
            </p>
            <Button
              label="No"
              variant="secondary"
              isDisabled={!!busy}
              clickAction={() => answer(question, false)}
            />
            <Button
              label="Yes"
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
          "This Rewind changed on another device. Refresh it and try again.",
        );
      } else if (failure instanceof ApiError && failure.status === 400)
        setError(failure.message);
      else setError("Couldn't save this name. Try again.");
    } finally {
      setSaving(false);
    }
  }
  const canSave = !saving && trimmed.length > 0 && !tooLong;
  return (
    <>
      <TopBar title="Name speaker" onBack={close} />
      <VStack className="page" gap={6}>
        <VStack gap={5}>
          <h2 className="page-title">
            Who is {speakerPlaceholder(person.speaker)}?
          </h2>
          {person.sample && (
            <p className="surface speaker-sample">“{person.sample}”</p>
          )}
        </VStack>
        {!person.name && person.suggestion && (
          <VStack gap={1}>
            <Eyebrow>Suggested</Eyebrow>
            <p className="muted">“{person.suggestion.evidence}”</p>
            <Row
              title={`This is ${person.suggestion.name}`}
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
              label="Speaker name"
              placeholder="Name"
              value={draft}
              onChange={setDraft}
              hasAutoFocus
              width="100%"
            />
            <small className="note-hint">
              Updates the note and transcription. Names are saved to your
              account for next time.
            </small>
            {tooLong && (
              <small className="note-hint">Use 80 characters or fewer.</small>
            )}
          </VStack>
        </form>
        {error && (
          <VStack gap={2} className="notice">
            <p role="alert">{error}</p>
            {stale && (
              <Button
                label="Refresh Rewind"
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
          label={saving ? "Saving…" : "Save"}
          variant="primary"
          width="100%"
          isDisabled={!canSave}
          onClick={() => void save(trimmed)}
        />
        <VStack gap={1}>
          <Eyebrow>Saved names</Eyebrow>
          {names.isPending ? (
            <Loading label="Loading names…" />
          ) : names.error ? (
            <ErrorNotice
              error={new Error("Couldn't load saved names. Try again.")}
              retry={() => void names.refetch()}
            />
          ) : !names.data.names.length ? (
            <p className="muted">
              {trimmed
                ? "No saved names match."
                : "Names you add will appear here."}
            </p>
          ) : (
            names.data.names.map((saved) => (
              <Row
                key={saved.id}
                title={saved.name}
                icon={User}
                detail={saved.id === person.nameId ? "Current name" : undefined}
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
              label="Remove name from this Rewind"
              variant="ghost"
              isDisabled={saving}
              onClick={() => void save(null)}
            />
          )}
          <Button label="Cancel" variant="ghost" onClick={close} />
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
    <VStack gap={1} aria-label="Conversations" className="note-conversations">
      <Eyebrow>Conversations</Eyebrow>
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
  const navigate = useNavigate();
  const cache = useQueryClient();
  const deliveryStorage = useMemo(outgoingStorage, []);
  const outbox = useMemo(
    () => new Outbox(api.scope, `note:${noteId}`, deliveryStorage),
    [api, noteId],
  );
  const deliveries = useMemo(() => new OutgoingCommands(outbox, `${api.scope}:note:${noteId}`, deliveryStorage, api.controller.signal), [outbox, api.scope, noteId]);
  const outgoing = useSyncExternalStore(deliveries.subscribe, deliveries.get);
  const deliveryRecovery = useSyncExternalStore(deliveries.subscribe, deliveries.getRecovery);
  const [draft, setDraft] = useState("");
  const [pending, setPending] = useState<PendingCommand | null>(deliveries.pending);
  useEffect(() => { setPending(deliveries.pending()); }, [deliveries, outgoing, deliveryRecovery]);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>();
  const pageWork = usePageWork();
  useEffect(() => { setPending(deliveries.pending()); setDraft(""); setBusy(false); setError(undefined); }, [outbox]);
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
  async function dispatch(command: PendingCommand) {
    const visible = pageWork();
    const origin = target;
    setBusy(true);
    setError(undefined);
    try {
      const receipt = await deliveries.dispatch(String(command.body.clientMessageId), (frozen) => api.mutate<Receipt>(frozen.path, frozen.body));
      if (!("submissionId" in receipt)) return;
      if (receipt.taskId) {
        const accepted = deliveries.get().find((row) => row.delivery.clientId === command.body.clientMessageId);
        if (accepted) new OutgoingCommands(new Outbox(api.scope, receipt.taskId, deliveryStorage), `${api.scope}:${receipt.taskId}`, deliveryStorage, api.controller.signal).adopt(accepted);
      }
      if (!alive.current || currentTarget.current !== origin || api.controller.signal.aborted || !visible()) return;
      setPending(null);
      await cache.invalidateQueries({
        queryKey: ["echo-note-conversations", noteId],
      });
      if (!alive.current || currentTarget.current !== origin || api.controller.signal.aborted || !visible()) return;
      if (receipt.taskId) navigate(`/tasks/${receipt.taskId}`);
    } catch (failure) {
      if (alive.current && currentTarget.current === origin && !api.controller.signal.aborted) setError(failure);
    } finally {
      if (alive.current && currentTarget.current === origin) setBusy(false);
    }
  }
  function send() {
    const text = draft.trim();
    if (!text || busy || pending || deliveryRecovery) return;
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
    setPending(command);
    void dispatch(command);
  }
  return (
    <VStack gap={2} className="note-question">
      <OutgoingRecoveryNotice message={deliveryRecovery} reload={() => { deliveries.reload(); setPending(deliveries.pending()); }} />
      <OutgoingRows rows={outgoing} retry={(row) => void dispatch(row.command)} dismiss={deliveryRecovery ? undefined : (row) => { deliveries.dismiss(row.delivery.clientId); setPending(null); }} />
      {!!error && (
        <ErrorNotice
          error={error}
          retry={pending ? () => void dispatch(pending) : undefined}
        />
      )}
      <HStack className="note-composer" gap={2} vAlign="center">
        <TextInput
          label="Ask about this note"
          isLabelHidden
          value={draft}
          onChange={setDraft}
          onEnter={send}
          isDisabled={busy || !!pending}
          placeholder="Ask about this note…"
          size="lg"
          width="100%"
        />
        <Button
          label="Ask"
          tooltip="Ask about this note"
          isIconOnly
          icon={<ArrowUp strokeWidth={2} />}
          variant="primary"
          isLoading={busy}
          isDisabled={busy || !!pending || !!deliveryRecovery || !draft.trim()}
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
