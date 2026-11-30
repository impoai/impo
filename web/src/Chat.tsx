import { ConversationCallButton } from "./ConversationCallButton";
import { conversationCallTarget } from "./conversation-call";
import { taskDraftSource, taskDraftKey } from "./task-draft";
import { useDesktop } from "./Desktop";
import { useDebugMode } from "./debug-mode";
import {
  DeviceRecoveryProvider,
  useDeviceRecoveries,
} from "./DeviceRecoveries";
import {
  AgentMark,
  ConversationHistory,
  ConversationLayout,
} from "./ConversationHistory";
import { BranchHeader } from "./BranchHeader";
import { type ReactNode, useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState, useSyncExternalStore } from "react";
import { useLocation, useNavigate, useParams } from "react-router";
import { usePageWork } from "./page-activity";
import { usePageVisit } from "./page-visits";
import { useViewing } from "./presence";
import { sessionCursor } from "./read-state-logic";
import { settleChatWork, useChatCommandWork } from "./chat-command-work";
import { MessageComposer, MessageComposerInput } from "./MessageComposer";
import { ArrowUp, AudioLines, Camera, Keyboard, Plug, Plus, Square, X, List, Waypoints, Image as ImageIcon, FileVideo, Plane } from "lucide-react";
import { useConnectors } from "./connectors";
import { setupRows } from "./main-chat-opening";
import { MobileDownloadDialog } from "./MobileDownloadDialog";
import { useHoldToTalk } from "./HoldToTalk";
import { canHoldWith, composerControl, readInputMode, saveInputMode, showsVoiceKeyHint, type InputMode } from "./composer-hold";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { AttachmentPanel, ComposerAttachment, useComposerCamera } from "./ComposerAttachments";
import {
  VStack,
  HStack,
  Button,
  ErrorNotice,
  Loading,
  TopBar,
  Eyebrow,
  Row,
  Dialog,
  DialogBody,
  DialogHeader,
} from "./ui";
import { liveChoice, livePath } from "./live-choice";
import { canAttachIn } from "./gadget-sharing";
import type { Gadget } from "./api/types";
import { useGadgets, useProfile, useSession } from "./session";
import {
  ConversationController,
  conversationController,
} from "./api/conversation";
import { Outbox, outgoingStorage, type PendingCommand } from "./api/outbox";
import { OutgoingRecoveryNotice } from "./OutgoingMessages";
import { OutgoingCommands } from "./api/outgoing-commands";
import { ApiError, clientContext } from "./api/client";
import type { GroupMessageReceipt, Receipt } from "./api/types";
import { ConversationFeed, conversationSummary, type ConversationSummary } from "./conversation-view";
import { attachmentPart, uploadAttachment, type Attachment } from "./attachments";
import { callAvailable } from "./family";
import { OwnerSwitch, useOwnerSwitchShown } from "./FamilyContext";
import { personalAgentName } from "./personal-agent";
import { splitQuotedDraft } from "./quoted-draft";
import { replyDraft } from "./reply-text";
import { ComposerKeyHint, useComposerVoiceKeys, useVoiceInput, VoiceInputNotice, VoicePanel, VoiceRecoveryNotice } from "./VoiceInput";
import {
  useMarkSessionRead,
  useReadState,
  useRefreshReadState,
} from "./read-state";
import type { Message } from "./api/types";
import { autoRead, readsOnItsOwn } from "./auto-read";
import { AutoReadSwitch } from "./AutoReadSwitch";
import { cancelAutoReadRetries, startReading, unlockAudio } from "./read-aloud";
import { appendAgentMention, containsAgentMention } from "../../contracts/main-chat-mentions";
import { ChatMentionChoices, mentionTargets, useChatMentions } from "./ChatMentions";
import { mainChatPreview } from "./main-chat-preview";
import { PersonalAgentAvatar } from "./PersonalAgentAvatar";
import { useSyncConnected } from "./sync";

