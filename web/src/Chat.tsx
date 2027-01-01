import { useLatestCallback } from "./stable-values";
import { useCatchUpNotice, useMessageSync, useMessageSyncState } from "./message-sync-view";
import { t } from "./i18n/runtime";
import { ConversationCallButton } from "./ConversationCallButton";
import { conversationCallTarget } from "./conversation-call";
import { taskDraftSource, taskDraftKey } from "./task-draft";
import { appendHomeQuestion, chatDraftKey, draftDestination, editChatDraft, readChatDraft, reconcileDraftGadget, writeChatDraft, type ChatDraft } from "./chat-draft";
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
  type HistoryOpening,
} from "./ConversationHistory";
import { extensions } from "./extensions";
import { BranchHeader } from "./BranchHeader";
import { type SetStateAction, useCallback, useContext, useEffect, useLayoutEffect, useMemo, useRef, useState, useSyncExternalStore } from "react";
import { useLocation, useNavigate, useParams } from "react-router";
import { usePageWork } from "./page-activity";
import { usePageVisit } from "./page-visits";
import { useViewing } from "./presence";
import { mainChatOpeningCursor, sameSession, sessionCursor, sessionOf } from "./read-state-logic";
import { clearAcceptedDraft, settleChatWork, useChatCommandWork } from "./chat-command-work";
import { MessageComposer, MessageComposerInput } from "./MessageComposer";
import { ComposerNotices } from "./ComposerNotices";
import { connectionIndicator } from "./connection-indicator";
import { useSlowRequest } from "./use-slow-request";
import { ChatConnectionLine, ChatHeaderStatusText, showChatHeaderStatus } from "./ChatHeaderStatus";
import { Spinner } from "@astryxdesign/core/Spinner";
import { ArrowUp, AudioLines, Camera, ChevronRight, Keyboard, Mic, Plug, Plus, Square, UserPlus, Users, X, List, Waypoints } from "lucide-react";
import { List as ActionList, ListItem } from "@astryxdesign/core/List";
import { useConnectors } from "./connectors";
import { ConnectorLogo } from "./ConnectorLogo";
import { setupRows } from "./main-chat-opening";
import { MobileDownloadDialog } from "./MobileDownloadDialog";
import { useHoldToTalk, type HoldStart } from "./HoldToTalk";
import type { HomeAsk } from "./HomeDock";
import { VoiceHoldScreen } from "./VoiceHoldScreen";
import type { HeldRecording, HoldTarget } from "./voice-hold";
import { voiceRecordings } from "./voice-recordings";
import { VoiceNotReady, voiceUnsaved, withoutVoice } from "./voice-message";
import { commandBody, draftWithoutFile, pressedFilesLeft, voiceCommand, type PressedFiles } from "./voice-transport";
import { voiceWav } from "./voice-encode";
import { stopVoiceNote } from "./voice-notes";
import { canHoldWith, composerActionsBlocked, composerControl, holdCenter, readInputMode, saveInputMode, showsVoiceKeyHint, type InputMode } from "./composer-hold";
import { useQueryClient } from "@tanstack/react-query";
import { AttachmentMenu, AttachmentPanel, ComposerAttachment, useComposerCamera } from "./ComposerAttachments";
import { ComposerVideoStatus } from "./ChatVideo";
import { desktopComposerControls, desktopComposerQuery, focusComposerField } from "./desktop-composer";
import { macDesktop } from "./desktop-chrome";
import { voiceKeysBlockedByDialog } from "@nomoat/voice-input/react";
import {
  VStack,
  HStack,
  Button,
  ErrorNotice,
  GroupTabHeader,
  TopBar,
  RewindMark,
  Row,
  Dialog,
  DialogBody,
  DialogHeader,
} from "./ui";
import { liveChoice, livePath } from "./live-choice";
import { canAttachIn } from "./gadget-sharing";
import type { Gadget } from "./api/types";
import { useAccountRequests, useGadgets, useProfile, useSession } from "./session";
import {
  ConversationController,
  conversationController,
} from "./api/conversation";
import { outgoingStorage, type PendingCommand } from "./api/outbox";
import { chatDeliveryClient, chatOutgoingCommands } from "./api/chat-delivery";
import { OutgoingRecoveryNotice } from "./OutgoingMessages";
import { drainOutgoing, waitsForAuthorization, type OutgoingCommand } from "./api/outgoing-commands";
import { marksFailure } from "./outgoing-presentation";
import { clientContext } from "./api/client";
import type { GroupMessageReceipt, Receipt } from "./api/types";
import { ConversationFeed } from "./conversation-view";
import { attachmentPart, cancelChatUpload, pendingUpload, uploadChatAttachment, uploadSavedChatFiles, type Attachment } from "./attachments";
import { composerFiles } from "./composer-files";
import { cancelComposerVideo, isComposerVideo, needsVideoPreparation, prepareComposerVideo, videoRefusal } from "./composer-video";
import { maxFileBytes } from "./video-rules";
import { FloatingChatHeader } from "./WideNavigation";

