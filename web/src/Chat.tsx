import { useDesktop } from "./Desktop";
import {
  DeviceRecoveryProvider,
  useDeviceRecoveries,
} from "./DeviceRecoveries";
import {
  AgentMark,
  ConversationHistory,
  ConversationLayout,
} from "./ConversationHistory";
import {
  useCallback,
  useEffect,
  useMemo,
  useRef,
  useState,
  type ReactNode,
} from "react";
import { useLocation, useNavigate, useParams } from "react-router";
import { MessageComposer, MessageComposerInput } from "./MessageComposer";
import { ArrowUp, Mic, Plus, Square, X, FileText, List } from "lucide-react";
import {
  VStack,
  HStack,
  Button,
  ErrorNotice,
  Loading,
  Confirm,
  TopBar,
  Eyebrow,
  Row,
} from "./ui";
import { ImpoMark } from "./ImpoMark";
import { useProfile, useSession } from "./session";
import {
  ConversationController,
  conversationController,
  type ConversationState,
} from "./api/conversation";
import { Outbox, type PendingCommand } from "./api/outbox";
import { clientContext } from "./api/client";
import { needsMessageHydration, type Receipt } from "./api/types";
import { uploadAttachment, type Attachment } from "./attachments";
import { personalAgentName } from "./personal-agent";
import { useVoiceInput, VoiceInputNotice } from "./VoiceInput";