// The same scenario rows as iOS Main Chat, in the same order.
const scenarios: [string, string][] = [
  ["Work & Projects", "Move your ideas and everyday projects forward"],
  ["Schedule & To-dos", "Make room for what matters in your day"],
  ["Health & Fitness", "Build a routine for movement and recovery"],
  ["Investing & Personal Finance", "Research options and organize your goals"],
  ["Everyday Life", "A little more space for the things you love"],
  ["Learning & Ideas", "Explore a question, a book, or something new"],
  ["Something else", "I have something else in mind"],
];
const personalStarters = [
  { title: "Generate an image", detail: "Describe the image you want to make", icon: ImageIcon, prompt: "Help me generate an image. Ask what I want it to show." },
  { title: "Make a short video", detail: "Start with a script and a shot list", icon: FileVideo, prompt: "Help me make a short video. Ask about my idea, then draft a script and a shot list." },
];
const groupStarter = {
  title: "Plan a group outing", detail: "Ask @impo to suggest ideas for everyone", icon: Plane,
  prompt: "@impo Help us plan an outing together. Ask what dates and activities work for everyone.",
};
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
      <img className="greeting-orb" src="/app/assets/greeting-orb.png" alt="" />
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
  gadgetName,
}: {
  newTask?: boolean;
  conversationId?: string;
  embedded?: boolean;
  /** The gadget whose standing conversation this is (contracts/gadget-conversation.md). */
  gadgetName?: string;
}) {
  const route = useParams();
  const taskId = conversationId || route.taskId;
  const { api, account } = useSession();
  const isMainChat = !taskId && !newTask;
  const profile = useProfile();
  const preview = isMainChat && mainChatPreview(profile.data);
  const familyIM = preview && !!api.owner;
  const connected = useSyncConnected();
  const groupModeLoading = isMainChat && !!api.owner && !profile.data;
  const name = personalAgentName();
  const switchShown = useOwnerSwitchShown();
  const desktop = useDesktop();
  // Opened from Conversations: the gadget list the app already loaded, without fetching it here.
  const gadgets = useGadgets(preview);
  const location = useLocation();
  const navigate = useNavigate();
  const pageWork = usePageWork();
  const pageVisit = usePageVisit();
  const connectorList = useConnectors();
  const firstRewinds = useQuery({
    queryKey: ["main-chat-opening", "rewinds"],
    queryFn: ({ signal }) =>
      api.get<{ sessions: { status: string }[] }>("/listening/sessions", signal),
    // Rewind is Personal only: a Family's Main Chat offers no "Start a Rewind" (contracts/family-everyday.md).
    enabled: !taskId && !newTask && !api.owner,
    retry: false,
  });
  const setup = setupRows({
    connectors: connectorList.data?.connectors,
    // An `empty` session (nothing was said) is not a Rewind, as the Rewind list hides it too.
    rewinds: firstRewinds.data?.sessions.filter((session) => session.status !== "empty").length,
    canRecord: !!window.impoDesktop?.rewindStart,
  });
  const [phoneApps, setPhoneApps] = useState(false);
  // The Mac records here in one tap; if it cannot (screen permission), Rewind opens with its own controls.
  const startRewind = async () => {
    const currentPage = pageWork();
    try {
      await window.impoDesktop?.rewindStart?.({ hours: 1 });
    } catch {
      /* Rewind shows why. */
    }
    if (currentPage()) navigate("/rewind");
  };
  const feedSource = newTask ? taskDraftSource(location.search) : undefined;
  const key = newTask ? taskDraftKey(feedSource) : taskId || "main";
  // Drafts and the outbox belong to the active owner (contracts/family.md, Active context).
  const draftKey = `impo:draft:${encodeURIComponent(api.scope)}:${key}`;
  const deliveryStorage = useMemo(outgoingStorage, []);
  const draftUnreadable = useRef(false);
  const [draft, setDraft] = useState(
    () => { try { return deliveryStorage.getItem(draftKey) || ""; } catch { draftUnreadable.current = true; return ""; } },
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
  // Per-delta state goes to the list only; this page reads its summary (docs/web-rendering.md).
  const feed = useMemo(
    () =>
      new ConversationFeed(
        newTask ? { ...controller.state, loading: false } : controller.state,
      ),
    [controller, newTask],
  );
  const [state, setState] = useState<ConversationSummary>(() =>
    conversationSummary(feed.get()),
  );
  // The gadget whose standing conversation this is, from the list the app already loaded.
  const gadget = taskId
    ? gadgets.data?.gadgets.find((value) => value.conversation?.taskId === taskId)
    : undefined;
  // A member of a shared gadget sends text and voice, not files (contracts/gadget-sharing.md).
  const attachable = canAttachIn(state.access, gadget);
  const outbox = useMemo(
    () => new Outbox(api.scope, key, deliveryStorage),
    [api, key],
  );
  const deliveries = useMemo(() => new OutgoingCommands(outbox, `${api.scope}:${key}`, deliveryStorage, api.controller.signal), [outbox, api.scope, key]);
  const [pending, setPending] = useState<PendingCommand | null>(deliveries.pending);
  const outgoing = useSyncExternalStore(deliveries.subscribe, deliveries.get);
  const deliveryRecovery = useSyncExternalStore(deliveries.subscribe, deliveries.getRecovery);
  const storageRecovery = deliveryRecovery ?? (draftUnreadable.current ? "Your saved draft couldn't be read. It has been kept. Reload saved messages before sending." : undefined);
  const reloadSavedMessages = () => {
    deliveries.reload(); setPending(deliveries.pending());
    if (draftUnreadable.current) {
      try {
        const saved = deliveryStorage.getItem(draftKey) || "";
        draftUnreadable.current = false;
        setDraft((current) => current || saved);
      } catch { draftUnreadable.current = true; }
    }
  };
  useEffect(() => { setPending(deliveries.pending()); }, [deliveries, outgoing, deliveryRecovery]);
  useEffect(() => {
    const observe = () => { try { deliveries.observe(feed.get().messages); } catch (cause) { setError(cause); } };
    observe();
    return feed.subscribe(observe);
  }, [deliveries, feed]);
  const commands = useChatCommandWork(api.controller.signal);
  const busy = commands.busy;
  const [error, setError] = useState<unknown>();
  const [files, setFiles] = useState<Attachment[]>([]);
  const input = useRef<HTMLInputElement>(null);
  const photoInput = useRef<HTMLInputElement>(null);
  const [panelOpen, setPanelOpen] = useState(false);
  const queryClient = useQueryClient();
  const [liveNotice, setLiveNotice] = useState<string>();
  const [livePicker, setLivePicker] = useState<Gadget[]>();
  // The Live tile reads the gadgets afresh: who is online changes from minute to minute.
  const startLive = async () => {
    const currentPage = pageWork();
    setLiveNotice(undefined);
    try {
      const { gadgets: list } = await queryClient.fetchQuery({
        queryKey: ["/gadgets"],
        queryFn: ({ signal }) => api.get<{ gadgets: Gadget[] }>("/gadgets", signal),
        staleTime: 0,
      });
      const choice = liveChoice(list);
      if (!currentPage()) return;
      if (choice.kind === "start") navigate(livePath(choice.gadget));
      else if (choice.kind === "pick") setLivePicker(choice.gadgets);
      else setLiveNotice(choice.text);
    } catch (cause) {
      setError(cause);
    }
  };
  const composerInput = useRef<HTMLTextAreaElement>(null);
  const focusFrame = useRef<number>(undefined);
  const appendVoice = useCallback(
    (text: string) => setDraft((value) => value + (value ? "\n" : "") + text),
    [],
  );
  const [heldText, setHeldText] = useState<string>();
  const [voiceToAgent, setVoiceToAgent] = useState(false);
  const [inputMode, setInputMode] = useState<InputMode>(() => splitQuotedDraft(draft).quote !== null ? "text" : readInputMode(browserStorage()));
  const [holdNotice, setHoldNotice] = useState<string>();
  const focusAfterMode = useRef(false);
  const [insertedVoice, setInsertedVoice] = useState(0);
  const voiceScope = `${api.scope}:${key}`;
  const insertVoice = useCallback((text: string) => {
    appendVoice(text);
    focusAfterMode.current = true;
    setInputMode("text");
    setInsertedVoice((n) => n + 1);
  }, [appendVoice]);
  const voice = useVoiceInput(api, voiceScope, { onSend: setHeldText, onInsert: insertVoice });
  const composerArea = useRef<HTMLDivElement>(null);
  const stopTap = useRef(false);
  const recording = voice.state === "recording";
  const voiceStarting = voice.state === "requesting";
  const voiceBusy = voiceStarting || voice.state === "transcribing";
  const debug = useDebugMode();
  useEffect(() => {
    if (!newTask) {
      // Auto read (contracts/message-actions.md): a reply to this page's own send, live, in Main Chat.
      const mainChat = historyPath === "/conversation";
      const readReply = (reply: Message) => {
        if (
          readsOnItsOwn({
            switchOn: autoRead.enabled(),
            mainChat,
            own: true,
            status: reply.status,
            text: reply.text,
            foreground: document.visibilityState === "visible",
          })
        )
          void startReading(api, reply.id, { automatic: true }).catch(() => {});
      };
      controller.attach((next) => {
        feed.set(next);
        setState((previous) => conversationSummary(next, previous));
      }, readReply);
    }
    // Later changes arrive through the change stream (contracts/sync.md), not focus or network events.
    return () => {
      if (focusFrame.current !== undefined) cancelAnimationFrame(focusFrame.current);
      focusAfterMode.current = false;
      if (newTask) controller.close();
      else controller.detach();
    };
  }, [controller, newTask, api, historyPath]);
  useEffect(() => {
    if (!newTask) void controller.refresh();
  }, [controller, newTask, debug]);
  // v1: no Call in a Family; it would write to the person's Personal Main Chat (contracts/family.md).
  const owner = api.owner;
  const readState = useReadState();
  const refreshReadState = useRefreshReadState();
  const sessionId = newTask ? undefined : state.conversationId;
  const markRead = useMarkSessionRead(sessionId);
  const readPosition = newTask
    ? undefined
    : sessionCursor(readState.data, sessionId);
  useViewing(sessionId, pageVisit.active);
  const emptySession =
    !!sessionId && pageVisit.active && !state.loading && !state.hasMessages;
  useEffect(() => {
    if (emptySession) markRead(0, true);
  }, [emptySession, markRead]);
  const newestFinished = isMainChat ? state.newestFinished : 0;
  useEffect(() => {
    if (newestFinished) refreshReadState();
  }, [newestFinished, refreshReadState]);
  useEffect(() => {
    if (draftUnreadable.current) return;
    try {
      draft
        ? deliveryStorage.setItem(draftKey, draft)
        : deliveryStorage.removeItem(draftKey);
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
      offerDraft(incoming);
      navigate(location.pathname + location.search, { replace: true, state: null });
    }
  }, [location.key]);
  function dispatch(command: PendingCommand): boolean {
    const currentPage = pageWork();
    // Sending ends Auto read's pending retries, and inside the tap or key press it lets the reply play later.
    cancelAutoReadRetries();
    unlockAudio();
    const started = commands.start(async () => {
      api.controller.signal.throwIfAborted();
      setPending(command);
      const receipt = await deliveries.dispatch(String(command.body.clientMessageId), (frozen) => api.mutate<Receipt | GroupMessageReceipt>(frozen.path, frozen.body));
      return { command, receipt };
    }, ({ command, receipt }) => {
      setPending((current) => current?.body.clientMessageId === command.body.clientMessageId ? null : current);
      if (newTask && "taskId" in receipt && receipt.taskId) {
        void queryClient.invalidateQueries({ queryKey: ["/tasks"] });
        const accepted = deliveries.get().find((row) => row.delivery.clientId === command.body.clientMessageId);
        if (accepted) new OutgoingCommands(new Outbox(api.scope, receipt.taskId, deliveryStorage), `${api.scope}:${receipt.taskId}`, deliveryStorage, api.controller.signal).adopt(accepted);
        conversationController(api, `/tasks/${receipt.taskId}/conversation`).admitted(receipt);
        if (currentPage()) navigate(`/tasks/${receipt.taskId}`);
      }
      else if ("submissionId" in receipt)
        controller.admitted(receipt);
      else {
        const attachmentIds = Array.isArray(command.body.attachmentIds)
          ? command.body.attachmentIds
          : [];
        const parts = command.parts ?? [];
        const text = receipt.text || (!parts.length && attachmentIds.length ? "Attached files" : "");
        controller.acceptedGroupMessage(
          { ...receipt, text },
          command.createdAt,
          parts,
        );
      }
    }, (e) => {
      // A clip without speech accepted nothing; sending it again cannot help.
      if (e instanceof ApiError && e.code === "empty_transcript") {
        setPending(null);
        setHoldNotice("Didn’t catch that. Hold while you speak, then release.");
      } else setError(e);
    });
    if (started) { pageVisit.reveal(); setError(undefined); }
    return started;
  }
  const uiDisabled =
    groupModeLoading || state.loading || busy || !!pending || !!storageRecovery || recording || voiceBusy;
  const quoteReply = useCallback((text: string) => {
    setDraft((current) => replyDraft(text, current));
    if (inputMode === "voice") {
      focusAfterMode.current = true;
      setInputMode("text");
    } else composerInput.current?.focus();
  }, [inputMode]);
  const sendUIAction = useCallback(
    (text: string) => {
      if (
        uiDisabled ||
        !commands.canStart() ||
        newTask
      )
        return;
      const command: PendingCommand = {
        path: familyIM ? "/family/main-chat/agent" : taskId ? `/tasks/${taskId}/messages` : "/conversation/messages",
        body: {
          clientMessageId: crypto.randomUUID(),
          ...(!newTask ? { steer: true } : {}),
          text: familyIM ? `@${name} ${text}` : text,
          clientContext: clientContext(),
          ...(!taskId && desktop?.deviceId
            ? { deviceId: desktop.deviceId }
            : {}),
        },
        createdAt: new Date().toISOString(),
        preserveComposer: true,
      };
      try {
        deliveries.capture(command);
        setPending(command);
        void dispatch(command);
      } catch (e) {
        setError(e);
      }
    },
    [uiDisabled, api, newTask, taskId, familyIM, name, outbox, controller, desktop?.deviceId, commands.canStart, commands.start],
  );
  function send() {
    if (submit(draft)) composerInput.current?.focus({ preventScroll: true });
  }
  function submit(text: string): boolean {
    if (
      state.loading ||
      !commands.canStart() ||
      busy ||
      pending ||
      storageRecovery ||
      recording ||
      voiceBusy || groupModeLoading ||
      files.some((f) => f.status !== "ready") ||
      (!text.trim() && !files.length)
    )
      return false;
    if (text.length > (newTask ? 4000 : 32768)) {
      setError(
        new Error(
          `Keep this message under ${newTask ? "4,000" : "32,768"} characters.`,
        ),
      );
      return false;
    }
    const gadgetTarget = preview ? mentions.target : undefined;
    const groupMessage = familyIM && !gadgetTarget && !containsAgentMention(text.split("\n").filter(line => !line.startsWith(">")).join("\n"));
    const command = {
      path: groupMessage ? "/family/main-chat/messages" : familyIM ? "/family/main-chat/agent" : newTask
        ? "/tasks"
        : taskId
          ? `/tasks/${taskId}/messages`
          : "/conversation/messages",
      body: {
        clientMessageId: crypto.randomUUID(),
        ...(feedSource ? { feedSource } : {}),
        ...(!newTask && !groupMessage ? { steer: true } : {}),
        text,
        ...(!groupMessage ? { clientContext: clientContext() } : {}),
        ...(gadgetTarget ? { gadgetTarget } : {}),
        ...(!groupMessage && !taskId && !newTask && desktop?.deviceId
          ? { deviceId: desktop.deviceId }
          : {}),
        ...(files.length ? { attachmentIds: files.map((f) => f.id) } : {}),
      },
      createdAt: new Date().toISOString(),
      parts: files.map(attachmentPart),
    };
    try {
      deliveries.capture(command, () => deliveryStorage.removeItem(draftKey));
      setPending(command);
      setDraft("");
      setFiles([]);
      mentions.clear();
      void dispatch(command);
      return true;
    } catch (e) {
      setError(e);
      return false;
    }
  }
  async function upload(file: Attachment) {
    if (!pageWork()() || api.controller.signal.aborted) return;
    await settleChatWork(api.controller.signal, () => uploadAttachment(api, file, account), (preview) => {
      setFiles((v) =>
        v.map((f) => (f.id === file.id ? { ...f, status: "ready", preview } : f)),
      );
    }, (e) => {
      setFiles((v) =>
        v.map((f) =>
          f.id === file.id
            ? { ...f, status: "failed", error: (e as Error).message }
            : f,
        ),
      );
    });
  }
  function addFiles(incoming: File[]) {
    if (!commands.canStart() || pending || busy || !attachable) return;
    if (files.length + incoming.length > 8) {
      setError(new Error("Attach up to eight files per message."));
      return;
    }
    const additions: Attachment[] = incoming.map((file) => ({
      id: crypto.randomUUID(),
      file,
      previewId: crypto.randomUUID(),
      status: "uploading",
    }));
    setFiles((v) => [...v, ...additions]);
    additions.forEach((f) => void upload(f));
  }
  const camera = useComposerCamera((file) => addFiles([file]));
  const attachDisabled = busy || !!pending || recording || voiceBusy;
  const hasText = !!draft.trim();
  const hasDraft = hasText || files.length > 0;
  const uploading = files.some((f) => f.status !== "ready");
  const showsSend = composerControl({ mode: inputMode, hasText, files: files.length }) === "send";
  const canHold =
    voice.handsFree || (canHoldWith({ hasText, uploading }) && !busy && !pending && !uiDisabled && !state.loading && voice.state === "idle");
  const hold = useHoldToTalk({
    mode: inputMode,
    canHold,
    onBegin(fromKeys) {
      if (voice.handsFree) {
        stopTap.current = true;
        return;
      }
      stopTap.current = false;
      setHoldNotice(undefined);
      setPanelOpen(false);
      composerInput.current?.blur();
      voice.start(inputMode === "voice" || fromKeys, { mode: inputMode, keys: fromKeys });
    },
    onSend() {
      if (stopTap.current) {
        stopTap.current = false;
        voice.finish();
        return;
      }
      voice.release();
      unlockAudio();
    },
    onTap() {
      if (stopTap.current) {
        stopTap.current = false;
        voice.finish();
        return;
      }
      voice.tap();
    },
    onCancel() {
      if (stopTap.current) stopTap.current = false;
      else voice.cancel();
    },
    onInterrupt() {
      if (stopTap.current) stopTap.current = false;
      else voice.interrupt();
    },
  });
  useEffect(() => voice.armCancel(hold.cancelled), [hold.cancelled]);
  useEffect(() => {
    if (heldText === undefined || voice.state !== "idle") return;
    setHeldText(undefined);
    const spoken = familyIM && voiceToAgent ? `@${name} ${heldText}` : heldText;
    if (familyIM && voiceToAgent) setVoiceToAgent(false);
    if (!submit(spoken)) appendVoice(spoken);
  });
  function focusDraftEnd() {
    const input = composerInput.current;
    if (!input) return;
    input.focus({ preventScroll: true });
    input.setSelectionRange(input.value.length, input.value.length);
  }
  useLayoutEffect(() => {
    if (!focusAfterMode.current || inputMode !== "text") return;
    focusAfterMode.current = false;
    focusDraftEnd();
  }, [inputMode, insertedVoice]);
  // A draft placed from Today is edited in the text field, never sent.
  const focusDraft = () => {
    const currentPage = pageWork();
    if (inputMode === "voice") {
      focusAfterMode.current = true;
      setInputMode("text");
    } else {
      if (focusFrame.current !== undefined) cancelAnimationFrame(focusFrame.current);
      focusFrame.current = requestAnimationFrame(() => {
        if (currentPage()) focusDraftEnd();
      });
    }
  };
  function offerDraft(prompt: string) {
    if (draft.trim() && draft !== prompt) {
      setOfferedDraft(prompt);
    } else {
      setDraft(prompt);
      focusDraft();
    }
  }
  // A new branch opens ready for the first question (contracts/branches.md).
  const branchFocused = useRef<string>(undefined);
  useEffect(() => {
    if (!taskId || !state.branch || state.hasMessages || branchFocused.current === taskId) return;
    branchFocused.current = taskId;
    focusDraft();
  }, [taskId, state.branch, state.hasMessages]);
  const switchMode = (mode: InputMode) => {
    saveInputMode(browserStorage(), mode);
    setPanelOpen(false);
    focusAfterMode.current = mode === "text";
    if (mode === "voice") composerInput.current?.blur();
    else if (familyIM && voiceToAgent) insertAgentMention();
    setInputMode(mode);
  };
  const voiceKeys = useComposerVoiceKeys({
    enabled: canHold || hold.holding,
    scope: composerArea,
    press: hold.keys.press,
    release: hold.keys.release,
    interrupt: hold.keys.interrupt,
    focus: () => {
      if (inputMode === "voice") switchMode("text");
      else focusDraftEnd();
    },
  });
  const keyHint = showsVoiceKeyHint({
    keyboard: voiceKeys.keyboard,
    focusFree: voiceKeys.focusFree,
    dialogFree: voiceKeys.dialogFree,
    canHold,
    empty: draft === "",
    idle: voice.state === "idle" && !voice.handsFree && !hold.holding,
  });
  const quoted = splitQuotedDraft(draft);
  const mentionChoices = preview ? mentionTargets(name, gadgets.data?.gadgets ?? [], familyIM) : [];
  const mentions = useChatMentions(composerInput, quoted.body, body => setDraft(quoted.prefix + body), mentionChoices);
  function insertAgentMention() {
    setDraft((current) => {
      const { prefix, body } = splitQuotedDraft(current);
      return prefix + appendAgentMention(body, name);
    });
    setVoiceToAgent(false);
    mentions.close();
  }
  const working = state.working;
  const showStop = working && !draft.trim() && !files.length;
  const deviceRecoveries = useDeviceRecoveries({
    enabled: !newTask && !taskId,
    progressKey: state.active,
    onContinue: (submissionId) => controller.resumeSubmission(submissionId),
    onEnded: () => void controller.refresh(),
  });
  const title = newTask
    ? "New conversation"
    : taskId
      ? state.title || "Conversation"
      : familyIM ? 'Group chat' : name;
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
              {isMainChat && !familyIM && <AgentMark profile={profile.data} />}
              <h1 title={title}>{title}</h1>
            </>
          }
          // The switch is the centre of Main Chat's top bar, where the agent's picture is.
          control={isMainChat && switchShown ? <OwnerSwitch /> : undefined}
          trailing={
            <>
              {taskId && <Button label="Conversations" href="/app/tasks" icon={<List />} isIconOnly variant="ghost" />}
              {isMainChat && <AutoReadSwitch />}
              <ConversationCallButton target={conversationCallTarget({ mainChat: isMainChat, taskId, name: title, family: !callAvailable(owner) })} />
            </>
          }
        />
      )}
      {familyIM && !state.connection && (connected === false || debug) && <HStack hAlign="center">
        <small className="lede" role="status">
          {connected === true ? "Connected" : connected === false ? "Reconnecting…" : "Connecting…"}
        </small>
      </HStack>}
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
                  A suggestion is ready. Keep your draft or use the suggestion.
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
                    focusDraft();
                  }}
                />
              </HStack>
            )}
            <OutgoingRecoveryNotice message={storageRecovery} reload={reloadSavedMessages} />
            {!!error && <ErrorNotice error={error} />}
            {liveNotice && (
              <HStack className="notice" gap={2} wrap="wrap" vAlign="center">
                <p role="status">{liveNotice}</p>
                <Button
                  label="Dismiss"
                  variant="ghost"
                  size="sm"
                  onClick={() => setLiveNotice(undefined)}
                />
              </HStack>
            )}
            {livePicker && (
              <Dialog isOpen width={420} purpose="info" onOpenChange={(open) => !open && setLivePicker(undefined)}>
                <DialogHeader title="Go Live with" onOpenChange={(open) => !open && setLivePicker(undefined)} />
                <DialogBody>
                  <ul className="gadget-list live-picker">
                    {livePicker.map((gadget) => (
                      <li key={gadget.pairingId}>
                        <Row
                          icon={Waypoints}
                          title={gadget.name}
                          detail={gadget.live ? "In Live · Join" : "Online"}
                          onClick={() => {
                            setLivePicker(undefined);
                            navigate(livePath(gadget));
                          }}
                        />
                      </li>
                    ))}
                  </ul>
                </DialogBody>
              </Dialog>
            )}
            {voice.error && (
              <VoiceInputNotice
                key={voice.error.kind}
                error={voice.error}
                onRetry={() => void voice.retry()}
                onPermissionRestored={voice.permissionRestored}
                disabled={busy || !!pending || voiceBusy || recording}
              />
            )}
            {holdNotice && (
              <HStack className="notice" gap={2} wrap="wrap" vAlign="center">
                <p role="status">{holdNotice}</p>
                <Button label="Dismiss" variant="ghost" size="sm" onClick={() => setHoldNotice(undefined)} />
              </HStack>
            )}
            {voice.permissionReady && (
              <p role="status">
                Microphone access is ready. Hold to talk when you’re ready.
              </p>
            )}
            <VoiceRecoveryNotice api={api} scope={voiceScope} onInsert={insertVoice} />
            <VoicePanel voice={voice} anchor={composerArea} />
            {inputMode === "text" && <ChatMentionChoices menu={mentions} profile={profile.data} />}
            <div ref={composerArea} className="composer-hold-area" data-mode={inputMode} {...hold.area}>
            <MessageComposer
              className={`message-composer${recording || hold.holding ? " is-recording" : ""}${hold.cancelled ? " is-cancelling" : ""}`}
              handleRef={composerInput}
              inputHint={inputMode === "text" && keyHint ? <ComposerKeyHint /> : undefined}
              quote={quoted.quote === null ? undefined : { text: quoted.quote, remove: () => setDraft(quoted.body), disabled: busy || !!pending || recording || voiceBusy }}
              input={
                inputMode === "voice" ? (
                  <Button
                    className="composer-hold"
                    label={uploading ? "Uploading…" : voice.handsFree ? "Tap to stop" : familyIM && voiceToAgent ? `Hold to ask ${name}` : "Hold to talk"}
                    variant="composer-hold"
                    width="100%"
                    isDisabled={!hold.holding && !voice.handsFree && (groupModeLoading || hasText || uploading || busy || !!pending || voiceBusy)}
                    {...hold.bar}
                  >
                    {keyHint && !(familyIM && voiceToAgent) ? <ComposerKeyHint /> : undefined}
                  </Button>
                ) : (
                <MessageComposerInput
                  handleRef={composerInput}
                  value={quoted.body}
                  onChange={mentions.changed}
                  placeholder={
                    keyHint
                      ? ""
                      : newTask
                        ? "What would you like to talk about?"
                        : familyIM ? `Message or @${name}` : "Chat or hold to speak…"
                  }
                  isDisabled={recording || voiceBusy}
                  isReadOnly={busy || !!pending}
                  onFiles={addFiles}
                  onFocus={() => setPanelOpen(false)}
                  onKeyDown={(event) => {
                    if (mentions.key(event)) return;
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
                )
              }
              headerActions={
                <>
                {files.length ? (
                  <HStack className="composer-attachments composer-attachment-row" gap={2} vAlign="center">
                    {files.map((f) => (
                      <ComposerAttachment
                        key={f.id}
                        attachment={f}
                        removeDisabled={!!pending}
                        onRetry={() => {
                          setFiles((v) =>
                            v.map((x) =>
                              x.id === f.id
                                ? { ...x, status: "uploading" }
                                : x,
                            ),
                          );
                          void upload(f);
                        }}
                        onRemove={() =>
                          setFiles((v) => v.filter((x) => x.id !== f.id))
                        }
                      />
                    ))}
                  </HStack>
                ) : undefined}
                </>
              }
              leadingActions={
                attachable && (
                <>
                  <input
                    ref={input}
                    hidden
                    type="file"
                    multiple
                    onChange={(e) => {
                      addFiles(Array.from(e.target.files || []));
                      e.target.value = "";
                    }}
                  />
                  <input
                    ref={photoInput}
                    hidden
                    type="file"
                    accept="image/*"
                    multiple
                    onChange={(e) => {
                      addFiles(Array.from(e.target.files || []));
                      e.target.value = "";
                    }}
                  />
                  {camera.element}
                  <Button
                    className="composer-camera"
                    label="Take a photo"
                    tooltip="Take a photo"
                    isIconOnly
                    icon={<Camera className="composer-icon" strokeWidth={1.5} />}
                    variant="composer-attach"
                    isDisabled={attachDisabled}
                    onClick={() => {
                      setPanelOpen(false);
                      camera.start();
                    }}
                  />
                </>
                )
              }
              footerActions={
                // While a hold lasts the overlay above says what is happening.
                (recording && !hold.holding) || voiceBusy ? (
                  <HStack
                    className="composer-tools"
                    gap={1}
                    vAlign="center"
                    wrap="wrap"
                  >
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
                        ? "Listening…"
                        : voiceStarting
                          ? "Waiting for microphone…"
                          : "Transcribing…"}
                    </small>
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
                ) : undefined
              }
              sendButton={
                <>
                  {familyIM && <Button
                    label={inputMode === "text" ? `Mention ${name}` : voiceToAgent
                      ? `Next voice message goes to ${name}` : `Send the next voice message to ${name}`}
                    tooltip={`Mention ${name}`}
                    isIconOnly
                    icon={<PersonalAgentAvatar size={32} />}
                    className="composer-agent-button"
                    variant="composer-attach"
                    aria-pressed={inputMode === "voice" ? voiceToAgent : undefined}
                    isDisabled={recording || voiceBusy || hold.holding || busy || !!pending}
                    onClick={() => {
                      if (inputMode === "voice") setVoiceToAgent((value) => !value);
                      else {
                        insertAgentMention();
                        focusDraft();
                      }
                    }}
                  />}
                  {showStop && (
                    <Button
                      className="composer-send"
                      label="Stop reply"
                      tooltip="Stop reply"
                      isIconOnly
                      icon={<Square className="composer-icon" />}
                      variant="composer-send"
                      onClick={() => controller.cancel().catch(setError)}
                    />
                  )}
                  {showsSend ? (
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
                        state.loading || groupModeLoading ||
                        !!pending ||
                        recording ||
                        voiceBusy ||
                        files.some((f) => f.status !== "ready") ||
                        !hasDraft
                      }
                      onClick={send}
                    />
                  ) : (
                    <Button
                      className="composer-mode-toggle"
                      label={inputMode === "voice" ? "Switch to keyboard" : "Switch to voice"}
                      tooltip={inputMode === "voice" ? "Switch to keyboard" : "Switch to voice"}
                      isIconOnly
                      icon={
                        inputMode === "voice" ? (
                          <Keyboard className="composer-icon" strokeWidth={1.5} />
                        ) : (
                          <AudioLines className="composer-icon" strokeWidth={1.5} />
                        )
                      }
                      variant="composer-voice"
                      isDisabled={recording || voiceBusy || hold.holding}
                      onClick={() => switchMode(inputMode === "voice" ? "text" : "voice")}
                    />
                  )}
                  {attachable && (
                  <Button
                    label={panelOpen ? "Close attachments" : "Attach"}
                    tooltip={panelOpen ? "Close attachments" : "Attach"}
                    isIconOnly
                    icon={
                      panelOpen ? (
                        <X className="composer-icon composer-attach-icon" strokeWidth={1.5} />
                      ) : (
                        <Plus className="composer-icon composer-attach-icon" strokeWidth={1.5} />
                      )
                    }
                    variant="composer-attach"
                    aria-expanded={panelOpen}
                    isDisabled={attachDisabled && !panelOpen}
                    onClick={() => {
                      if (!panelOpen) composerInput.current?.blur();
                      setPanelOpen(!panelOpen);
                    }}
                  />
                  )}
                </>
              }
            />
            </div>
            {panelOpen && attachable && (
              <AttachmentPanel
                disabled={attachDisabled}
                onCamera={() => {
                  setPanelOpen(false);
                  camera.start();
                }}
                onPhotos={() => {
                  setPanelOpen(false);
                  photoInput.current?.click();
                }}
                onFiles={() => {
                  setPanelOpen(false);
                  input.current?.click();
                }}
                onCall={isMainChat && callAvailable(owner) ? () => navigate("/call") : undefined}
                onLive={
                  isMainChat
                    ? () => {
                        setPanelOpen(false);
                        void startLive();
                      }
                    : undefined
                }
                onEscape={() => setPanelOpen(false)}
              />
            )}
          </VStack>
        }
      >
        {state.loading || state.recoveringEmpty ? (
          <Loading label="Picking up where you left off…" />
        ) : state.restoring ? (
          <VStack gap={3} padding={4} role="status">
            <p>Your conversation is still being restored.</p>
            {state.connection !== "offline" && (
              <Button
                label="Load conversation"
                onClick={() => void controller.reconnect()}
              />
            )}
          </VStack>
        ) : state.hasMessages || outgoing.length > 0 ? (
          <DeviceRecoveryProvider value={deviceRecoveries}>
            <ConversationHistory
              key={`${api.scope}:${key}`}
              feed={feed}
              outgoing={outgoing}
              retryOutgoing={(row) => { setPending(row.command); void dispatch(row.command); }}
              dismissOutgoing={deliveryRecovery ? undefined : (row) => { deliveries.dismiss(row.delivery.clientId); setPending(null); setError(undefined); void controller.refresh(); }}
              controller={controller}
              name={name}
              gadgetName={gadgetName ?? gadget?.name}
              uiDisabled={uiDisabled}
              onUIAction={sendUIAction}
              onReply={quoteReply}
              readPosition={readPosition}
              onRead={newTask ? undefined : markRead}
              branchable={isMainChat}
              familyIM={familyIM ? { profile: profile.data } : undefined}
              branch={taskId ? state.branch : undefined}
            />
          </DeviceRecoveryProvider>
        ) : taskId && state.branch ? (
          <BranchHeader branch={state.branch} />
        ) : taskId ? (
          <ChatWelcome
            title="How would you like to handle this?"
            body="Add your instructions below to continue this conversation."
          />
        ) : newTask ? (
          <ChatWelcome title="New conversation" />
        ) : familyIM ? (
          <VStack gap={2} className="chat-welcome">
            <h2 className="page-title">Group chat</h2>
            <p className="lede">Send a message or mention @{name} or a gadget.</p>
            <Row title={groupStarter.title} detail={groupStarter.detail} icon={groupStarter.icon}
              onClick={() => { if (!uiDisabled) offerDraft(groupStarter.prompt); }} />
          </VStack>
        ) : (
          <ChatWelcome
            title="What's on your mind today?"
            body={`${profile.data?.displayName?.trim() ? `Hey ${profile.data.displayName.trim()}` : "Hey"}! I’m ${name}, your agent.`}
          >
            <VStack gap={2}>
              <Eyebrow>What should we start with?</Eyebrow>
              {/* contracts/main-chat-opening.md: what the account still needs first, then the scenarios. */}
              {setup.map((row, index) => (
                <Row
                  key={row.id}
                  title={row.title}
                  detail={row.detail}
                  icon={row.id === "connect" ? Plug : AudioLines}
                  end={<small className="row-detail">{String(index + 1).padStart(2, "0")}</small>}
                  onClick={() =>
                    row.id === "connect"
                      ? navigate("/connections")
                      : window.impoDesktop?.rewindStart
                        ? void startRewind()
                        : setPhoneApps(true)
                  }
                />
              ))}
              {(owner ? [groupStarter] : personalStarters).map((starter, index) => (
                <Row key={starter.title} title={starter.title} detail={starter.detail} icon={starter.icon}
                  end={<small className="row-detail">{String(setup.length + index + 1).padStart(2, "0")}</small>}
                  onClick={() => { if (!uiDisabled) offerDraft(starter.prompt); }} />
              ))}
              {scenarios.map(([title, subtitle], index) => (
                <Row
                  key={title}
                  title={title}
                  detail={subtitle}
                  end={<small className="row-detail">{String(setup.length + (owner ? 1 : personalStarters.length) + index + 1).padStart(2, "0")}</small>}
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
            {phoneApps && <MobileDownloadDialog onClose={() => setPhoneApps(false)} />}
          </ChatWelcome>
        )}
      </ConversationLayout>
    </VStack>
  );
}

/** localStorage, or nothing where the browser blocks it (docs/composer.md: the mode is a per-device convenience). */
function browserStorage(): Storage | undefined {
  try {
    return window.localStorage;
  } catch {
    return undefined;
  }
}