const subscribeOnline = (changed: () => void) => {
  window.addEventListener("online", changed);
  window.addEventListener("offline", changed);
  return () => {
    window.removeEventListener("online", changed);
    window.removeEventListener("offline", changed);
  };
};
import { keepOutgoingUploads, releaseOutgoingUploads } from "./api/download-cache";
import { activeMembers, callAvailable } from "./family";
import { sceneId, sceneOfPicture } from "./circle-scenes";
import { CircleSceneDialog, CircleWelcome, useCircleTemplates } from "./CircleScenes";
import { GroupInviteButton, GroupInviteDialog } from "./GroupInvite";
import { GroupWorkNotice } from "./GroupWorkNotice";
import { HeaderSpeaking, PersonalHeaderFace, useHeaderSpeaking } from "./HeaderSpeaking";
import { phoneLayoutQuery, useMediaQuery, useSidebarControl } from "./AppSidebar";
import { OwnerSwitch, useActiveFamilyName, useActiveOwner, useFamily, useFamilyMembers, useFamilyShown, useOpenGroupWork, useOwnerSwitchShown, useSpaceLook, useSwitchSpace } from "./FamilyContext";
import { useFamilyJoin } from "./FamilyJoin";
import { keepOwnSpaceMessages } from "./spaces";
import { useDesktopRewind } from "./DesktopRewind";
import { IMPO_AGENT_NAME, sentMentions, type MemberMention } from "../../contracts/main-chat-mentions";
import { insertMention } from "./member-mentions";
import { ContextMenu } from "@astryxdesign/core/ContextMenu";
import { GroupAgentIntro, SummonMark, useGroupAsk } from "./GroupAsk";
import { groupDestination } from "./group-ask";
import { personalAgentName } from "./personal-agent";
import { splitQuotedDraft } from "./quoted-draft";
import { replyDraft } from "./reply-text";
import { ComposerKeyHint, useComposerVoiceKeys, useVoiceInput, VoiceInputNotice, VoiceRecoveryNotice } from "./VoiceInput";
import {
  useReadOnOpen,
  usePendingPosition,
  useReadState,
  useRefreshReadState,
} from "./read-state";
import type { Message } from "./api/types";
import { autoRead, readsOnItsOwn } from "./auto-read";
import { cancelAutoReadRetries, startReading, unlockAudio } from "./read-aloud";
import { ChatMentionChoices, mentionTargets, useChatMentions } from "./ChatMentions";
import { useDriveSkills } from "./drive-queries";
import { SkillCommandChoices, useSkillCommands } from "./SkillCommandChoices";
import { startsWithSkillCommand } from "./skill-commands";
import { driveFileIds, driveFilePart, readDriveFileReference, type DriveChatDraft } from "./drive-chat";
import { DriveChatFile } from "./DriveChatFile";
import { mainChatPreview } from "./main-chat-preview";
import { useSyncConnected } from "./sync";
import { StickerPanel, StickerPopover, StickerToggle } from "./Stickers";
import { stickerStore } from "./sticker-store";
import type { Sticker } from "./sticker-rules";
import { useUsageNote } from "./GroupUsage";
import { ForwardDialog, ForwardNotice, ForwardSelectionBar, ForwardSelectionHeader, keepForwardDraft, takeForwardDraft, useMessageForwarding, type ForwardDraft } from "./Forward";
import { clippedGroupMessage, FORWARD_MAX_COMPOSER_FILES } from "./forward-rules";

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
  const { api, restoring: restoringLogin } = useSession();
  const online = useSyncExternalStore(subscribeOnline, () => navigator.onLine, () => true);
  const holdSend = !!restoringLogin || !online;
  const { api: accountApi } = useAccountRequests();
  const isMainChat = !taskId && !newTask;
  const groupHeader = useContext(GroupTabHeader);
  const listVisible = useSidebarControl()?.columns === true;
  const phone = useMediaQuery(phoneLayoutQuery);
  const wideDesktop = useMediaQuery(desktopComposerQuery);
  const desktopComposer = macDesktop || wideDesktop;
  const profile = useProfile();
  const { spaces, keep, newCircle } = useActiveOwner();
  const keptGroup = api.owner ? spaces.families[api.owner.toLowerCase()] : undefined;
  const preview = isMainChat && mainChatPreview(profile.data, api.owner ? keptGroup ?? {} : undefined);
  const familyIM = preview && !!api.owner;
  const usageNote = useUsageNote();
  const usageNoteHost = useMemo(() => usageNote.note && { note: usageNote.note, dismiss: usageNote.dismiss },
    [usageNote.note, usageNote.dismiss]);
  const { group, locked } = useOpenGroupWork();
  const groupName = useActiveFamilyName()?.trim() || group?.name || keptGroup?.name || t("settings.group");
  const soloGroup = familyIM && locked;
  const stories = isMainChat && api.owner && !embedded && extensions.pages.find(page => page.to === "/stories");
  const chatBlocked = locked && !soloGroup;
  const ask = useGroupAsk();
  const personalMain = isMainChat && !api.owner;
  const connected = useSyncConnected();
  const name = personalAgentName();
  const switchShown = useOwnerSwitchShown();
  const desktop = useDesktop();
  // Opened from Conversations: the gadget list the app already loaded, without fetching it here.
  const gadgets = useGadgets();
  const location = useLocation();
  const navigate = useNavigate();
  const pageWork = usePageWork();
  const pageVisit = usePageVisit();
  const skills = useDriveSkills(pageVisit.active && !chatBlocked).data?.skills ?? [];
  const connectorList = useConnectors();
  const familyShown = useFamilyShown();
  const canCreateGroup = useFamily(personalMain && familyShown).data?.canCreate === true;
  const soloInviteGroup = api.owner && (group ?? { id: api.owner, name: keptGroup?.name ?? t("settings.group") });
  const [soloInvite, setSoloInvite] = useState(false);
  const [changingScene, setChangingScene] = useState(false);
  const look = useSpaceLook();
  const circleTemplates = useCircleTemplates(soloGroup);
  const circleScene = sceneOfPicture(look.kind === "family" ? look.picture : undefined, circleTemplates) ?? "blank";
  const join = useFamilyJoin();
  const recorder = window.impoDesktop;
  const { state: rewind } = useDesktopRewind();
  const rewindMicrophone = !!recorder && rewind?.status !== "idle" && rewind?.sources?.microphone === "on";
  const [phoneApps, setPhoneApps] = useState(false);
  const startRewind = () => {
    if (!recorder?.rewindStart) {
      setPhoneApps(true);
      return;
    }
    navigate(rewind && rewind.status !== "idle" ? "/rewind" : "/rewind/start");
  };
  const openingActions = {
    rewind: { icon: <RewindMark size={26} />, run: startRewind },
    connect: { icon: <Plug size={22} />, run: () => navigate("/connections") },
    create: { icon: <Users size={22} />, run: () => navigate("/settings?create=1#family") },
    join: { icon: <UserPlus size={22} />, run: () => join.start() },
  };
  const feedSource = newTask ? taskDraftSource(location.search) : undefined;
  const key = newTask ? taskDraftKey(feedSource) : taskId || "main";
  // Drafts and the outbox belong to the active owner (contracts/family.md, Active context).
  const draftKey = chatDraftKey(api.scope, key);
  const deliveryStorage = useMemo(outgoingStorage, []);
  const draftUnreadable = useRef(false);
  const [initialDraft] = useState(() => {
    let raw: string | null = null;
    try { raw = deliveryStorage.getItem(draftKey); } catch { draftUnreadable.current = true; }
    return { raw, draft: readChatDraft(raw) };
  });
  const savedDraft = useRef(initialDraft);
  const [storedDraft, setChatDraft] = useState(initialDraft.draft);
  const verifiedGadgets = preview ? gadgets.data?.gadgets : profile.data ? [] : undefined;
  const chatDraft = reconcileDraftGadget(storedDraft, verifiedGadgets);
  if (chatDraft !== storedDraft) setChatDraft(chatDraft);
  const latestDraft = useRef(chatDraft);
  latestDraft.current = chatDraft;
  const draft = chatDraft.text;
  const file = isMainChat ? chatDraft.file : undefined;
  const askOn = familyIM && (file ? chatDraft.fileAsk ?? ask.on : ask.on);
  const targetsAgent = () => file ? chatDraft.fileAsk ?? ask.targetsAgent() : ask.targetsAgent();
  const personalComposer = personalMain || !isMainChat;
  const agentStyle = askOn || personalComposer;
  const destination = draftDestination(chatDraft, !!verifiedGadgets, api.owner ? "family" : "personal");
  const draftTargetBlocked = destination.kind === "checking" || destination.kind === "missing";
  const gadgetNotice = chatDraft.gadget && draftTargetBlocked
    ? destination.kind === "checking"
      ? t("chatMentions.checkingGadget", { name: chatDraft.gadget.label })
      : t("chatMentions.gadgetUnavailable", { name: chatDraft.gadget.label })
    : undefined;
  const setDraft = useCallback((next: SetStateAction<string>) => {
    setChatDraft(current => editChatDraft(current, typeof next === "function" ? next(current.text) : next));
  }, []);
  const [offeredDraft, setOfferedDraft] = useState<string>();
  const historyPath = taskId
    ? `/tasks/${taskId}/conversation`
    : "/conversation";
  // A new task has no history yet; it must not attach to Main Chat's controller.
  const sync = useMessageSync();
  const controller = useMemo(() => {
    if (newTask) return new ConversationController(api, historyPath, () => {});
    const opened = conversationController(api, historyPath);
    opened.useMainChatSync(isMainChat ? sync : undefined);
    return opened;
  }, [api, historyPath, newTask, isMainChat, sync]);
  // Per-delta state goes to the list only; this page reads its summary (docs/web-rendering.md).
  const feed = useMemo(
    () =>
      new ConversationFeed(
        newTask ? { ...controller.state, loading: false } : controller.state,
      ),
    [controller, newTask],
  );
  const state = useSyncExternalStore(feed.subscribeSummary, feed.getSummary);
  // The gadget whose standing conversation this is, from the list the app already loaded.
  const gadget = taskId
    ? gadgets.data?.gadgets.find((value) => value.conversation?.taskId === taskId)
    : undefined;
  // A member of a shared gadget sends text and voice, not files (contracts/gadget-sharing.md).
  const attachable = !chatBlocked && canAttachIn(state.access, gadget);
  const sendApi = useMemo(() => chatDeliveryClient(accountApi, api.owner), [accountApi, api.owner]);
  const sendSignal = sendApi.controller.signal;
  const deliveries = useMemo(() => chatOutgoingCommands(accountApi, api.owner, key, deliveryStorage),
    [accountApi, api.owner, key, deliveryStorage]);
  const dispatchedHere = useRef<string>(undefined);
  const outgoing = useSyncExternalStore(deliveries.subscribe, deliveries.get);
  const nextSend = useSyncExternalStore(deliveries.subscribe, deliveries.next);
  const deliveryRecovery = useSyncExternalStore(deliveries.subscribe, deliveries.getRecovery);
  const storageRecovery = deliveryRecovery ?? (draftUnreadable.current ? t("chat.yourSavedDraftCouldnT") : undefined);
  const reloadSavedMessages = () => {
    deliveries.reload();
    if (draftUnreadable.current) {
      try {
        const saved = readChatDraft(deliveryStorage.getItem(draftKey));
        draftUnreadable.current = false;
        setChatDraft((current) => current.text || current.file ? current : saved);
      } catch { draftUnreadable.current = true; }
    }
  };
  useLayoutEffect(() => {
    const receipts = new Set(deliveries.get().filter((row) => row.delivery.phase === "accepted").map((row) => row.delivery.clientId));
    const report = () => {
      const rows = deliveries.get();
      controller.outgoing(rows);
      feed.set(newTask ? { ...controller.state, loading: false } : controller.state);
      if (newTask) return;
      for (const { command, delivery } of rows) {
        if (delivery.phase !== "accepted" || receipts.has(delivery.clientId)) continue;
        receipts.add(delivery.clientId);
        if (delivery.clientId === dispatchedHere.current) continue;
        if (command.receipt && "submissionId" in command.receipt)
          controller.resumeSubmission(command.receipt.submissionId);
        else void controller.refresh();
      }
    };
    report();
    return deliveries.subscribe(report);
  }, [controller, deliveries, feed, newTask]);
  useEffect(() => {
    const remember = () => {
      if (!isMainChat || api.controller.signal.aborted) return;
      const rows = deliveries.get();
      const { messages } = feed.get();
      keep((spaces) => keepOwnSpaceMessages(spaces, api.owner, rows, messages));
    };
    const observe = () => {
      remember();
      try { deliveries.observe(feed.get().messages); } catch (cause) { setError(cause); }
    };
    const stop = deliveries.subscribe(remember);
    observe();
    const detach = feed.subscribe(observe);
    return () => { stop(); detach(); };
  }, [deliveries, feed, isMainChat, api, keep]);
  const commands = useChatCommandWork(sendSignal);
  const busy = commands.busy;
  const [keepingFiles, setKeepingFiles] = useState(false);
  const keepingNow = useRef(false);
  const canCapture = () => !sendSignal.aborted && pageWork()();
  const [error, setError] = useState<unknown>();
  const filesKey = `${api.scope}:${key}`;
  const draftFiles = useSyncExternalStore(composerFiles.subscribe, () => composerFiles.get(filesKey));
  const setFiles = useCallback((next: SetStateAction<Attachment[]>) => composerFiles.set(filesKey, next), [filesKey]);
  const files = attachable ? draftFiles : [];
  const input = useRef<HTMLInputElement>(null);
  const photoInput = useRef<HTMLInputElement>(null);
  const [panelOpen, setPanelOpen] = useState(false);
  useEffect(() => {
    if (attachable) return;
    setFiles([]);
    setPanelOpen(false);
  }, [attachable]);
  const [stickersOpen, setStickersOpen] = useState(false);
  useMemo(() => stickerStore.connect(api), [api]);
  useEffect(() => setStickersOpen(false), [api]);
  const queryClient = useQueryClient();
  const [liveNotice, setLiveNotice] = useState<string>();
  const [livePicker, setLivePicker] = useState<Gadget[]>();
  // The Live tile reads the gadgets afresh: who is online changes from minute to minute.
  const startLive = async () => {
    if (locked) return;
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
      if (choice.kind === "start") navigate(livePath(choice.gadget, "chat"), { state: { liveReturnTo: location.pathname + location.search } });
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
  const [heldText, setHeldText] = useState<{ text: string; toAgent: boolean }>();
  const [phoneInputMode, setInputMode] = useState<InputMode>(() => splitQuotedDraft(draft).quote !== null ? "text" : readInputMode(browserStorage()));
  const inputMode: InputMode = desktopComposer ? "text" : phoneInputMode;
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
  const voice = useVoiceInput(api, voiceScope, { onInsert: insertVoice, onNotice: setHoldNotice });
  const { holdOpen } = voice;
  useEffect(() => {
    if (chatBlocked && (voice.state !== "idle" || voice.stage !== "idle")) voice.cancel();
  }, [chatBlocked, voice.state, voice.stage]);
  const unsavedVoice = useSyncExternalStore(voiceRecordings.subscribe, () => voiceRecordings.unsavedIn(api.scope));
  const composerArea = useRef<HTMLDivElement>(null);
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
      controller.attach(feed.set, readReply);
    }
    // Later changes arrive through the change stream (contracts/sync.md), not focus or network events.
    return () => {
      if (focusFrame.current !== undefined) cancelAnimationFrame(focusFrame.current);
      focusAfterMode.current = false;
      if (newTask) controller.close();
      else controller.detach();
    };
  }, [controller, feed, newTask, api, historyPath]);
  useEffect(() => {
    if (!newTask) void controller.refresh();
  }, [controller, newTask, debug]);
  // v1: no Call in a Family; it would write to the person's Personal Main Chat (contracts/family.md).
  const owner = api.owner;
  const readState = useReadState();
  const refreshReadState = useRefreshReadState();
  const sessionId = newTask ? undefined : state.conversationId;
  const syncSpaces = useMessageSyncState().spaces;
  const currentSpace = syncSpaces.find((space) => sameSession(space.conversationId, sessionId));
  const pendingPosition = usePendingPosition(sessionId);
  const readPosition = newTask
    ? undefined
    : mainChatOpeningCursor(currentSpace, readState.data, pendingPosition) ??
      state.keptReadSequence ?? sessionCursor(readState.data, sessionId);
  useViewing(
    sessionId ?? (isMainChat ? readState.data?.mainChat.conversationId ?? undefined : undefined),
    pageVisit.active && !newTask,
    state.loading,
  );
  const emptySession =
    !!sessionId && pageVisit.active && !state.loading && !state.hasMessages;
  const newestKnown = Math.max(
    state.newestFinished,
    sessionOf(readState.data?.sessions ?? [], sessionId)?.newestUnreadSeq ?? 0,
    currentSpace?.newestUnreadSequence ?? 0,
  );
  useReadOnOpen(sessionId, newestKnown > 0 ? newestKnown : emptySession ? 0 : undefined, pageVisit.active && !newTask);
  const newestFinished = isMainChat ? state.newestFinished : 0;
  const refreshedThrough = useRef(0);
  useEffect(() => {
    if (state.refreshingHistory || newestFinished <= refreshedThrough.current) return;
    refreshedThrough.current = newestFinished;
    if (connected === false) refreshReadState();
  }, [newestFinished, state.refreshingHistory, connected, refreshReadState]);
  function storeDraft(kept: ChatDraft) {
    if (draftUnreadable.current) return;
    try {
      if (kept.text || kept.file) deliveryStorage.setItem(draftKey, writeChatDraft(kept, crypto.randomUUID()));
      else deliveryStorage.removeItem(draftKey);
    } catch {}
  }
  useEffect(() => {
    if (draftUnreadable.current || savedDraft.current.draft === chatDraft) return;
    try {
      const raw = chatDraft.text || chatDraft.file ? writeChatDraft(chatDraft, crypto.randomUUID()) : null;
      if (raw) deliveryStorage.setItem(draftKey, raw);
      else deliveryStorage.removeItem(draftKey);
      savedDraft.current = { raw, draft: chatDraft };
    } catch {
      setError(
        new Error(
          t("chat.yourBrowserCannotSaveThis"),
        ),
      );
    }
  }, [chatDraft, draftKey]);
  useEffect(() => {
    const saved = savedDraft.current;
    if (!outgoing.length || !saved.raw || saved.draft !== latestDraft.current) return;
    try {
      if (deliveryStorage.getItem(draftKey) === null)
        setChatDraft((current) => current === saved.draft ? { text: "" } : current);
    } catch {}
  }, [outgoing, deliveryStorage, draftKey]);
  const consumedHomeQuestion = useRef<string>(undefined);
  useEffect(() => {
    const incoming = location.state as {
      draft?: string; fromSkills?: boolean; driveDraft?: DriveChatDraft; homeQuestion?: { scope: string; text: string };
      forwardDraft?: string; homeAsk?: HomeAsk;
    } | null;
    const homeQuestion = incoming?.homeQuestion;
    const homeAsk = incoming?.homeAsk;
    const fromFile = incoming?.driveDraft;
    const reference = fromFile?.scope === api.scope ? readDriveFileReference(fromFile.file) : undefined;
    if (isMainChat && homeAsk) {
      if (homeAsk.scope === api.scope && consumedHomeQuestion.current !== location.key) {
        consumedHomeQuestion.current = location.key;
        if (homeAsk.text) insertVoice(homeAsk.text);
        else if (homeAsk.type) focusDraft();
      }
      navigate(location.pathname + location.search, { replace: true, state: null });
    } else if (isMainChat && homeQuestion) {
      if (api.owner && !chatBlocked && homeQuestion.scope === api.scope && consumedHomeQuestion.current !== location.key) {
        consumedHomeQuestion.current = location.key;
        setChatDraft((current) => appendHomeQuestion(current, homeQuestion.text));
        if (familyIM) setAskMode(true);
        focusDraft();
      }
      navigate(location.pathname + location.search, { replace: true, state: null });
    } else if (isMainChat && fromFile && reference && !chatBlocked) {
      setChatDraft((current) => ({
        text: fromFile.quote ? replyDraft(fromFile.quote, splitQuotedDraft(current.text).body) : current.text,
        file: reference,
        fileAsk: fromFile.toAgent,
        ...(current.members ? { members: current.members } : {}),
      }));
      if (familyIM) setAskMode(fromFile.toAgent);
      focusDraft();
      navigate(location.pathname + location.search, { replace: true, state: null });
    } else if (isMainChat && !api.owner && incoming?.forwardDraft) {
      const forwarded = takeForwardDraft(incoming.forwardDraft);
      if (forwarded) applyForwardDraft(forwarded);
      navigate(location.pathname + location.search, { replace: true, state: null });
    } else if (incoming?.draft && !chatBlocked) {
      offerDraft(incoming.draft);
      navigate(location.pathname + location.search, { replace: true, state: null });
    }
  }, [location.key, chatBlocked]);
  const groupWorkHeld = !!api.owner && Object.hasOwn(spaces.recoveryGroups ?? {}, api.owner.toLowerCase());
  const gate = { holdSend, groupWorkHeld, recovering: !!storageRecovery, chatBlocked } as const;
  const sendGate = useRef(gate);
  sendGate.current = gate;
  function sendable() {
    const current = sendGate.current;
    const row = current.holdSend ? undefined : deliveries.next();
    return row && waitsForAuthorization(row) && (current.groupWorkHeld || current.recovering) ? undefined : row;
  }
  function admitted(command: PendingCommand, receipt: Receipt | GroupMessageReceipt, currentPage: () => boolean) {
    if (newTask && "taskId" in receipt && receipt.taskId) {
      void queryClient.invalidateQueries({ queryKey: ["/tasks"] });
      const accepted = deliveries.get().find((row) => row.delivery.clientId === command.body.clientMessageId);
      if (accepted) chatOutgoingCommands(accountApi, api.owner, receipt.taskId, deliveryStorage).adopt(accepted);
      if (api.controller.signal.aborted) return;
      conversationController(api, `/tasks/${receipt.taskId}/conversation`).admitted(receipt);
      if (currentPage()) navigate(`/tasks/${receipt.taskId}`);
      return;
    }
    if (api.controller.signal.aborted) return;
    if ("submissionId" in receipt) {
      controller.admitted(receipt);
      if (isMainChat) usageNote.admitted(command.body, receipt);
    } else {
      const attachmentIds = Array.isArray(command.body.attachmentIds)
        ? command.body.attachmentIds
        : [];
      const parts = withoutVoice(command.parts);
      const text = receipt.text || (!parts.length && attachmentIds.length ? t("chat.attachedFiles") : "");
      controller.acceptedGroupMessage(
        { ...receipt, text },
        command.createdAt,
        parts,
        typeof command.body.sticker === "string" ? command.body.sticker : undefined,
        String(command.body.clientMessageId),
      );
    }
  }
  function drain(): boolean {
    if (!sendable()) return false;
    const currentPage = pageWork();
    return commands.start(() => drainOutgoing(deliveries, sendable, async ({ command, delivery: { clientId } }) => {
      sendSignal.throwIfAborted();
      if (sendGate.current.chatBlocked) return deliveries.setAside(clientId, "not_permitted");
      dispatchedHere.current = clientId;
      const { departures } = deliveries;
      try {
        admitted(command, await deliveries.dispatch(clientId, async (frozen) => {
          if (frozen.pendingUploads?.length) await uploadSavedChatFiles(sendApi, frozen.pendingUploads);
          const body = await commandBody(deliveries, frozen, sendSignal);
          if (frozen.voice && deliveries.departures !== departures) throw new VoiceNotReady(t("outgoingMessages.notSent"));
          return sendApi.mutate<Receipt | GroupMessageReceipt>(frozen.path, body);
        }), currentPage);
      } catch (e) {
        sendSignal.throwIfAborted();
        if (!api.controller.signal.aborted && !marksFailure(deliveries.get(), clientId)) setError(e);
      }
    }), () => {}, () => {});
  }
  function sent(fromRow = false) {
    // Sending ends Auto read's pending retries, and inside the tap or key press it lets the reply play later.
    cancelAutoReadRetries();
    unlockAudio();
    pageVisit.reveal();
    if (!fromRow) setError(undefined);
    drain();
  }
  function retryOutgoing(row: OutgoingCommand) {
    try {
      if (deliveries.retry(row.delivery.clientId)) sent(true);
    } catch (error) { setError(error); }
  }
  useEffect(() => {
    if (nextSend && !busy && pageVisit.active) drain();
  }, [nextSend, groupWorkHeld, holdSend, busy, pageVisit.active, chatBlocked, storageRecovery]);
  const uiDisabled = chatBlocked || composerActionsBlocked({
    keepingFiles, recovering: !!storageRecovery, recording, voiceBusy,
  });
  const sendUIAction = useCallback(
    (text: string): boolean => {
      if (
        uiDisabled ||
        !canCapture() ||
        newTask
      )
        return false;
      const command: PendingCommand = {
        path: familyIM ? "/family/main-chat/agent" : taskId ? `/tasks/${taskId}/messages` : "/conversation/messages",
        body: {
          clientMessageId: crypto.randomUUID(),
          ...(!newTask ? { steer: true } : {}),
          text,
          ...(familyIM ? { addressedTo: "agent" } : {}),
          clientContext: clientContext(),
          ...(!taskId && desktop?.deviceId
            ? { deviceId: desktop.deviceId }
            : {}),
        },
        createdAt: new Date().toISOString(),
        preserveComposer: true,
        ...(holdSend ? { awaitingAuthorization: true } : {}),
      };
      try {
        deliveries.capture(command);
        sent();
        return true;
      } catch (e) {
        setError(e);
        return false;
      }
    },
    [uiDisabled, api, newTask, taskId, familyIM, deliveries, controller, desktop?.deviceId, commands.start, holdSend],
  );
  function send(once = false) {
    if (submit(draft, once || targetsAgent())) composerInput.current?.focus({ preventScroll: true });
  }
  function submit(text: string, toAgent: boolean): boolean {
    if (
      !canCapture() ||
      keepingNow.current ||
      uiDisabled ||
      draftTargetBlocked ||
      files.some((f) => f.status === "failed" || f.status === "preparing") ||
      (!text.trim() && !files.length)
    )
      return false;
    if (text.length > 32768) {
      setError(new Error(t("chat.messageLength", { limit: 32768 })));
      return false;
    }
    const gadgetTarget = destination.kind === "gadget" ? destination.target : undefined;
    if (gadgetTarget && text !== draft) return false;
    const groupRoute = familyIM
      ? groupDestination(toAgent || startsWithSkillCommand(text, skills), text, !!gadgetTarget)
      : undefined;
    const groupMessage = groupRoute === "members";
    if (groupMessage) {
      const limit = clippedGroupMessage(text).length;
      if (limit < text.length) {
        setError(new Error(t("chat.messageLength", { limit })));
        return false;
      }
    }
    const reference = file ? driveFileIds(file) : undefined;
    const mentioned = familyIM ? sentMentions(text, chatDraft.members ?? []) : [];
    const command: PendingCommand = {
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
        ...(groupMessage ? (reference ? { driveFile: reference } : {}) :
          { clientContext: { ...clientContext(), ...(reference ? { file: reference } : {}) } }),
        ...(groupRoute === "agent" ? { addressedTo: "agent" } : {}),
        ...(gadgetTarget ? { gadgetTarget } : {}),
        ...(!groupMessage && !taskId && !newTask && desktop?.deviceId
          ? { deviceId: desktop.deviceId }
          : {}),
        ...(files.length ? { attachmentIds: files.map((f) => f.id) } : {}),
        ...(mentioned.length ? { mentions: mentioned } : {}),
      },
      createdAt: new Date().toISOString(),
      parts: [...files.map(attachmentPart), ...(file ? [driveFilePart(file)] : [])],
      ...(holdSend ? { awaitingAuthorization: true } : {}),
    };
    const inFlight = files.filter((file) => file.status === "uploading");
    const capturedIds = new Set(files.map((file) => file.id));
    const saved = savedDraft.current;
    const consume = () => {
      deliveries.capture(command, () => {
        if (saved.raw && saved.draft === chatDraft && latestDraft.current === chatDraft)
          clearAcceptedDraft(deliveryStorage, draftKey, saved.raw);
      });
      if (api.controller.signal.aborted) return;
      setChatDraft((current) => current === chatDraft ? { text: "" } : current);
      setFiles((current) => current.filter((file) => !capturedIds.has(file.id)));
      mentions.close();
      if (familyIM) ask.sent();
    };
    try {
      if (inFlight.length) {
        command.pendingUploads = inFlight.map(pendingUpload);
        keepingNow.current = true;
        setKeepingFiles(true);
        void settleChatWork(sendSignal, async () => {
          try { await keepOutgoingUploads(api.scope, deliveries.outbox.key, String(command.body.clientMessageId), inFlight, sendSignal); }
          catch (error) {
            sendSignal.throwIfAborted();
            throw new Error(t("chat.couldNotSaveAttachments"), { cause: error });
          }
          try { consume(); }
          catch (error) {
            void releaseOutgoingUploads(api.scope, inFlight).catch(() => {});
            throw error;
          }
        }, () => drain(), setError, () => {
          keepingNow.current = false;
          setKeepingFiles(false);
        });
        sent();
        return true;
      }
      consume();
      sent();
      return true;
    } catch (e) {
      setError(e);
      return false;
    }
  }
  function sendWithoutFile(row: ReturnType<typeof deliveries.get>[number]) {
    if (!canCapture() || chatBlocked || recording || voiceBusy) return;
    try {
      if (deliveries.replaceFileRefusal(row.delivery.clientId, crypto.randomUUID(), new Date().toISOString(), holdSend)) sent(true);
    } catch (error) { setError(error); }
  }
  function sendSticker(sticker: Sticker): boolean {
    if (
      !familyIM ||
      !canCapture() ||
      uiDisabled
    )
      return false;
    const command: PendingCommand = {
      path: "/family/main-chat/messages",
      body: { clientMessageId: crypto.randomUUID(), sticker: sticker.id },
      createdAt: new Date().toISOString(),
      preserveComposer: true,
      stickerEmoji: sticker.emoji,
      ...(holdSend ? { awaitingAuthorization: true } : {}),
    };
    try {
      deliveries.capture(command);
      stickerStore.sent(sticker.id, api.account);
      sent();
      return true;
    } catch (e) {
      setError(e);
      return false;
    }
  }
  function saveVoice(held: HeldRecording, pressed: PressedFiles, sends: boolean) {
    if (sendSignal.aborted) {
      held.forgetWords?.();
      return;
    }
    const { current } = latestDraft;
    const taken = pressedFilesLeft(pressed, composerFiles.get(filesKey), current);
    const id = crypto.randomUUID();
    const sound = voiceWav(held.samples);
    voiceRecordings.hold(api.scope, id, sound, held.forgetWords);
    const row = deliveries.keepVoice(voiceCommand({
      clip: { id, size: sound.size }, durationMs: held.durationMs, text: held.text, ...taken,
      createdAt: new Date().toISOString(), awaitingAuthorization: sendGate.current.holdSend,
    }), sends, () => {
      const ids = new Set(taken.files.map(({ id }) => id));
      if (ids.size) setFiles((files) => files.filter(({ id }) => !ids.has(id)));
      if (!taken.file) return;
      setChatDraft((draft) => draftWithoutFile(draft, taken.file));
      storeDraft(draftWithoutFile(current, taken.file));
    });
    if (row.delivery.failureCode !== voiceUnsaved) void voiceRecordings.save(id, {
      outboxKey: deliveries.outbox.key, clientId: row.delivery.clientId, signal: sendSignal,
    });
    if (row.delivery.phase === "preparing") sent();
  }
  function toggleStickers() {
    if (stickersOpen) {
      setStickersOpen(false);
      if (inputMode === "text") composerInput.current?.focus();
    } else {
      setPanelOpen(false);
      composerInput.current?.blur();
      setStickersOpen(true);
    }
  }
  function closeComposerPanels(byTouch = false) {
    setStickersOpen(false);
    setPanelOpen(false);
    mentions.close();
    skillCommands.close();
    if (byTouch || (typeof matchMedia === "function" && matchMedia("(pointer: coarse)").matches)) composerInput.current?.blur();
  }
  async function upload(file: Attachment) {
    if (!pageWork()() || api.controller.signal.aborted) return;
    await settleChatWork(api.controller.signal, () => uploadChatAttachment(sendApi, file), (preview) => {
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
  async function prepare(file: Attachment) {
    if (!pageWork()() || api.controller.signal.aborted) return;
    await settleChatWork(api.controller.signal, () => prepareComposerVideo(file, (progress) => setFiles((v) =>
      v.map((f) => (f.id === file.id && f.status === "preparing" ? { ...f, progress } : f)))), (ready) => {
      let kept = false;
      setFiles((v) => v.map((f) => {
        if (f.id !== file.id || f.status !== "preparing") return f;
        kept = true;
        return ready;
      }));
      if (kept) void upload(ready);
    }, (e) => {
      if (e instanceof DOMException && e.name === "AbortError") return;
      setFiles((v) => v.map((f) => (f.id === file.id
        ? { ...f, status: "failed", error: (e as Error).message, refused: !!videoRefusal(e) } : f)));
    });
  }
  useEffect(() => {
    for (const file of composerFiles.get(filesKey)) {
      if (file.status === "uploading") void upload(file);
      else if (file.status === "preparing") void prepare(file);
    }
  }, [filesKey]);
  function addFiles(incoming: File[]) {
    if (!canCapture() || keepingFiles || !attachable) return;
    const room = Math.max(0, 8 - files.length);
    const left = incoming.length - room;
    if (left > 0) setError(new Error(room ? t("chat.filesNotAdded", { count: left }) : t("chat.attachEightFilesPerMessage")));
    if (!room) return;
    const selected = incoming.slice(0, room);
    const valid = selected.filter((file) => file.size > 0 && (file.size <= maxFileBytes || isComposerVideo(file)));
    if (valid.length !== selected.length) setError(new Error(t("attachments.eachFileMustBeBetween")));
    const additions: Attachment[] = valid.map((file) => ({
      id: crypto.randomUUID(),
      file,
      previewId: crypto.randomUUID(),
      status: isComposerVideo(file) ? "preparing" : "uploading",
    }));
    setFiles((v) => [...v, ...additions]);
    additions.forEach((f) => void (f.status === "preparing" ? prepare(f) : upload(f)));
  }
  const camera = useComposerCamera((file) => addFiles([file]));
  function openCamera() {
    composerInput.current?.blur();
    setPanelOpen(false);
    setStickersOpen(false);
    camera.start();
  }
  const attachDisabled = keepingFiles || recording || voiceBusy;
  const hasText = !!draft.trim();
  const quoted = splitQuotedDraft(draft);
  const hasVoiceText = file ? !!quoted.body.trim() : hasText;
  const hasDraft = hasText || files.length > 0;
  const preparingVideo = files.some((f) => f.status === "preparing");
  const uploading = preparingVideo || files.some((f) => f.status === "uploading");
  const uploadFailed = files.some((f) => f.status === "failed");
  const filesNotReady = uploading || uploadFailed;
  const showsSend = composerControl({ mode: inputMode, hasText, files: files.length }) === "send";
  const showsHoldBar = inputMode === "voice" && !quoted.body;
  const canHold = !chatBlocked && !rewindMicrophone && canHoldWith({ hasText: hasVoiceText, uploading: filesNotReady }) &&
    !uiDisabled && voice.state === "idle" && !holdOpen;
  function holdTarget(start: HoldStart): HoldTarget {
    const spoken = start.fromBar || inputMode === "voice";
    const toAgent = familyIM && targetsAgent();
    const pressed = { files, file };
    return {
      voice: spoken && familyIM && !toAgent && destination.kind === "default" && quoted.quote === null,
      inserts: !spoken,
      sendVoice: (held) => saveVoice(held, pressed, true),
      keepVoice: (held) => saveVoice(held, pressed, false),
      sendText: (text) => setHeldText({ text, toAgent }),
      place: insertVoice,
      leaveWords(text) {
        insertVoice(text);
        if (api.controller.signal.aborted) return;
        const { current } = latestDraft;
        storeDraft(editChatDraft(current, current.text + (current.text ? "\n" : "") + text));
      },
    };
  }
  const hold = useHoldToTalk({
    mode: inputMode,
    canHold,
    fieldHold: !desktopComposer,
    onBegin(start) {
      if (chatBlocked || rewindMicrophone) {
        hold.end();
        return;
      }
      setHoldNotice(undefined);
      setPanelOpen(false);
      composerInput.current?.blur();
      const target = holdTarget(start);
      if (!voice.start(target, start.x === undefined ? undefined : holdCenter(start.x, window.innerWidth))) hold.end();
    },
    onZone: (zone) => voice.hold.move(zone),
    onRelease(zone) {
      voice.hold.release(zone);
      unlockAudio();
    },
    onInterrupt: () => voice.hold.interrupt(),
  });
  useEffect(() => {
    if (voice.stage !== "holding") hold.end();
  }, [voice.stage]);
  const { touchArea } = hold;
  const holdArea = useCallback((element: HTMLDivElement | null) => {
    composerArea.current = element;
    const release = touchArea(element);
    return () => {
      composerArea.current = null;
      release?.();
    };
  }, [touchArea]);
  useEffect(() => {
    if (rewindMicrophone && !chatBlocked) voice.hold.interrupt();
  }, [rewindMicrophone]);
  useEffect(() => {
    if (!heldText || voice.state !== "idle" || holdOpen) return;
    const { text, toAgent } = heldText;
    setHeldText(undefined);
    if (!submit(file ? quoted.prefix + text : text, toAgent)) insertVoice(text);
    else if (desktopComposer) composerInput.current?.focus({ preventScroll: true });
  });
  function focusDraftEnd() {
    const input = composerInput.current;
    if (!input) return;
    input.focus({ preventScroll: true });
    input.setSelectionRange(input.value.length, input.value.length);
  }
  const focusField = (returning: boolean) =>
    focusComposerField(composerInput.current, composerArea.current, voiceKeysBlockedByDialog(composerArea.current), returning);
  const returnFocus = () => requestAnimationFrame(() => { if (desktopComposer) focusField(true); });
  useEffect(() => {
    if (!desktopComposer || !pageVisit.active || isMainChat) return;
    const frame = requestAnimationFrame(() => focusField(false));
    return () => cancelAnimationFrame(frame);
  }, [desktopComposer, isMainChat, pageVisit.active, pageVisit.generation, draftKey]);
  useLayoutEffect(() => {
    if (!focusAfterMode.current || inputMode !== "text") return;
    focusAfterMode.current = false;
    focusDraftEnd();
  }, [draft, inputMode, insertedVoice]);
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
      setChatDraft({ text: prompt });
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
    mentions.close();
    skillCommands.close();
    focusAfterMode.current = mode === "text";
    if (mode === "voice") composerInput.current?.blur();
    setInputMode(mode);
  };
  const voiceKeys = useComposerVoiceKeys({
    enabled: canHold || hold.holding,
    slashEnabled: !uiDisabled && !hold.holding && !holdOpen,
    scope: composerArea,
    press: hold.keys.press,
    release: hold.keys.release,
    interrupt: hold.keys.interrupt,
    focus: () => {
      if (inputMode === "voice") {
        switchMode("text");
        return true;
      }
      const field = composerInput.current;
      if (!field || field.disabled || field.readOnly || field.getClientRects().length === 0) return false;
      focusDraftEnd();
      return document.activeElement === field;
    },
  });
  const keyHint = showsVoiceKeyHint({
    keyboard: voiceKeys.keyboard,
    focusFree: voiceKeys.focusFree,
    dialogFree: voiceKeys.dialogFree,
    canHold,
    empty: draft === "",
    idle: voice.state === "idle" && !holdOpen && !hold.holding,
  });
  const askToggleLabel = t("groupAsk.ask");
  const holdLabel = recording || hold.holding ? t("chat.listening")
    : uploadFailed ? t("composerAttachments.uploadFailed") : preparingVideo ? t("video.preparing") : uploading ? t("chat.uploading")
    : agentStyle ? t("chat.holdAskName") : t("chat.holdTalk");
  const groupMembers = useFamilyMembers(familyIM).data?.members;
  const mentionPeople = familyIM ? activeMembers(groupMembers ?? []).flatMap((member) =>
    member.person && !member.person.self ? [member.person] : []) : [];
  const mentionChoices = preview ? mentionTargets(IMPO_AGENT_NAME, gadgets.data?.gadgets ?? [], familyIM, mentionPeople) : [];
  const mentions = useChatMentions(composerInput, quoted.body, (body, gadget, member) => {
    setChatDraft(current => editChatDraft(current, quoted.prefix + body, gadget, member));
  }, mentionChoices, familyIM ? () => setAskMode(true) : undefined);
  const mentionMember = (person: MemberMention) => {
    setChatDraft((current) => {
      const parts = splitQuotedDraft(current.text);
      return editChatDraft(current, parts.prefix + insertMention(parts.body, person.name), current.gadget, person);
    });
    mentions.close();
    focusAfterMode.current = true;
    setInputMode("text");
  };
  const mentionInDraft = useLatestCallback(mentionMember);
  const historyGroup = useMemo(() => familyIM
    ? { name: groupName, canAsk: !locked, mention: locked ? undefined : mentionInDraft } : undefined,
  [familyIM, groupName, locked, mentionInDraft]);
  const retryRow = useLatestCallback(retryOutgoing);
  const sendRowWithoutFile = useLatestCallback(sendWithoutFile);
  const canRetryRow = useCallback(() => !holdSend && !chatBlocked, [holdSend, chatBlocked]);
  const dismissRow = useCallback((row: OutgoingCommand) => {
    stopVoiceNote(row.delivery.clientId);
    deliveries.dismiss(row.delivery.clientId);
    void controller.refresh();
  }, [deliveries, controller]);
  const skillCommands = useSkillCommands(composerInput, draft, skills, setDraft,
    pageVisit.active && !showsHoldBar && quoted.quote === null && !uiDisabled);
  const { close: closeMentions } = mentions;
  const setAsk = ask.set;
  const setAskMode = useCallback((on: boolean) => {
    setAsk(on);
    setChatDraft((current) => current.file ? { ...current, fileAsk: on } : current);
    if (on) setStickersOpen(false);
    closeMentions();
  }, [setAsk, closeMentions]);
  const askImpo = useLatestCallback((text: string) => {
    if (!familyIM || !sendUIAction(text)) return false;
    setAskMode(true);
    return true;
  });
  const quoteReply = useCallback((text: string, toAgent = false) => {
    setChatDraft(current => editChatDraft(current, replyDraft(text, current.text), toAgent ? null : current.gadget));
    if (familyIM) setAskMode(toAgent);
    if (toAgent || inputMode === "voice") {
      focusAfterMode.current = true;
      setInputMode("text");
    } else composerInput.current?.focus();
  }, [familyIM, setAskMode, inputMode]);
  const switchSpace = useSwitchSpace();
  const applyForwardDraft = (forwarded: ForwardDraft) => {
    if (forwarded.quote)
      setChatDraft((current) => editChatDraft(current, replyDraft(forwarded.quote, splitQuotedDraft(current.text).body)));
    const current = composerFiles.get(filesKey);
    const room = Math.max(0, FORWARD_MAX_COMPOSER_FILES - current.length);
    setFiles([...current, ...forwarded.attachments.slice(0, room)]);
    const dropped = forwarded.dropped + Math.max(0, forwarded.attachments.length - room);
    if (dropped) setError(new Error(t("forward.onlyFirstEight")));
    focusDraft();
  };
  const forwarding = useMessageForwarding({
    account: accountApi,
    source: api.owner,
    me: profile.data?.displayName?.trim() || t("settings.you"),
    openPersonal: (forwarded) => {
      if (!api.owner) return applyForwardDraft(forwarded);
      const id = keepForwardDraft(forwarded);
      switchSpace(undefined, () => navigate("/", { state: { forwardDraft: id } }));
    },
    sentHere: () => void controller.refresh(),
    openDestination: (owner) => switchSpace(owner, () => navigate("/")),
  });
  const forwardSelecting = forwarding.selecting;
  const cancelForwarding = forwarding.cancel;
  useEffect(() => {
    if (!pageVisit.active) cancelForwarding();
  }, [pageVisit.active, cancelForwarding]);
  useEffect(() => {
    if (!forwardSelecting) return;
    closeComposerPanels();
    const onKey = (event: KeyboardEvent) => {
      if (event.key !== "Escape" || event.defaultPrevented) return;
      const covered = Array.from(document.querySelectorAll('[aria-modal="true"], dialog[open], [role="menu"]'))
        .some((element) => element.checkVisibility());
      if (!covered) cancelForwarding();
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [forwardSelecting, cancelForwarding]);
  const sendDisabled = uiDisabled || draftTargetBlocked || uploadFailed || preparingVideo || !hasDraft;
  const recipient = !isMainChat ? undefined : owner ? t("chat.recipientGroup", { group: groupName })
    : chatDraft.gadget ? t("chat.recipientGadget", { gadget: chatDraft.gadget.label })
    : t("chat.recipientPrivate", { agent: name });
  const sendLabel = recipient ? `${t("chat.sendMessage")} · ${recipient}` : t("chat.sendMessage");
  const sendButton = (
    <Button
      className="composer-send"
      label={sendLabel}
      tooltip={sendLabel}
      isIconOnly
      icon={<ArrowUp className="composer-icon" strokeWidth={2.5} />}
      variant="composer-send"
      isLoading={keepingFiles}
      isDisabled={sendDisabled}
      onClick={() => send()}
    />
  );
  const working = state.working;
  const showStop = working && !draft.trim() && !files.length;
  const sendControl = familyIM && !askOn ? (
    <ContextMenu
      label={sendLabel}
      isDisabled={sendDisabled}
      items={[{ label: t("groupAsk.askOnce"), onClick: () => send(true) }]}
      onKeyDown={(event) => {
        if (sendDisabled || (event.key !== "ContextMenu" && !(event.shiftKey && event.key === "F10"))) return;
        event.preventDefault();
        const button = event.currentTarget.getBoundingClientRect();
        event.currentTarget.dispatchEvent(new MouseEvent("contextmenu", {
          bubbles: true, cancelable: true, clientX: button.left, clientY: button.top,
        }));
      }}
    >
      {sendButton}
    </ContextMenu>
  ) : sendButton;
  const stopButton = (
    <Button
      className="composer-stop"
      label={t("chat.stopReply")}
      tooltip={t("chat.stopReply")}
      isIconOnly
      icon={<Square className="composer-icon" strokeWidth={1.5} />}
      variant="composer-voice"
      onClick={() => controller.cancel().catch(setError)}
    />
  );
  const cancelMicrophone = (
    <Button
      label={t("chat.cancelMicrophoneRequest")}
      tooltip={t("chat.cancelMicrophoneRequest")}
      icon={<X className="composer-icon" />}
      isIconOnly
      variant="composer-voice"
      onClick={voice.cancel}
    />
  );
  const desktopControls = desktopComposer
    ? desktopComposerControls({ hasText, files: files.length, working, microphoneStarting: voiceStarting, holding: hold.holding })
    : [];
  const micTip = uploading || uploadFailed ? holdLabel : t("chat.micHint");
  const deviceRecoveries = useDeviceRecoveries({
    enabled: !locked && !newTask && !taskId,
    onContinue: (submissionId) => controller.resumeSubmission(submissionId),
    onEnded: () => void controller.refresh(),
  });
  const title = newTask
    ? t("chat.newTask")
    : taskId
      ? state.title || t("gadgets.task")
      : familyIM ? t("chat.groupChat") : name;
  const hasHistory = state.hasMessages || outgoing.length > 0;
  const newBoosted = !hasHistory && newCircle?.boosted === true;
  const circleOpening = useMemo<HistoryOpening | undefined>(() => soloGroup ? {
    whole: <CircleWelcome key={sceneId(circleScene)} scene={circleScene} feed={feed} boosted={newBoosted} ask={askImpo}
      change={() => setChangingScene(true)} invite={() => setSoloInvite(true)} />,
    partial: <HStack className="chat-content-width" padding={3}>
      <Button label={t("groupInvite.invitePeople")} icon={<UserPlus />} variant="secondary"
        onClick={() => setSoloInvite(true)} data-testid="family-invite" />
    </HStack>,
  } : undefined, [soloGroup, circleScene, feed, newBoosted, askImpo]);
  const { phase } = useMessageSyncState();
  const listOffline = !!restoringLogin || phase === "offline";
  const offline = listOffline || state.syncStatus === "offline" || state.connection === "offline";
  const receiving = useCatchUpNotice(isMainChat && pageVisit.active && !listVisible && !chatBlocked && !offline);
  const hasVisibleHistory = outgoing.length > 0 || (state.hasMessages && !state.restoring);
  const reconnecting = !!state.connection || (familyIM && connected === false);
  const slowReconnect = useSlowRequest(pageVisit.active && reconnecting && !offline && !receiving ? draftKey : undefined);
  const indicator = slowReconnect ? { slot: "pill", status: "reconnecting" } as const
    : connectionIndicator({ listVisible: listVisible && (!offline || listOffline), main: isMainChat, history: hasVisibleHistory,
        disconnected: offline, receiving, reconnecting });
  const headerSpeaking = useHeaderSpeaking() && pageVisit.active;
  const reloadChat = useCallback(() => void controller.reconnect(), [controller]);
  const connectionPill = indicator?.slot === "pill" ? <ChatConnectionLine status={indicator.status} reload={reloadChat} slow={slowReconnect} /> : undefined;
  const headerStatus = indicator?.slot === "header" ? indicator.status : undefined;
  const subtitleStatus = headerStatus && isMainChat && groupHeader && pageVisit.active ? headerStatus : undefined;
  useEffect(() => subtitleStatus ? showChatHeaderStatus({ status: subtitleStatus, reload: reloadChat }) : undefined,
    [subtitleStatus, reloadChat]);
  const firstLoad = !hasVisibleHistory && !offline && (state.loading || state.recoveringEmpty) && !indicator;
  const noTopBar = phone || (isMainChat && groupHeader);
  return (
    <VStack
      className="chat-page"
      gap={0}
      data-conversation={taskId || newTask ? "task" : "main"}
      onDragOver={desktopComposer ? (event) => {
        if (event.defaultPrevented || !event.dataTransfer.types.includes("Files")) return;
        event.preventDefault();
        event.dataTransfer.dropEffect = attachable && !chatBlocked && !attachDisabled ? "copy" : "none";
      } : undefined}
      onDrop={desktopComposer ? (event) => {
        if (event.defaultPrevented || !event.dataTransfer.types.includes("Files")) return;
        event.preventDefault();
        if (attachable && !chatBlocked && !attachDisabled && event.dataTransfer.files.length)
          addFiles(Array.from(event.dataTransfer.files));
      } : undefined}
    >
      {!embedded && isMainChat && groupHeader && !forwardSelecting && <FloatingChatHeader working={working} />}
      {!embedded && !(isMainChat && groupHeader) && !forwardSelecting && (
        <TopBar
          title={
            <>
              {isMainChat && !familyIM && (headerSpeaking
                ? <PersonalHeaderFace><AgentMark /></PersonalHeaderFace>
                : <AgentMark />)}
              <h1 title={title}>{title}</h1>
            </>
          }
          // The switch is the centre of Main Chat's top bar, where the agent's picture is.
          control={isMainChat && switchShown ? <OwnerSwitch /> : undefined}
          trailing={
            <>
              {taskId && <Button label={t("app.tasks")} href="/app/tasks" icon={<List />} isIconOnly variant="ghost" />}
              {pageVisit.active && !isMainChat && <HeaderSpeaking />}
              {pageVisit.active && isMainChat && familyIM && !phone && <HeaderSpeaking />}
              {!isMainChat && <ConversationCallButton target={conversationCallTarget({ taskId, name: title, family: !callAvailable(owner) })} />}
            </>
          }
        />
      )}
      {headerStatus && !(isMainChat && groupHeader) && <HStack className="chat-header-status" data-phone={noTopBar || undefined} hAlign="center">
        <HStack className="connection-status" gap={2} vAlign="center"><ChatHeaderStatusText status={headerStatus} reload={reloadChat} /></HStack>
      </HStack>}
      {firstLoad && <HStack className="chat-header-status" data-phone={noTopBar || undefined} hAlign="center">
        <HStack className="connection-status" gap={2} vAlign="center" role="status">
          <Spinner size="sm" aria-hidden="true" /><small>{t("chat.loadingMessages")}</small>
        </HStack>
      </HStack>}
      {forwardSelecting && <ForwardSelectionHeader forwarding={forwarding} />}
      <ConversationLayout
        onHistoryTap={closeComposerPanels}
        composer={forwardSelecting ? (
          <ForwardSelectionBar forwarding={forwarding} remove={(id) => controller.deleteMessage(id)} />
        ) : chatBlocked ? (
          <VStack className="composer-region" gap={2} hAlign="center">
            <ComposerNotices status={connectionPill} />
            <GroupWorkNotice />
            {stories && <Button label={stories.label} onClick={() => navigate(stories.to)} />}
            {isMainChat && owner && <HStack gap={2} wrap="wrap" hAlign="center">
              <GroupInviteButton family={group ?? { id: owner, name: keptGroup?.name ?? t("settings.group") }} />
            </HStack>}
          </VStack>
        ) : (
          <VStack className="composer-region" gap={2}>
            {stories && <Button label={stories.label} onClick={() => navigate(stories.to)} />}
            <ComposerNotices status={connectionPill} summonHint={familyIM && ask.hint}>
              <OutgoingRecoveryNotice message={storageRecovery} reload={reloadSavedMessages} />
              <ForwardNotice forwarding={forwarding} />
              {!!error && <ErrorNotice error={error} />}
              {liveNotice && (
                <HStack className="notice" gap={2} wrap="wrap" vAlign="center">
                  <p role="status">{liveNotice}</p>
                  <Button
                    label={t("desktop.main.dismiss")}
                    variant="ghost"
                    size="sm"
                    onClick={() => setLiveNotice(undefined)}
                  />
                </HStack>
              )}
              {voice.error && (
                <VoiceInputNotice
                  key={voice.error.kind}
                  error={voice.error}
                  onRetry={() => void voice.retry()}
                  onPermissionRestored={voice.permissionRestored}
                  disabled={keepingFiles || voiceBusy || recording || rewindMicrophone}
                />
              )}
              {rewindMicrophone && !hasVoiceText && <p className="notice" role="status">{t("chat.rewindMicrophoneBusy")}</p>}
              {(gadgetNotice ?? holdNotice) && (
                <HStack className="notice" gap={2} wrap="wrap" vAlign="center">
                  <p role="status">{gadgetNotice ?? holdNotice}</p>
                  {!gadgetNotice && <Button label={t("desktop.main.dismiss")} variant="ghost" size="sm" onClick={() => setHoldNotice(undefined)} />}
                </HStack>
              )}
              {voice.permissionReady && (
                <p className="notice" role="status">
                  {t("chat.microphoneAccessReadyHoldTalk")}
                </p>
              )}
              {!unsavedVoice && <VoiceRecoveryNotice api={api} scope={voiceScope} onInsert={insertVoice} />}
              {familyIM && ask.intro && <GroupAgentIntro dismiss={ask.dismissIntro} />}
              {voiceBusy && !holdOpen && !hold.holding && (
                <p className="notice" role="status">{voiceStarting ? t("chat.waitingMicrophone") : t("chat.transcribing")}</p>
              )}
            </ComposerNotices>
            {offeredDraft && (
              <Dialog isOpen width={420} purpose="form" onOpenChange={(open) => !open && setOfferedDraft(undefined)}>
                <DialogHeader title={t(taskId ? "chat.useSuggestionFromMoments" : "chat.useThisSuggestion")}
                  onOpenChange={(open) => !open && setOfferedDraft(undefined)} />
                <DialogBody gap={3}>
                  <p>{t("chat.messageAlreadyInProgress")}</p>
                  <HStack hAlign="end" gap={2} wrap="wrap">
                    <Button label={t("chat.keepCurrentDraft")} onClick={() => setOfferedDraft(undefined)} />
                    <Button label={t("chat.replaceDraft")} variant="primary" onClick={() => {
                      setChatDraft({ text: offeredDraft });
                      setOfferedDraft(undefined);
                      focusDraft();
                    }} />
                  </HStack>
                </DialogBody>
              </Dialog>
            )}
            {livePicker && (
              <Dialog isOpen width={420} purpose="info" onOpenChange={(open) => !open && setLivePicker(undefined)}>
                <DialogHeader title={t("chat.goLiveWith")} onOpenChange={(open) => !open && setLivePicker(undefined)} />
                <DialogBody>
                  <ul className="gadget-list live-picker">
                    {livePicker.map((gadget) => (
                      <li key={gadget.pairingId}>
                        <Row
                          icon={Waypoints}
                          title={gadget.name}
                          detail={gadget.live ? <span className="live-now">{t("chat.liveNow")}</span> : t("chat.online")}
                          end={<AudioLines className="row-chevron" strokeWidth={1.5} aria-hidden="true" />}
                          onClick={() => {
                            setLivePicker(undefined);
                            navigate(livePath(gadget, "chat"), { state: { liveReturnTo: location.pathname + location.search } });
                          }}
                        />
                      </li>
                    ))}
                  </ul>
                </DialogBody>
              </Dialog>
            )}
            <VoiceHoldScreen hold={voice.hold} from={composerArea} />
            {!showsHoldBar && <ChatMentionChoices menu={mentions} />}
            <div ref={holdArea} className="composer-hold-area" data-mode={showsHoldBar ? "voice" : "text"} {...hold.area}>
            <SkillCommandChoices menu={skillCommands} />
            <MessageComposer
              className={`message-composer${agentStyle ? " is-asking-agent" : ""}${agentStyle && showsHoldBar ? " is-hold-button" : ""}${recording || hold.holding ? " is-recording" : ""}`}
              handleRef={composerInput}
              inputHint={!showsHoldBar && keyHint && !familyIM && !personalComposer ? <ComposerKeyHint /> : undefined}
              quote={quoted.quote === null ? undefined : { text: quoted.quote, remove: () => setDraft(quoted.body), disabled: keepingFiles || recording || voiceBusy }}
              input={
                showsHoldBar ? (
                  <Button
                    className="composer-hold"
                    label={holdLabel}
                    variant="composer-hold"
                    width="100%"
                    style={agentStyle ? { paddingInline: "var(--spacing-1)" } : undefined}
                    isDisabled={!hold.holding && !canHold}
                    {...hold.bar}
                  >
                    {agentStyle ? <span className="composer-ask-label">{holdLabel}</span> : keyHint ? <ComposerKeyHint /> : undefined}
                  </Button>
                ) : (
                <MessageComposerInput
                  handleRef={composerInput}
                  value={quoted.body}
                  onChange={(value) => { skillCommands.changed(); mentions.changed(value); }}
                  placeholder={
                    familyIM
                      ? askOn ? t("groupAsk.placeholder") : t("groupAsk.memberPlaceholder")
                      : personalComposer ? t("chat.saySomethingToImpo")
                      : keyHint ? "" : desktopComposer ? t("chat.typeMessage") : t("chat.chatOrHoldSpeak")
                  }
                  isDisabled={recording || voiceBusy}
                  isReadOnly={keepingFiles}
                  onFiles={addFiles}
                  onFocus={() => { skillCommands.focus(); setPanelOpen(false); setStickersOpen(false); }}
                  onBlur={skillCommands.blur}
                  onSelect={() => { skillCommands.select(); mentions.select(); }}
                  suggestions={skillCommands.suggestions}
                  onKeyDown={(event) => {
                    if (skillCommands.key(event)) return;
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
                {file && <DriveChatFile file={file} readOnly={attachDisabled}
                  remove={() => setChatDraft(({ text, gadget, members }) => ({ text, gadget, ...(members ? { members } : {}) }))} />}
                {files.length ? (
                  <HStack className="composer-attachments composer-attachment-row" gap={2} vAlign="center">
                    {files.map((f) => (
                      <ComposerAttachment
                        key={f.id}
                        attachment={f}
                        removeDisabled={keepingFiles}
                        onRetry={() => {
                          const again = needsVideoPreparation(f);
                          setFiles((v) =>
                            v.map((x) =>
                              x.id === f.id
                                ? { ...x, status: again ? "preparing" : "uploading", error: undefined, progress: undefined }
                                : x,
                            ),
                          );
                          void (again ? prepare(f) : upload(f));
                        }}
                        onRemove={() => {
                          cancelComposerVideo(f.id);
                          cancelChatUpload(sendApi, f.id);
                          setFiles((v) => v.filter((x) => x.id !== f.id));
                        }}
                      />
                    ))}
                  </HStack>
                ) : undefined}
                <ComposerVideoStatus files={files} />
                </>
              }
              leadingActions={
                <>
                {attachable && <>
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
                    accept="image/*,video/*"
                    multiple
                    onChange={(e) => {
                      addFiles(Array.from(e.target.files || []));
                      e.target.value = "";
                    }}
                  />
                  {camera.element}
                  {!desktopComposer && !familyIM && !personalComposer && <Button
                    className="composer-camera"
                    label={t("chat.takePhoto")}
                    tooltip={t("chat.takePhoto")}
                    isIconOnly
                    icon={<Camera className="composer-icon" strokeWidth={1.5} />}
                    variant="composer-attach"
                    isDisabled={attachDisabled}
                    onClick={openCamera}
                  />}
                </>}
                {personalComposer && <span className="summon-mark-static" role="img" aria-label={t("app.name")}>
                  <SummonMark state="personal" />
                </span>}
                {familyIM && <Button
                  label={askToggleLabel}
                  tooltip={askToggleLabel}
                  isIconOnly
                  icon={<SummonMark state={askOn ? "on" : "off"} />}
                  variant="composer-attach"
                  role="switch"
                  aria-checked={askOn}
                  isDisabled={recording || voiceBusy || hold.holding || keepingFiles}
                  onClick={() => {
                    setAskMode(!targetsAgent());
                    if (inputMode === "text") focusDraft();
                  }}
                />}
                {desktopComposer && attachable && (
                  <AttachmentMenu
                    open={panelOpen}
                    onOpenChange={(open) => {
                      setPanelOpen(open);
                      if (open) { setStickersOpen(false); mentions.close(); skillCommands.close(); }
                      else returnFocus();
                    }}
                    isDisabled={recording || voiceBusy || hold.holding}
                    attachDisabled={attachDisabled}
                    onCamera={openCamera}
                    onPhotos={() => photoInput.current?.click()}
                    onFiles={() => input.current?.click()}
                    onCall={isMainChat && callAvailable(owner) ? () => navigate("/call") : undefined}
                    onLive={isMainChat ? () => void startLive() : undefined}
                  />
                )}
                </>
              }
              sendButton={desktopComposer ? (
                <>
                  {familyIM && !askOn && (
                    <StickerPopover
                      account={api.account}
                      open={stickersOpen}
                      disabled={recording || voiceBusy || hold.holding}
                      onOpenChange={(open) => {
                        setStickersOpen(open);
                        if (open) { setPanelOpen(false); mentions.close(); skillCommands.close(); }
                        else returnFocus();
                      }}
                      onSend={(sticker) => {
                        const sent = sendSticker(sticker);
                        if (sent) setStickersOpen(false);
                        return sent;
                      }}
                    />
                  )}
                  {desktopControls.includes("cancel-microphone") && cancelMicrophone}
                  {desktopControls.includes("mic") && (
                    <Button
                      className="composer-mic"
                      label={holdLabel}
                      tooltip={micTip}
                      isIconOnly
                      icon={<Mic className="composer-icon" strokeWidth={1.5} />}
                      variant={recording || hold.holding ? "composer-recording" : "composer-voice"}
                      isDisabled={!hold.holding && !canHold}
                      {...hold.bar}
                    />
                  )}
                  {desktopControls.includes("stop") && stopButton}
                  {desktopControls.includes("send") && sendControl}
                </>
              ) : (
                <>
                  {familyIM && !askOn && <StickerToggle open={stickersOpen} disabled={recording || voiceBusy || hold.holding} onClick={toggleStickers} />}
                  {voiceStarting ? cancelMicrophone : showStop ? stopButton : showsSend ? sendControl : (
                    <Button
                      className="composer-mode-toggle"
                      label={inputMode === "voice" ? t("chat.switchKeyboard") : t("chat.switchVoice")}
                      tooltip={inputMode === "voice" ? t("chat.switchKeyboard") : t("chat.switchVoice")}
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
                    label={panelOpen ? t("chat.closeAttachments") : t("chat.attach")}
                    tooltip={panelOpen ? t("chat.closeAttachments") : t("chat.attach")}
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
                      if (!panelOpen) { composerInput.current?.blur(); setStickersOpen(false); }
                      setPanelOpen(!panelOpen);
                    }}
                  />
                  )}
                </>
              )}
            />
            </div>
            {!desktopComposer && stickersOpen && familyIM && (
              <StickerPanel account={api.account} onSend={sendSticker} onEscape={() => setStickersOpen(false)} />
            )}
            {!desktopComposer && panelOpen && attachable && (
              <AttachmentPanel
                disabled={attachDisabled}
                onCamera={openCamera}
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
        )}
      >
        {circleOpening && !hasHistory && <VStack className="chat-welcome">{circleOpening.whole}</VStack>}
        {!hasHistory && offline ? null
          : (state.loading || state.recoveringEmpty) && !hasVisibleHistory ? null
        : state.restoring && !outgoing.length ? (
          <VStack gap={3} padding={4} role="status">
            <p>{t("chat.yourMessagesAreStillBeing")}</p>
            <Button label={t("chat.loadMessages")} onClick={() => void controller.reconnect()} />
          </VStack>
        ) : hasHistory ? (
          <DeviceRecoveryProvider value={deviceRecoveries}>
            <ConversationHistory
              key={`${api.scope}:${key}:${pageVisit.entry}`}
              feed={feed}
              retryOutgoing={retryRow}
              sendWithoutFile={deliveryRecovery ? undefined : sendRowWithoutFile}
              canRetryOutgoing={canRetryRow}
              dismissOutgoing={deliveryRecovery ? undefined : dismissRow}
              controller={controller}
              name={name}
              gadgetName={gadgetName ?? gadget?.name}
              uiDisabled={uiDisabled}
              onUIAction={sendUIAction}
              onReply={chatBlocked ? undefined : quoteReply}
              readPosition={isMainChat ? readPosition : undefined}
              branchable={isMainChat && !locked}
              familyIM={historyGroup}
              branch={taskId ? state.branch : undefined}
              opening={circleOpening}
              forward={isMainChat ? forwarding.host : undefined}
              usageNote={usageNoteHost}
            />
          </DeviceRecoveryProvider>
        ) : taskId && state.branch ? (
          <BranchHeader branch={state.branch} />
        ) : taskId ? (
          <VStack className="chat-welcome" hAlign="center">
            <p className="muted">{t("chat.sendMessageToContinue")}</p>
          </VStack>
        ) : newTask ? null : owner ? !locked && (
          <VStack gap={2} className="chat-welcome">
            <h2 className="page-title">{t("chat.sendFirstMessage")}</h2>
          </VStack>
        ) : !state.conversationId && state.keptReadSequence === undefined ? null : (
          <VStack gap={3} className="chat-welcome">
            <h2 className="page-title">{t("smartGroup.personalTitle")}</h2>
            <p className="muted">{t("smartGroup.personalWelcome")}</p>
            <ActionList density="spacious">
              {setupRows({
                connectors: connectorList.data?.connectors,
                canRecord: !!recorder?.rewindStart,
                canCreate: familyShown && canCreateGroup,
              }).map((row) => (
                <ListItem
                  key={row.id}
                  label={row.title}
                  description={row.detail}
                  startContent={row.toolkits ? <HStack gap={1}>
                    {row.toolkits.map((toolkit) => <ConnectorLogo key={toolkit}
                      app={connectorList.data?.connectors.find((app) => app.toolkit === toolkit) ?? { toolkit, name: toolkit }} />)}
                  </HStack> : openingActions[row.id].icon}
                  endContent={<ChevronRight size={16} />}
                  onClick={openingActions[row.id].run}
                />
              ))}
            </ActionList>
            {phoneApps && <MobileDownloadDialog onClose={() => setPhoneApps(false)} />}
          </VStack>
        )}
      </ConversationLayout>
      {soloInvite && soloInviteGroup && <GroupInviteDialog family={soloInviteGroup} close={() => setSoloInvite(false)} />}
      {soloGroup && changingScene && soloInviteGroup && <CircleSceneDialog owner={soloInviteGroup.id} name={soloInviteGroup.name}
        current={circleScene} close={() => setChangingScene(false)} />}
      <ForwardDialog forwarding={forwarding} />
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