// The same scenario rows as iOS Main Chat, in the same order.
const scenarios: [string, string][] = [
  ["Work & Projects", "Move your ideas and everyday projects forward"],
  ["Schedule & To-dos", "Make room for what matters in your day"],
  ["Health & Fitness", "Build a routine for movement and recovery"],
  ["Investing & Personal Finance", "Research options and organize your goals"],
  ["Travel Planning", "Compare options, plan your itinerary, and get ready"],
  ["Everyday Life", "A little more space for the things you love"],
  ["Learning & Ideas", "Explore a question, a book, or something new"],
  ["Something else", "I have something else in mind"],
];
/** Study welcome: the full-colour mark on its tile, a page title, a muted line and rows. */
function ChatWelcome({
  title,
  body,
  children,
}: {
  title: string;
  body?: string;
  children?: ReactNode;
}) {
  return (
    <VStack className="chat-welcome" gap={6}>
      <span className="brand-mark chat-welcome-mark">
        <ImpoMark />
      </span>
      <VStack gap={2}>
        <h2 className="page-title">{title}</h2>
        {body && <p className="lede">{body}</p>}
      </VStack>
      {children}
    </VStack>
  );
}
export default function Chat({
  newTask = false,
  conversationId,
  embedded = false,
}: {
  newTask?: boolean;
  conversationId?: string;
  embedded?: boolean;
}) {
  const route = useParams();
  const taskId = conversationId || route.taskId;
  const { api, account } = useSession();
  const desktop = useDesktop();
  const profile = useProfile();
  const location = useLocation();
  const navigate = useNavigate();
  const key = newTask ? "new-task" : taskId || "main";
  const draftKey = `impo:draft:${encodeURIComponent(account)}:${key}`;
  const [draft, setDraft] = useState(
    () => localStorage.getItem(draftKey) || "",
  );
  const [offeredDraft, setOfferedDraft] = useState<string>();
  const historyPath = taskId
    ? `/tasks/${taskId}/conversation`
    : "/conversation";
  // A new task has no history yet; it must not attach to Main Chat's controller.
  const controller = useMemo(
    () =>
      newTask
        ? new ConversationController(api, historyPath, () => {})
        : conversationController(api, historyPath),
    [api, historyPath, newTask],
  );
  const [state, setState] = useState<ConversationState>(() =>
    newTask ? { ...controller.state, loading: false } : controller.state,
  );
  const outbox = useMemo(
    () => new Outbox(account, key, localStorage),
    [account, key],
  );
  const [pending, setPending] = useState<PendingCommand | null>(() =>
    outbox.read(),
  );
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>();
  const [files, setFiles] = useState<Attachment[]>([]);
  const input = useRef<HTMLInputElement>(null);
  const composerInput = useRef<HTMLTextAreaElement>(null);
  const alive = useRef(true);
  const sending = useRef(false);
  const appendVoice = useCallback(
    (text: string) => setDraft((value) => value + (value ? "\n" : "") + text),
    [],
  );
  const voice = useVoiceInput(api, `${account}:${key}`, appendVoice);
  const recording = voice.state === "recording";
  const voiceStarting = voice.state === "requesting";
  const voiceBusy = voiceStarting || voice.state === "transcribing";
  useEffect(() => {
    alive.current = true;
    if (!newTask) {
      controller.attach(setState);
      void controller.refresh();
    }
    const refresh = () => {
      if (!document.hidden && !newTask) void controller.refresh();
    };
    window.addEventListener("online", refresh);
    document.addEventListener("visibilitychange", refresh);
    return () => {
      alive.current = false;
      if (newTask) controller.close();
      else controller.detach();
      window.removeEventListener("online", refresh);
      document.removeEventListener("visibilitychange", refresh);
    };
  }, [controller, newTask]);
  useEffect(() => {
    try {
      draft
        ? localStorage.setItem(draftKey, draft)
        : localStorage.removeItem(draftKey);
    } catch {
      setError(
        new Error(
          "Your browser cannot save this draft. Keep this page open until it is sent.",
        ),
      );
    }
  }, [draft, draftKey]);
  useEffect(() => {
    const incoming = (location.state as { draft?: string } | null)?.draft;
    if (incoming) {
      if (draft && draft !== incoming) setOfferedDraft(incoming);
      else setDraft(incoming);
      navigate(location.pathname, { replace: true, state: null });
    }
  }, [location.key]);
  async function dispatch(command: PendingCommand) {
    if (sending.current || !alive.current || api.controller.signal.aborted)
      return;
    sending.current = true;
    setBusy(true);
    setError(undefined);
    try {
      const receipt = await api.mutate<Receipt>(command.path, command.body);
      if (!alive.current || api.controller.signal.aborted) return;
      outbox.clear();
      setPending(null);
      if (!command.preserveComposer) {
        setDraft("");
        setFiles([]);
      }
      if (newTask && receipt.taskId) navigate(`/tasks/${receipt.taskId}`);
      else
        controller.accepted(
          receipt,
          receipt.text || String(command.body.text || "Attached files"),
          command.createdAt,
        );
    } catch (e) {
      if (alive.current) setError(e);
    } finally {
      sending.current = false;
      if (alive.current) setBusy(false);
    }
  }
  const uiDisabled =
    state.loading || busy || !!pending || recording || voiceBusy;
  const sendUIAction = useCallback(
    (text: string) => {
      if (
        uiDisabled ||
        sending.current ||
        !alive.current ||
        api.controller.signal.aborted ||
        newTask
      )
        return;
      const command: PendingCommand = {
        path: taskId ? `/tasks/${taskId}/messages` : "/conversation/messages",
        body: {
          clientMessageId: crypto.randomUUID(),
          ...(!newTask ? { steer: true } : {}),
          text,
          clientContext: clientContext(),
          ...(!taskId && desktop?.deviceId
            ? { deviceId: desktop.deviceId }
            : {}),
        },
        createdAt: new Date().toISOString(),
        preserveComposer: true,
      };
      try {
        outbox.save(command);
        setPending(command);
        void dispatch(command);
      } catch (e) {
        setError(e);
      }
    },
    [uiDisabled, api, newTask, taskId, outbox, controller, desktop?.deviceId],
  );
  function send() {
    submit(draft);
  }
  function submit(text: string) {
    if (
      state.loading ||
      busy ||
      pending ||
      recording ||
      voiceBusy ||
      files.some((f) => f.status !== "ready") ||
      (!text.trim() && !files.length)
    )
      return;
    if (text.length > (newTask ? 4000 : 32768)) {
      setError(
        new Error(
          `Keep this message under ${newTask ? "4,000" : "32,768"} characters.`,
        ),
      );
      return;
    }
    const command = {
      path: newTask
        ? "/tasks"
        : taskId
          ? `/tasks/${taskId}/messages`
          : "/conversation/messages",
      body: {
        clientMessageId: crypto.randomUUID(),
        ...(!newTask ? { steer: true } : {}),
        text,
        clientContext: clientContext(),
        ...(!taskId && !newTask && desktop?.deviceId
          ? { deviceId: desktop.deviceId }
          : {}),
        ...(files.length ? { attachmentIds: files.map((f) => f.id) } : {}),
      },
      createdAt: new Date().toISOString(),
    };
    try {
      outbox.save(command);
      setPending(command);
      void dispatch(command);
    } catch (e) {
      setError(e);
    }
  }
  async function upload(file: Attachment) {
    try {
      await uploadAttachment(api, file);
      if (alive.current)
        setFiles((v) =>
          v.map((f) => (f.id === file.id ? { ...f, status: "ready" } : f)),
        );
    } catch (e) {
      if (alive.current)
        setFiles((v) =>
          v.map((f) =>
            f.id === file.id
              ? { ...f, status: "failed", error: (e as Error).message }
              : f,
          ),
        );
    }
  }
  function addFiles(incoming: File[]) {
    if (pending || busy) return;
    if (files.length + incoming.length > 8) {
      setError(new Error("Attach up to eight files per message."));
      return;
    }
    const additions: Attachment[] = incoming.map((file) => ({
      id: crypto.randomUUID(),
      file,
      status: "uploading",
    }));
    setFiles((v) => [...v, ...additions]);
    additions.forEach((f) => void upload(f));
  }
  const name = personalAgentName(profile.data);
  const working = state.active.length > 0;
  const showStop = working && !draft.trim() && !files.length;
  const deviceRecoveries = useDeviceRecoveries({
    enabled: !newTask && !taskId,
    progressKey: state.active.join(","),
    onContinue: (submissionId) => controller.resumeSubmission(submissionId),
    onEnded: () => void controller.refresh(),
  });
  const title = newTask
    ? "New conversation"
    : taskId
      ? state.title || "Conversation"
      : name;
  return (
    <VStack
      className="chat-page"
      gap={0}
      data-conversation={taskId || newTask ? "task" : "main"}
    >
      {!embedded && (
        <TopBar
          title={
            <>
              {!taskId && !newTask && <AgentMark profile={profile.data} />}
              <h1 title={title}>{title}</h1>
              {working && <small role="status">Replying…</small>}
            </>
          }
          trailing={
            taskId ? (
              <Button
                label="Conversations"
                href="/app/tasks"
                icon={<List />}
                isIconOnly
                variant="ghost"
              />
            ) : undefined
          }
        />
      )}
      <ConversationLayout
        composer={
          <VStack className="composer-region" gap={2}>
            {state.connection && (
              <HStack
                className="connection-status"
                gap={2}
                vAlign="center"
                hAlign="center"
                role="status"
              >
                <small>
                  {state.connection === "offline"
                    ? "Can’t reach Impo"
                    : "Reconnecting…"}
                </small>
                {state.connection === "offline" && (
                  <Button
                    label="Reload"
                    variant="ghost"
                    size="sm"
                    onClick={() => void controller.reconnect()}
                  />
                )}
              </HStack>
            )}
            {offeredDraft && (
              <HStack className="notice" gap={2} wrap="wrap">
                <p>
                  A Today suggestion is ready. Keep your draft or use the
                  suggestion.
                </p>
                <Button
                  label="Keep draft"
                  onClick={() => setOfferedDraft(undefined)}
                />
                <Button
                  label="Use suggestion"
                  onClick={() => {
                    setDraft(offeredDraft);
                    setOfferedDraft(undefined);
                  }}
                />
              </HStack>
            )}
            {pending && (
              <HStack className="notice" gap={2} wrap="wrap">
                <p>
                  {busy
                    ? "Sending…"
                    : "Couldn’t confirm your message. Retry sends it once."}
                </p>
                {!busy && (
                  <>
                    <Button
                      label="Retry"
                      onClick={() => void dispatch(pending)}
                    />
                    <Confirm
                      label="Dismiss retry"
                      title="Dismiss this saved retry?"
                      description="The message may already have reached Impo. Check your conversation history before sending it again. Dismissing does not cancel any work on the server."
                      action={async () => {
                        outbox.clear();
                        setPending(null);
                        setError(undefined);
                        await controller.refresh();
                      }}
                    />
                  </>
                )}
              </HStack>
            )}
            {!!error && <ErrorNotice error={error} />}
            {voice.error && (
              <VoiceInputNotice
                key={voice.error.kind}
                error={voice.error}
                onRetry={voice.toggle}
                onPermissionRestored={voice.permissionRestored}
                disabled={busy || !!pending || voiceBusy || recording}
              />
            )}
            {voice.permissionReady && (
              <p role="status">
                Microphone access is ready. Click to talk when you’re ready.
              </p>
            )}
            <MessageComposer
              className={`message-composer${recording ? " is-recording" : ""}`}
              value={draft}
              onChange={setDraft}
              onSubmit={send}
              isDisabled={busy || !!pending}
              isStopShown={showStop}
              placeholder={
                newTask
                  ? "What would you like to talk about?"
                  : "Chat or click to speak…"
              }
              input={
                <MessageComposerInput
                  handleRef={composerInput}
                  isDisabled={busy || !!pending || recording || voiceBusy}
                  onFiles={addFiles}
                  onKeyDown={(event) => {
                    if (
                      event.key !== "Enter" ||
                      event.shiftKey ||
                      event.nativeEvent.isComposing ||
                      event.nativeEvent.keyCode === 229
                    )
                      return;
                    // Preserve the draft until the server accepts the message.
                    event.preventDefault();
                    send();
                  }}
                />
              }
              headerActions={
                files.length ? (
                  <HStack className="composer-attachments" gap={2} wrap="wrap">
                    {files.map((f) => (
                      <HStack
                        key={f.id}
                        className="attachment"
                        gap={1}
                        vAlign="center"
                      >
                        <FileText />
                        <small>
                          {f.file.name} ·{" "}
                          {f.status === "uploading"
                            ? "Uploading…"
                            : f.status === "failed"
                              ? f.error
                              : "Ready"}
                        </small>
                        {f.status === "failed" && (
                          <Button
                            label="Retry upload"
                            size="sm"
                            onClick={() => {
                              setFiles((v) =>
                                v.map((x) =>
                                  x.id === f.id
                                    ? { ...x, status: "uploading" }
                                    : x,
                                ),
                              );
                              void upload(f);
                            }}
                          />
                        )}
                        <Button
                          label={`Remove ${f.file.name}`}
                          isIconOnly
                          icon={<X />}
                          variant="ghost"
                          size="sm"
                          isDisabled={!!pending}
                          onClick={() =>
                            setFiles((v) => v.filter((x) => x.id !== f.id))
                          }
                        />
                      </HStack>
                    ))}
                  </HStack>
                ) : undefined
              }
              footerActions={
                <HStack className="composer-tools" gap={1} vAlign="center">
                  <input
                    ref={input}
                    hidden
                    type="file"
                    multiple
                    accept=".pdf,.doc,.docx,.txt,.md,.csv,.json,.jpg,.jpeg,.png,.webp,.gif"
                    onChange={(e) => {
                      addFiles(Array.from(e.target.files || []));
                      e.target.value = "";
                    }}
                  />
                  <Button
                    label="Attach"
                    tooltip="Attach"
                    isIconOnly
                    icon={
                      <Plus
                        className="composer-icon composer-attach-icon"
                        strokeWidth={1.5}
                      />
                    }
                    variant="composer-attach"
                    isDisabled={busy || !!pending || recording || voiceBusy}
                    onClick={() => input.current?.click()}
                  />
                  <Button
                    label={recording ? "Click to send" : "Click to talk"}
                    tooltip={recording ? "Click to send" : "Click to talk"}
                    isIconOnly
                    icon={
                      recording ? (
                        <Square className="composer-icon" />
                      ) : (
                        <Mic className="composer-icon" strokeWidth={1.5} />
                      )
                    }
                    variant={recording ? "composer-recording" : "composer-voice"}
                    isDisabled={busy || !!pending || voiceBusy}
                    onClick={voice.toggle}
                  />
                  {(recording || voiceBusy) && (
                    <small
                      className="composer-mode"
                      data-active
                      role="status"
                      style={
                        recording
                          ? { color: "var(--impo-recording-ink)" }
                          : undefined
                      }
                    >
                      {recording
                        ? "Listening · click to send"
                        : voiceStarting
                          ? "Waiting for microphone…"
                          : "Transcribing…"}
                    </small>
                  )}
                  {voiceStarting && (
                    <Button
                      label="Cancel microphone request"
                      size="sm"
                      variant="secondary"
                      onClick={voice.cancel}
                    >
                      Cancel
                    </Button>
                  )}
                </HStack>
              }
              sendButton={
                showStop ? (
                  <Button
                    className="composer-send"
                    label="Stop reply"
                    tooltip="Stop reply"
                    isIconOnly
                    icon={<Square className="composer-icon" />}
                    variant="composer-send"
                    onClick={() => controller.cancel().catch(setError)}
                  />
                ) : (
                  <Button
                    className="composer-send"
                    label="Send message"
                    tooltip="Send message"
                    isIconOnly
                    icon={
                      <ArrowUp className="composer-icon" strokeWidth={2.5} />
                    }
                    variant="composer-send"
                    isLoading={busy}
                    isDisabled={
                      state.loading ||
                      !!pending ||
                      recording ||
                      voiceBusy ||
                      files.some((f) => f.status !== "ready") ||
                      (!draft.trim() && !files.length)
                    }
                    onClick={send}
                  />
                )
              }
            />
          </VStack>
        }
      >
        {state.loading || state.recoveringEmpty ? (
          <Loading label="Picking up where you left off…" />
        ) : state.messages.length > 0 &&
          state.messages.every(needsMessageHydration) ? (
          <VStack gap={3} padding={4} role="status">
            <p>Your conversation is still being restored.</p>
            {state.connection !== "offline" && (
              <Button
                label="Load conversation"
                onClick={() => void controller.reconnect()}
              />
            )}
          </VStack>
        ) : state.messages.length ? (
          <DeviceRecoveryProvider value={deviceRecoveries}>
            <ConversationHistory
              key={`${account}:${key}`}
              state={state}
              controller={controller}
              name={name}
              profile={profile.data}
              uiDisabled={uiDisabled}
              onUIAction={sendUIAction}
            />
          </DeviceRecoveryProvider>
        ) : taskId ? (
          <ChatWelcome
            title="How would you like to handle this?"
            body="Add your instructions below to continue this conversation."
          />
        ) : newTask ? (
          <ChatWelcome title="New conversation">
            <VStack gap={2}>
              {[
                "Explore an idea",
                "Plan my week",
                "Find something to learn",
              ].map((s) => (
                <Row
                  key={s}
                  title={s}
                  onClick={() => {
                    setDraft(s);
                    composerInput.current?.focus();
                  }}
                />
              ))}
            </VStack>
          </ChatWelcome>
        ) : (
          <ChatWelcome
            title="What's on your mind today?"
            body={`${profile.data?.displayName?.trim() ? `Hey ${profile.data.displayName.trim()}` : "Hey"} — ${name}, I like it. It feels both friendly and a little mysterious at the same time.`}
          >
            <VStack gap={2}>
              <Eyebrow>What should we start with?</Eyebrow>
              {scenarios.map(([title, subtitle]) => (
                <Row
                  key={title}
                  title={title}
                  detail={subtitle}
                  onClick={() => {
                    if (!uiDisabled)
                      submit(
                        title === "Something else"
                          ? "I have something else in mind"
                          : `Let's start with ${title.toLowerCase()}.`,
                      );
                  }}
                />
              ))}
            </VStack>
          </ChatWelcome>
        )}
      </ConversationLayout>
    </VStack>
  );
}
