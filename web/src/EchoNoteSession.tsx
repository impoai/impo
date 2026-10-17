import { useEffect, useMemo, useRef, useState } from "react";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useNavigate } from "react-router";
import { TextInput } from "@astryxdesign/core/TextInput";
import { ArrowUp, Check, MessageCircle, User } from "lucide-react";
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
import { ApiError, clientContext } from "./api/client";
import { Outbox, type PendingCommand } from "./api/outbox";
import type { Receipt, Task } from "./api/types";
import type { NoteChapter, NoteSource } from "./EchoNotes";

export interface EchoSpeakerLabel {
  speaker: string;
  sample: string;
  nameId?: string | null;
  name?: string | null;
}
export interface EchoSpeakerLabels {
  revision: number;
  passRevision: number;
  items: EchoSpeakerLabel[];
}
/** `GET /listening/sessions/:id`; see contracts/echo-sessions.md. */
export interface EchoSession {
  id: string;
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
export function sessionStatusLabel(status: string) {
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
      return "Summary and transcription ready";
  }
}
export const sessionProcessing = (status: string) =>
  ["recording", "ended", "summarizing"].includes(status);

export function useEchoSession(id: string) {
  const { api } = useSession();
  return useQuery({
    queryKey: ["echo-session", id],
    queryFn: ({ signal }) =>
      api.get<{ session: EchoSession }>(`/listening/sessions/${id}`, signal),
    // A session still recording, transcribing or summarizing is re-read every five seconds, like iOS,
    // so live entries show up close behind the conversation (contracts/echo-notes.md, Reading while live).
    refetchInterval: (query) =>
      query.state.data && sessionProcessing(query.state.data.session.status)
        ? 5000
        : 30000,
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

/** Unabridged text in reading order, with the Rewind's speaker labels and time offsets. */
export function EchoTranscript({ session }: { session: EchoSession }) {
  const sources = session.transcription ?? session.live?.transcription;
  if (!sources)
    return (
      <p className="muted">
        The full transcription will appear here when processing finishes.
      </p>
    );
  const done = session.speakers?.status === "done";
  const partial = !session.transcription;
  return (
    <VStack gap={6} aria-label="Transcript" className="echo-transcript">
      {partial && (
        <p className="muted" role="status">
          {session.status === "recording"
            ? "Transcription so far. It continues while Rewind is on."
            : "Transcription so far. The rest is still being processed."}
        </p>
      )}
      {session.transcriptionIncomplete && (
        <p className="status attention">
          Some audio couldn't be transcribed. This transcription is incomplete.
        </p>
      )}
      {!sources.length && (
        <p className="muted">
          {partial
            ? "Nothing transcribed yet."
            : session.transcriptionIncomplete
              ? "No transcription is available yet."
              : "No speech was detected."}
        </p>
      )}
      {sources.map((source) => (
        <VStack key={source.id} gap={2} className="transcript-passage">
          <HStack gap={3} vAlign="center" wrap="wrap">
            <mark className="speaker-badge">
              {transcriptSpeaker(source, done)}
            </mark>
            <small className="timestamp">
              {transcriptOffset(session.startedAt, source.startedAt)}
            </small>
          </HStack>
          <p>{source.text}</p>
        </VStack>
      ))}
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
    <VStack gap={2} aria-label="Speakers" className="echo-people">
      <Eyebrow>Speakers</Eyebrow>
      <HStack gap={2} wrap="wrap">
        {labels.items.map((person) => (
          <button
            key={person.speaker}
            type="button"
            className="speaker-chip"
            aria-label={`${speakerPlaceholder(person.speaker)}, ${person.name ?? "Add name"}`}
            title="Choose a name for this speaker throughout this Rewind."
            onClick={() => edit(person)}
          >
            {speakerPlaceholder(person.speaker)}
            {person.name ? ` · ${person.name}` : ""}
          </button>
        ))}
      </HStack>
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
  const { api, account } = useSession();
  const navigate = useNavigate();
  const cache = useQueryClient();
  const outbox = useMemo(
    () => new Outbox(account, `note:${noteId}`, localStorage),
    [account, noteId],
  );
  const [draft, setDraft] = useState("");
  const [pending, setPending] = useState<PendingCommand | null>(() => {
    try {
      return outbox.read();
    } catch {
      return null;
    }
  });
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>();
  const alive = useRef(true);
  useEffect(() => {
    alive.current = true;
    return () => {
      alive.current = false;
    };
  }, []);
  // A question saved before the page closed is sent again with the same id, as iOS does on reopen.
  const retried = useRef(false);
  useEffect(() => {
    if (pending && !retried.current) {
      retried.current = true;
      void dispatch(pending);
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);
  async function dispatch(command: PendingCommand) {
    setBusy(true);
    setError(undefined);
    try {
      const receipt = await api.mutate<Receipt>(command.path, command.body);
      if (!alive.current) return;
      outbox.clear();
      setPending(null);
      setDraft("");
      await cache.invalidateQueries({
        queryKey: ["echo-note-conversations", noteId],
      });
      if (receipt.taskId) navigate(`/tasks/${receipt.taskId}`);
    } catch (failure) {
      if (alive.current) setError(failure);
    } finally {
      if (alive.current) setBusy(false);
    }
  }
  function send() {
    const text = draft.trim();
    if (!text || busy || pending) return;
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
      outbox.save(command);
    } catch (failure) {
      setError(failure);
      return;
    }
    setPending(command);
    void dispatch(command);
  }
  return (
    <VStack gap={2} className="note-question">
      {!!error && (
        <ErrorNotice
          error={error}
          retry={pending ? () => void dispatch(pending) : undefined}
        />
      )}
      {pending && !busy && !error && <small className="muted">Sending…</small>}
      <HStack className="note-composer" gap={2} vAlign="center">
        <TextInput
          label="Ask about this note"
          isLabelHidden
          value={pending ? String(pending.body.text) : draft}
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
          isDisabled={busy || !!pending || !draft.trim()}
          onClick={send}
        />
      </HStack>
    </VStack>
  );
}
