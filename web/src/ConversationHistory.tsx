import { ChatFileMessage, useMessageSync, useMessageSyncState } from "./message-sync-view";
import { interleaveGaps } from "./message-sync-gaps";
import { hasMessageContent } from "./api/types";
import { taskResultLink } from "./api/task-result";
import { ClickableCard } from "@astryxdesign/core/ClickableCard";
import { ImageViewer, PersonPhotoViewer, type PersonPhoto, type ViewableImage } from "./DeliveredImageGallery";
import { deliveredMedia, imageGapBetween, inChatImageOrder } from "./delivered-images";
import { mayDeleteMainChatMessage } from "./group-permissions";
import { reportableMessage } from "./content-report";
import { ContentReportDialog } from "./ContentReport";
import { GroupEventLine } from "./GroupEventLine";
import { useOpenGroupRole } from "./FamilyContext";
import { useSession } from "./session";
import { useNavigate } from "react-router";
import { showInDriveURL } from "./api/drive";
import { t as tr, interfaceLanguage } from "./i18n/runtime";
import { useInterfaceLanguage } from "./i18n/react";
import { OutgoingMark, OutgoingTaskLink } from "./OutgoingMessages";
import { MessageQuote, MessageText } from "./MessageText";
import { MentionableFace, MentionJumpButton } from "./MemberMentionViews";
import { mentionsReader, unreadMention } from "./member-mentions";
import type { MemberMention } from "../../contracts/main-chat-mentions";
import { StickerMessage } from "./Stickers";
import { deliveryPresentation } from "./outgoing-presentation";
import { estimatedMessageHeight } from "./message-height";
import { useLatestCallback, useStableValue } from "./stable-values";
import { loadDeliveredFile } from "./chat-image-actions";
import { messageVoice, voiceWords } from "./voice-message";
import { voiceRecordings } from "./voice-recordings";
import { heardVoice, rememberHeardVoice } from "./voice-heard";
import { stopVoiceNote, toggleVoiceText, useVoiceTextOpen, type VoiceNoteItem } from "./voice-notes";
import { VoiceNote } from "./VoiceNote";
import { drawsRow, groupReplyQuestions, historyGap, historyRows, messageIdentity, timeLabelledRows, type HistoryMessage } from "./timeline-rows";
import { JumpLog, publishJumps, rowPositions, type RowPositions } from "./chat-message-list/jumpLog";
import { debugMode, useDebugMode } from "./debug-mode";
import type { OutgoingCommand } from "./api/outgoing-commands";
import {
  createContext,
  memo,
  useCallback,
  useContext,
  useEffect,
  useLayoutEffect,
  useMemo,
  useRef,
  useState,
  useSyncExternalStore,
  type ReactNode,
} from "react";
import { ArrowDown, ChevronRight, Clock, Mic, SquareCheckBig, Volume2, Waypoints } from "lucide-react";
import { VStack, HStack, Button, ConfirmDialog } from "./ui";
import { MessageActionSurface, messageWords } from "./MessageActionSurface";
import { ForwardRowFrame, forwardEntry, type ForwardHost } from "./Forward";
import { isSelectable, type ForwardEntry } from "./forward-rules";
import { PersonalAgentAvatar } from "./PersonalAgentAvatar";
import { Markdown, MessageParts, CopyText } from "./content";
import { ReplyActions, TraceLine } from "./ReplyActions";
import { groupReplyLinkText, outgoingTraceLine, traceLine } from "./reply-text";
import { isGroupQuestion } from "./group-ask";
import { GameAction, MiniGameDialog } from "./MiniGameMessage";
import type { GameLaunch } from "./mini-game";
import { DriveChatFile } from "./DriveChatFile";
import { messageDriveFile } from "./drive-chat";
import { replyActivity } from "./reply-activity";
import { offersReplyLinks, replyLinksMessage } from "./reply-parts";
import { markReplyLinksUsed, usedReplyLinks, useUsedReplyLinks } from "./used-reply-links";
import type { WidgetHost } from "./Widget";
import { BrowserCards } from "./PersonalBrowser";
import { browserCards } from "./api/browser";
import { messageDate, messageTimeLabels } from "./message-time";
import {
  eventAccessibleLabel,
  eventTime,
  gadgetLabel,
  gadgetOrigin,
  liveLabel,
  unstartedReply,
  spokenCaption,
  transcriptLine,
  voiceCaption,
  type GadgetOrigin,
} from "./gadget-conversation";
import { othersAuthor, type OthersAuthor } from "./family";
import { PersonAvatar, useOwnPerson, type OwnPerson } from "./FamilyContext";
import { callLabel, callSession, callTranscriptLine } from "./call-session";
import { useMessageCalendar } from "./use-message-calendar";
import { openingAnchor } from "./read-state-logic";
import { usePageVisit, useVisitSnapshot } from "./page-visits";
import { usePageFrame, usePageWork } from "./page-activity";
import { replyErrorNotice, type Branch, type Message } from "./api/types";
import { BranchHeader } from "./BranchHeader";
import { UsageNoteCard, type UsageNoteHost } from "./GroupUsage";
import { MessageDeviceRequests } from "./DeviceRecoveries";
import type {
  ConversationController,
  ConversationState,
} from "./api/conversation";
import { awaitingOpeningHistory, countsAsUnread, type ConversationFeed } from "./conversation-view";
import { PRESS_SLOP } from "./composer-hold";
import { hasHistorySelection, HistorySelection } from "./history-selection";
import {
  VirtuosoMessageList,
  type VirtuosoMessageListMethods,
  type ItemContentProps,
  type ListScrollLocation,
} from "./chat-message-list/VirtuosoMessageList";

export function AgentMark() {
  return <PersonalAgentAvatar size="sm" />;
}

export function ConversationLayout({
  children,
  composer,
  onHistoryTap,
}: {
  children: ReactNode;
  composer: ReactNode;
  onHistoryTap?: (byTouch?: boolean) => void;
}) {
  const touchStart = useRef<{ identifier: number; clientX: number; clientY: number }>(undefined);
  return (
    <VStack className="chat-layout virtual-chat-layout" gap={0}>
      <VStack
        className="chat-history-region"
        gap={0}
        onClick={() => onHistoryTap?.()}
        onTouchStartCapture={(event) => {
          touchStart.current = event.touches.length === 1 && event.target instanceof Node && event.currentTarget.contains(event.target)
            ? event.touches[0] : undefined;
        }}
        onTouchMoveCapture={(event) => {
          const start = touchStart.current;
          const touch = event.touches.length === 1 ? event.touches[0] : undefined;
          if (!start || touch?.identifier !== start.identifier) return;
          const dx = touch.clientX - start.clientX;
          const dy = touch.clientY - start.clientY;
          if (Math.hypot(dx, dy) < PRESS_SLOP) return;
          touchStart.current = undefined;
          if (dy > Math.abs(dx) && window.getSelection()?.isCollapsed !== false) onHistoryTap?.(true);
        }}
        onTouchEnd={() => { touchStart.current = undefined; }}
        onTouchCancel={() => { touchStart.current = undefined; }}
      >
        {children}
      </VStack>
      <VStack className="chat-composer-dock" gap={0}>
        <VStack className="chat-content-width" gap={0}>
          {composer}
        </VStack>
      </VStack>
    </VStack>
  );
}

type QuoteReply = (text: string, toAgent?: boolean) => void;
type GroupReplyLinks = { used: ReadonlySet<string>; disabled: boolean; send: (messageId: string, reply: string, label: string) => void };
type GroupMainChat = { name: string; canAsk: boolean; mention?: (person: MemberMention) => void };
const chatImageKey = (row: string, file: string) => JSON.stringify([row, file]);

type MessageContext = {
  openTaskResult?: (taskId: string) => void;
  toymix: boolean;
  openGame: (game: Omit<GameLaunch, "scope">) => void;
  retryOutgoing?: (row: OutgoingCommand) => void;
  canRetryOutgoing?: (row: OutgoingCommand) => boolean;
  dismissOutgoing?: (row: OutgoingCommand) => void;
  sendWithoutFile?: (row: OutgoingCommand) => void;
  name: string;
  /** A gadget's standing conversation: accessible reply labels identify the gadget. */
  gadget: boolean;
  /** The gadget whose standing conversation this is, when known. */
  gadgetName?: string;
  /** A shared gadget's conversation: others' typed messages are on the left (contracts/gadget-sharing.md). */
  access?: ConversationState["access"];
  working: boolean;
  uiDisabled: boolean;
  onUIAction: (text: string) => void;
  onReply?: QuoteReply;
  requestDelete?: (message: HistoryMessage) => void;
  canDelete?: (message: HistoryMessage) => boolean;
  requestReport?: (message: HistoryMessage) => void;
  canReport?: (message: HistoryMessage) => boolean;
  openImage?: (rowKey: string, fileId: string) => void;
  openPhoto: (photo: PersonPhoto) => void;
  voiceNote: (message: HistoryMessage) => VoiceNoteItem | undefined;
  highlighted?: string;
  /** Main Chat: finished replies offer Branch (contracts/branches.md). */
  branchable: boolean;
  /** The one reply whose reply links send, and how they send. */
  replyLinks?: string;
  onReplyLink: (label: string) => void;
  groupReplyLinks?: GroupReplyLinks;
  /** The first unread agent message, under a "New messages" separator (contracts/read-state.md). */
  unreadFrom?: string;
  familyIM?: GroupMainChat;
  own: OwnPerson;
  groupQuestions?: ReadonlyMap<string, string>;
  forward?: ForwardHost;
  forwardEntry?: (message: HistoryMessage) => ForwardEntry;
  usageNote?: UsageNoteHost;
  usageNoteReply?: string;
};
export type HistoryOpening = { whole: ReactNode; partial: ReactNode };
type HistoryContext = {
  state: Pick<ConversationState, "hasOlder" | "loadingOlder" | "olderError" | "hasLocalOlder" | "loadingGap" | "failedGap">;
  controller: ConversationController;
  branch?: Branch;
  opening?: HistoryOpening;
  whole: boolean;
};
const History = createContext<HistoryContext | null>(null);
function HistoryBottomSpace() {
  return <VStack className="history-bottom-space" />;
}

function HistoryHeader() {
  const { opening, whole } = useContext(History)!;
  return <><VStack className="circle-history-inset" aria-hidden />{opening && (whole ? <VStack className="chat-content-width circle-opening">{opening.whole}</VStack> : opening.partial)}<HistoryStart /></>;
}

function HistoryStart() {
  const history = useContext(History)!;
  const { state, controller, branch } = history;
  // The branch header is the top of the history, so it waits for the first page.
  if ((!state.hasOlder || state.hasLocalOlder === false) && !state.olderError)
    return branch ? <BranchHeader branch={branch} /> : null;
  return (
    <VStack
      className="history-page-control chat-content-width"
      padding={3}
      gap={2}
      hAlign="center"
    >
      {state.olderError && <p role="alert">{state.olderError.message}</p>}
      <Button
        variant="ghost"
        label={
          state.loadingOlder
            ? tr("conversationHistory.loadingEarlierMessages")
            : state.olderError
              ? tr("conversationHistory.retryEarlierMessages")
              : tr("conversationHistory.loadEarlierMessages")
        }
        isDisabled={state.loadingOlder}
        onClick={() => void controller.loadOlder()}
      />
    </VStack>
  );
}
const messageKey = ({ data }: { data: HistoryMessage }) => messageIdentity(data);
const countsAsHistoryUnread = (message: HistoryMessage) =>
  !message.placeholder && !unstartedReply(message) && countsAsUnread(message);
function unreadRow(rows: readonly HistoryMessage[], messages: readonly Message[], anchor: { id: string; index: number }) {
  if (rows.some((row) => row.id === anchor.id)) return anchor.id;
  const from = messages[anchor.index]?.sequence;
  return from === undefined ? undefined : rows.find((row) => !row.unplaced && row.sequence >= from)?.id;
}

/** Adapts Impo's authoritative message state to Rebyte's incremental list API. */
export function ConversationHistory({
  feed,
  controller,
  name,
  gadgetName,
  uiDisabled: latestUiDisabled,
  onUIAction,
  onReply,
  readPosition,
  branchable = false,
  branch: latestBranch,
  opening: circleOpening,
  familyIM,
  retryOutgoing, canRetryOutgoing, dismissOutgoing, sendWithoutFile,
  forward,
  usageNote,
}: {
  /** The conversation state; this list is the one component that reads every delta. */
  retryOutgoing?: (row: OutgoingCommand) => void;
  canRetryOutgoing?: (row: OutgoingCommand) => boolean;
  dismissOutgoing?: (row: OutgoingCommand) => void;
  sendWithoutFile?: (row: OutgoingCommand) => void;
  feed: ConversationFeed;
  controller: ConversationController;
  name: string;
  gadgetName?: string;
  uiDisabled: boolean;
  onUIAction: (text: string) => boolean;
  onReply?: QuoteReply;
  readPosition?: number | null;
  branchable?: boolean;
  /** A branch's header above its first message (contracts/branches.md). */
  branch?: Branch;
  opening?: HistoryOpening;
  familyIM?: GroupMainChat;
  forward?: ForwardHost;
  usageNote?: UsageNoteHost;
}) {
  const latestState = useSyncExternalStore(feed.subscribe, feed.get);
  const { api } = useSession();
  const navigate = useNavigate();
  const groupRole = useOpenGroupRole();
  const own = useOwnPerson();
  const sync = useMessageSync();
  const syncState = useMessageSyncState();
  const space = sync?.space(api.owner);
  const spaceReady = !sync || syncState.phase === "unsupported" ||
    (space?.ready === true && space.conversationId === latestState.conversationId);
  const [deleteTarget, setDeleteTarget] = useState<string>();
  const [gameLaunch, setGameLaunch] = useState<GameLaunch>();
  const closeGame = useCallback(() => setGameLaunch(undefined), []);
  const openGame = useCallback((game: Omit<GameLaunch, "scope">) => {
    if (api.owner || game.kind === "toymix") setGameLaunch({ ...game, scope: api.scope });
  }, [api]);
  const [openedImage, setOpenedImage] = useState<string>();
  const [openedPhoto, setOpenedPhoto] = useState<PersonPhoto>();
  const closePhoto = useCallback(() => setOpenedPhoto(undefined), []);
  const [highlighted, setHighlighted] = useState<string>();
  const mainChat = controller.historyPath === "/conversation";
  const toymix = mainChat && gadgetName === undefined && spaceReady && (!api.owner || !!familyIM?.canAsk);
  const openImage = useCallback((rowKey: string, fileId: string) => setOpenedImage(chatImageKey(rowKey, fileId)), []);
  const closeImages = useCallback(() => setOpenedImage(undefined), []);
  useEffect(() => {
    if (!highlighted) return;
    const timer = window.setTimeout(() => setHighlighted(undefined), 2000);
    return () => window.clearTimeout(timer);
  }, [highlighted]);
  const canDelete = useCallback((message: Message & Pick<HistoryMessage, "placeholder" | "unplaced">) =>
    mainChat && spaceReady && !message.placeholder && !message.unplaced &&
    mayDeleteMainChatMessage(!!api.owner, groupRole, message), [api.owner, groupRole, mainChat, spaceReady]);
  const [deleteFailed, setDeleteFailed] = useState<number>();
  useEffect(() => {
    if (!deleteFailed) return;
    const timer = window.setTimeout(() => setDeleteFailed(undefined), 4000);
    return () => window.clearTimeout(timer);
  }, [deleteFailed]);
  const requestDelete = useCallback((message: HistoryMessage) => {
    if (canDelete(message)) setDeleteTarget(message.id);
  }, [canDelete]);
  const [reportTarget, setReportTarget] = useState<string>();
  const access = latestState.access;
  const canReport = useCallback((message: HistoryMessage) => mainChat && spaceReady &&
    reportableMessage(message, !!othersAuthor(message, access)), [access, mainChat, spaceReady]);
  const requestReport = useCallback((message: HistoryMessage) => {
    if (canReport(message)) setReportTarget(message.id);
  }, [canReport]);

  const [selection] = useState(() => new HistorySelection<{
    state: ConversationState;
    uiDisabled: boolean;
    branch: Branch | undefined;
  }>());
  const scroller = useRef<HTMLElement | null>(null);
  useLayoutEffect(() => {
    const selection = scroller.current?.ownerDocument.getSelection();
    if (latestState.event === "delete" && hasHistorySelection(scroller.current, selection ?? null))
      selection?.removeAllRanges();
  }, [latestState]);
  const latestView = { state: latestState, uiDisabled: latestUiDisabled, branch: latestBranch };
  const presented = useRef(latestView);
  const isSelecting = useCallback(() => selection.held ||
    hasHistorySelection(scroller.current, scroller.current?.ownerDocument.getSelection() ?? null), [selection]);
  const view = selection.view(isSelecting() ? presented.current : latestView);
  const { state, uiDisabled, branch } = view;
  useLayoutEffect(() => { presented.current = view; }, [view]);
  const [selectionRevision, setSelectionRevision] = useState(0);
  const [selectionPreservesViewport, setSelectionPreservesViewport] = useState(false);
  const selectionPaused = selection.held;
  const list =
    useRef<VirtuosoMessageListMethods<HistoryMessage, MessageContext>>(null);
  const waitingForHistory = awaitingOpeningHistory(state);
  const [opening] = useState(() => {
    if (typeof readPosition !== "number") return undefined;
    const anchor = openingAnchor(
      state.messages,
      readPosition,
      state.hasOlder,
      0,
      waitingForHistory,
      state.gaps,
    );
    const unread = anchor.kind === "message" ? unreadRow(historyRows(state.entries), state.messages, anchor) : undefined;
    return { position: readPosition, anchor, unread, atBottom: anchor.kind === "bottom" || (anchor.kind === "message" && !unread) };
  });
  const visit = usePageVisit();
  const preservesViewport = visit.preservesViewport || selectionPreservesViewport;
  const readFrom = useVisitSnapshot(
    typeof readPosition === "number" ? readPosition : undefined,
  );
  const [unreadFrom, setUnreadFrom] = useState(opening?.unread);
  const [anchored, setAnchored] = useState(
    readPosition === undefined || !!opening?.atBottom,
  );
  const olderPages = useRef(0);
  useLayoutEffect(() => {
    olderPages.current = 0;
    if (visit.returning) {
      setUnreadFrom(undefined);
      setAnchored(true);
    }
  }, [visit.generation]);
  const [olderTick, setOlderTick] = useState(0);
  const calendar = useMessageCalendar();
  const { language } = useInterfaceLanguage();
  const [labelled] = useState(timeLabelledRows);
  const listed = useMemo(
    () => {
      const rows = labelled(historyRows(state.entries), calendar.now, calendar.hourCycle);
      return state.gaps?.length
        ? interleaveGaps(rows, state.gaps, (row) => row.unplaced ? undefined : row.sequence, historyGap)
        : rows;
    },
    [state.entries, state.gaps, calendar, language, labelled],
  );
  const nextVoiceNote = useLatestCallback((key: string): VoiceNoteItem | undefined => {
    const at = listed.findIndex((row) => row.rowKey === key);
    for (const row of at < 0 ? [] : listed.slice(at + 1)) {
      const note = voiceNote(row);
      if (note?.unheard) return note;
    }
    return undefined;
  });
  const voiceNote = useCallback((message: HistoryMessage): VoiceNoteItem | undefined => {
    const clip = message.role === "user" ? messageVoice(message.parts) : undefined;
    return clip && {
      key: message.rowKey,
      unheard: message.author?.self === false && !heardVoice(api.account, message.id),
      load: async (signal) => (message.outgoing?.command.voice && await voiceRecordings.sound(api.scope, message.outgoing.command.voice.id)) ||
        loadDeliveredFile(api, clip, signal, sync?.fileAccess(api.owner, message.id, clip.fileId)),
      heard: () => { if (message.author?.self === false) rememberHeardVoice(api.account, message.id); },
      next: () => nextVoiceNote(message.rowKey),
    };
  }, [api, sync, nextVoiceNote]);
  useLayoutEffect(() => () => stopVoiceNote(), []);
  const inGroup = !!familyIM;
  const groupQuestions = useStableValue(useMemo(() => inGroup ? groupReplyQuestions(listed) : undefined, [inGroup, listed]));
  const forwardMe = forward?.me;
  const forwardEntryOf = useCallback((message: HistoryMessage) =>
    forwardEntry(message, { agent: name, me: forwardMe ?? "" }, canDelete(message)), [name, forwardMe, canDelete]);
  useEffect(() => {
    if (forward?.selecting) forward.keep(new Set(listed.map((row) => row.id)));
  }, [forward, listed]);
  const images = useMemo(() => openedImage ? inChatImageOrder(listed).flatMap((message) => deliveredMedia(message).map((file) => ({
    ...file,
    entryKey: chatImageKey(message.rowKey, file.fileId),
    rowKey: message.rowKey,
    historySequence: message.unplaced ? undefined : message.sequence,
    messageId: mainChat && !message.unplaced ? message.id : undefined,
    title: message.role === "assistant" ? name : message.author?.self === false ? message.author.name : tr("drive.me"),
    detail: message.timeLabel ?? messageTimeLabels([message], calendar.now, calendar.hourCycle)[0],
  }))) : [], [openedImage, listed, name, calendar, mainChat]);
  const showImageInChat = (file: ViewableImage) => {
    const selected = images.find((image) => image.entryKey === file.entryKey);
    if (!selected) return;
    closeImages();
    visit.reveal();
    setHighlighted(selected.rowKey);
    requestAnimationFrame(() => requestAnimationFrame(() => {
      const index = list.current?.data.get().findIndex((row) => row.rowKey === selected.rowKey);
      if (index !== undefined && index >= 0) list.current?.scrollToItem({ index, align: "center", behavior: "auto" });
    }));
  };
  const [seenMentions, setSeenMentions] = useState<ReadonlySet<string>>(() => new Set());
  const mentionTarget = familyIM ? unreadMention(state.messages, readFrom, seenMentions) : undefined;
  const mentionFrame = usePageFrame();
  const noteSeenMentions = useCallback(() => {
    if (!familyIM) return;
    mentionFrame(() => {
      const element = scroller.current;
      if (!element) return;
      const box = element.getBoundingClientRect();
      const seen: string[] = [];
      for (const row of element.querySelectorAll<HTMLElement>("[data-mentions-me]")) {
        const rect = row.getBoundingClientRect();
        if (rect.bottom > box.top && rect.top < box.bottom && row.dataset.messageId) seen.push(row.dataset.messageId);
      }
      if (seen.length) setSeenMentions((known) => seen.every((id) => known.has(id)) ? known : new Set([...known, ...seen]));
    });
  }, [familyIM, mentionFrame]);
  useEffect(noteSeenMentions, [noteSeenMentions, listed]);
  const jumpToMention = (target: Message) => {
    const row = listed.find((message) => message.id === target.id);
    setSeenMentions((known) => new Set([...known, target.id]));
    if (!row) return;
    setAnchored(true);
    visit.reveal();
    setSelectionPreservesViewport(false);
    setHighlighted(row.rowKey);
    requestAnimationFrame(() => requestAnimationFrame(() => {
      const index = list.current?.data.get().findIndex((message) => message.rowKey === row.rowKey);
      if (index !== undefined && index >= 0) list.current?.scrollToItem({ index, align: "center", behavior: "auto" });
    }));
  };
  const initialUnread = opening?.unread;

  const seed = useRef<{
    data: HistoryMessage[];
    scrollModifier?: {
      type: "item-location";
      location: { index: number; align: "start"; behavior: "auto" };
    };
  }>({
    data: listed,
    ...(initialUnread
      ? {
          scrollModifier: {
            type: "item-location",
            location: {
              index: Math.max(0, listed.findIndex((message) => message.id === initialUnread)),
              align: "start",
              behavior: "auto",
            },
          },
        }
      : {}),
  });
  const [scrollerElement, setScrollerElement] = useState<HTMLElement | null>(
    null,
  );
  const bindScroller = useCallback((element: HTMLElement | null) => {
    scroller.current = element;
    if (element) setScrollerElement(element);
  }, []);
  const pageWork = usePageWork();
  const readyForOlder = useRef(false);
  const readerInteracted = useRef(false);
  const [atBottom, setAtBottom] = useState(true);
  useLayoutEffect(() => {
    const syncSelection = () => {
      const active = visit.active && hasHistorySelection(scroller.current, document.getSelection());
      const change = selection.change(active, presented.current);
      if (!change) return;
      list.current?.setSelectionPaused(active);
      if (active) {
        setSelectionPreservesViewport(true);
      }
      setSelectionRevision(revision => revision + 1);
    };
    const clearOutsideHistory = (event: MouseEvent) => {
      if (!selection.held || !(event.target instanceof Node) || scroller.current?.contains(event.target)) return;
      document.getSelection()?.removeAllRanges();
      syncSelection();
    };
    syncSelection();
    document.addEventListener("selectionchange", syncSelection);
    document.addEventListener("click", clearOutsideHistory, true);
    return () => {
      document.removeEventListener("selectionchange", syncSelection);
      document.removeEventListener("click", clearOutsideHistory, true);
    };
  }, [scrollerElement, selection, visit.active]);
  const [unread, setUnread] = useState(0);
  // The first tap on a reply link disables every reply link in that reply.
  const [repliedTo, setRepliedTo] = useState<string>();
  const live = replyLinksMessage(
    state.messages,
    state.active.length > 0 || uiDisabled,
  );
  const replyLinks = live === repliedTo ? undefined : live;
  const onReplyLink = useCallback(
    (label: string) => {
      if (!replyLinks) return;
      setRepliedTo(replyLinks);
      onUIAction(label);
    },
    [replyLinks, onUIAction],
  );
  const usedLinks = useUsedReplyLinks(api.scope);
  const sendGroupReplyLink = useCallback((messageId: string, reply: string, label: string) => {
    if (!usedReplyLinks(api.scope).has(messageId) && onUIAction(groupReplyLinkText(reply, label))) markReplyLinksUsed(api.scope, messageId);
  }, [api, onUIAction]);
  const groupReplyLinks = useMemo(
    () => inGroup ? { used: usedLinks, disabled: uiDisabled, send: sendGroupReplyLink } : undefined,
    [inGroup, usedLinks, uiDisabled, sendGroupReplyLink],
  );
  // Without the gadget's record, its history parts still mark the conversation as a gadget's.
  const gadget =
    gadgetName !== undefined || state.messages.some((m) => !!gadgetOrigin(m));
  const usageNoteReply = usageNote && controller.replyTo(usageNote.note.submissionId);
  const context = useMemo(
    () => ({
      usageNote, usageNoteReply,
      retryOutgoing, canRetryOutgoing, dismissOutgoing, sendWithoutFile,
      name,
      gadget,
      gadgetName,
      access: state.access,
      working: state.active.length > 0,
      uiDisabled,
      onUIAction,
      onReply,
      requestDelete, canDelete, requestReport, canReport, toymix, openGame, openImage: mainChat ? openImage : undefined, openPhoto: setOpenedPhoto, voiceNote, highlighted,
      openTaskResult: mainChat && spaceReady && visit.active ? (id: string) => navigate(`/tasks/${id}`) : undefined,
      branchable,
      replyLinks,
      onReplyLink,
      groupReplyLinks,
      unreadFrom,
      familyIM,
      own,
      groupQuestions,
      forward,
      forwardEntry: forward ? forwardEntryOf : undefined,
    }),
    [
      usageNote, usageNoteReply,
      forward, forwardEntryOf,
      retryOutgoing, canRetryOutgoing, dismissOutgoing, sendWithoutFile,
      unreadFrom,
      familyIM,
      own,
      groupQuestions,
      name,
      gadget,
      gadgetName,
      state.access,
      state.active.length,
      uiDisabled,
      onUIAction,
      onReply,
      requestDelete, canDelete, requestReport, canReport, mainChat, toymix, openGame, openImage, voiceNote, highlighted,
      spaceReady, visit.active, navigate,
      branchable,
      replyLinks,
      onReplyLink,
      groupReplyLinks,
    ],
  );
  const latestOutgoing = useMemo(() => {
    for (let index = state.entries.length - 1; index >= 0; index--) {
      const local = state.entries[index].local;
      if (local) return local.delivery;
    }
    return undefined;
  }, [state.entries]);
  useLayoutEffect(() => {
    if (latestOutgoing && deliveryPresentation(latestOutgoing) === "indicator" &&
        !preservesViewport && !isSelecting()) setAnchored(true);
  }, [latestOutgoing?.clientId, preservesViewport, selectionPaused, isSelecting]);
  const onScroll = useCallback(
    (location: ListScrollLocation) => {
      if (!pageWork()()) return;
      noteSeenMentions();
      setAtBottom(location.isAtBottom);
      if (preservesViewport || selection.held) return;
      if (location.isAtBottom) readyForOlder.current = true;
      if (readerInteracted.current && !state.loadingOlder && state.gaps?.length && scroller.current) {
        const scrollerBounds = scroller.current.getBoundingClientRect();
        for (const marker of scroller.current.querySelectorAll<HTMLElement>("[data-sync-gap]")) {
          const gap = state.gaps.find((gap) => gap.beforeSequence === Number(marker.dataset.syncGap));
          const bounds = marker.getBoundingClientRect();
          if (!gap || state.failedGap === gap.beforeSequence || bounds.top > scrollerBounds.bottom ||
            bounds.bottom < scrollerBounds.top - 200) continue;
          void controller.loadGap(gap);
          return;
        }
      }
      // Rebyte's first-bottom guard prevents a short first page from eagerly
      // cascading through every page before the reader has scrolled upward.
      if (
        !readerInteracted.current ||
        !readyForOlder.current ||
        location.isAtBottom ||
        location.listOffset < -200 ||
        !state.hasOlder ||
        state.loadingOlder ||
        state.olderError
      )
        return;
      void controller.loadOlder();
    },
    [
      controller,
      state.hasOlder,
      state.loadingOlder,
      state.olderError,
      state.gaps,
      state.failedGap,
      pageWork,
      preservesViewport,
      selection,
    ],
  );
  // The position arrived after opening, or the first unread message is in older pages.
  useEffect(() => {
    if (selectionPaused || selectionPreservesViewport || isSelecting()) return;
    if (!visit.returning && (anchored || unreadFrom)) return;
    const position = readFrom ?? readPosition;
    if (typeof position !== "number") return;
    if (!visit.returning && readerInteracted.current) return setAnchored(true);
    if (state.loadingOlder) return;
    const anchor = openingAnchor(
      state.messages,
      position,
      state.hasOlder,
      olderPages.current,
      !visit.returning && waitingForHistory,
      state.gaps,
      state.checkedUnreadAfter,
    );
    if (anchor.kind === "wait") return;
    if (anchor.kind === "seek") {
      if (visit.returning || state.olderError) return;
      if (anchor.gap && state.failedGap === anchor.gap.beforeSequence) {
        const index = list.current?.data.get().findIndex((m) => m.gap?.beforeSequence === state.failedGap);
        if (index !== undefined && index >= 0) list.current?.scrollToItem({ index, align: "start", behavior: "auto" });
        return;
      }
      void controller.openUnread(anchor.after, anchor.gap);
      return;
    }
    if (anchor.kind === "older") {
      if (visit.returning) {
        setUnreadFrom(undefined);
        setAnchored(true);
        return;
      }
      olderPages.current++;
      void controller.loadOlder().finally(() => setOlderTick((t) => t + 1));
      return;
    }
    const unread = anchor.kind === "message" ? unreadRow(listed, state.messages, anchor) : undefined;
    if (unread) return setUnreadFrom(unread);
    if (visit.returning) setUnreadFrom(undefined);
    setAnchored(true);
  }, [
    anchored,
    unreadFrom,
    readFrom,
    readPosition,
    olderTick,
    state.messages,
    state.hasOlder,
    state.loadingOlder,
    state.gaps,
    state.checkedUnreadAfter,
    state.olderError,
    state.failedGap,
    waitingForHistory,
    controller,
    visit.generation,
    visit.returning,
    selectionPaused,
    selectionPreservesViewport,
    isSelecting,
  ]);
  // Holds the separator at the top until the list settles: a prepend's anchor
  // correction can move the viewport for a while. Reading starts only afterwards.
  useEffect(() => {
    if (anchored || !unreadFrom || selectionPaused || selectionPreservesViewport) return;
    let frame = 0,
      stable = 0,
      raf = 0;
    const step = () => {
      if (isSelecting()) return;
      const element = scroller.current;
      const row = element?.querySelector("[data-new-messages]")?.parentElement;
      const offset =
        element && row
          ? row.getBoundingClientRect().top -
            element.getBoundingClientRect().top
          : Infinity;
      if (Math.abs(offset) <= 24) stable++;
      else {
        stable = 0;
        const index = list.current?.data
          .get()
          .findIndex((m) => m.id === unreadFrom);
        if (index !== undefined && index >= 0)
          list.current?.scrollToItem({
            index,
            align: "start",
            behavior: "auto",
          });
      }
      if (readerInteracted.current || stable >= 6 || ++frame >= 180)
        setAnchored(true);
      else raf = requestAnimationFrame(step);
    };
    raf = requestAnimationFrame(step);
    return () => cancelAnimationFrame(raf);
  }, [anchored, unreadFrom, selectionPaused, selectionPreservesViewport, isSelecting]);
  const resumedList = useRef<HistoryMessage[]>(undefined);
  useLayoutEffect(() => {
    const view = list.current;
    if (!view || isSelecting() || !selection.takeResume()) return;
    resumedList.current = listed;
    view.resumeAfterSelection(listed);
  }, [isSelecting, listed, selection, selectionRevision]);
  const jumps = useRef<{ log: JumpLog; pending?: { before: RowPositions; reasons: Set<string> } }>(undefined);
  useLayoutEffect(() => {
    const view = list.current;
    if (!view || isSelecting() || resumedList.current === listed) return;
    const watch = debugMode.enabled() && scroller.current ? (jumps.current ??= { log: new JumpLog() }) : undefined;
    if (watch && !watch.pending) {
      const sample = { before: rowPositions(scroller.current!, view.getScrollLocation().isAtBottom), reasons: new Set<string>() };
      watch.pending = sample;
      requestAnimationFrame(() => requestAnimationFrame(() => {
        watch.pending = undefined;
        const element = scroller.current;
        const shown = list.current;
        if (!element || !shown) return;
        publishJumps(watch.log, watch.log.moved(sample.before, rowPositions(element, shown.getScrollLocation().isAtBottom), [...sample.reasons].join("+"), Date.now()));
      }));
    }
    watch?.pending?.reasons.add(state.event);
    const wanted = new Set(listed.map(messageIdentity));
    for (const gone of view.data.get().filter((m) => !wanted.has(messageIdentity(m))))
      view.data.findAndDelete((m) => m === gone);
    const loaded = view.data.get();
    const existing = new Set(loaded.map(messageIdentity));
    const retained = listed.filter((m) => existing.has(messageIdentity(m)));
    if (loaded.some((m, index) => retained[index] !== m))
      view.data.map((m, index) => retained[index] ?? m);
    const first = listed.findIndex((m) => existing.has(messageIdentity(m)));
    if (first < 0) {
      if (listed.length) view.data.prepend(listed);
    } else {
      let last = first;
      const older = listed.slice(0, first);
      if (older.length) view.data.prepend(older);
      for (let index = first + 1; index < listed.length; index++) {
        if (existing.has(messageIdentity(listed[index]))) last = index;
      }
      for (let index = first + 1; index < last; index++)
        if (!existing.has(messageIdentity(listed[index]))) view.data.insert([listed[index]], index, false);
      const tail = listed.slice(last + 1);
      const own = tail.some((message) => message.role === "user" && message.author?.self !== false);
      if (tail.length)
        view.data.append(tail, ({ scrollLocation }) => !preservesViewport && (own || scrollLocation.isAtBottom)
          ? { index: "LAST", align: "end", behavior: "instant" } : false);
    }
    if (watch) publishJumps(watch.log, watch.log.changed(listed.map(messageIdentity), state.event, Date.now()));
  }, [isSelecting, listed, preservesViewport, selectionRevision]);
  // The header draws only the paging fields; deltas leave this value as it was.
  const { hasOlder, loadingOlder, olderError, hasLocalOlder, loadingGap, failedGap } = state;
  const whole = !hasOlder && !loadingOlder && !olderError && !state.gaps?.length;
  const header = useMemo(
    () => ({
      state: { hasOlder, loadingOlder, olderError, hasLocalOlder, loadingGap, failedGap },
      controller,
      branch,
      opening: circleOpening,
      whole,
    }),
    [hasOlder, loadingOlder, olderError, hasLocalOlder, loadingGap, failedGap, controller, branch, circleOpening, whole],
  );
  return (
    <History.Provider value={header}>
      {openedImage && <ImageViewer key={openedImage} files={images}
        initialIndex={Math.max(0, images.findIndex((file) => file.entryKey === openedImage))} close={closeImages}
        onShowInChat={showImageInChat} onShowInFiles={(fileId) => navigate(showInDriveURL(fileId))} readsCodes
        gapAt={(from, to) => {
          const nextSequence = to < 0 ? 0 : to >= images.length ? Infinity : images[to].historySequence;
          const gap = imageGapBetween(state.gaps ?? [], images[from]?.historySequence, nextSequence);
          if (!gap) return undefined;
          return {
            loading: state.loadingGap === gap.beforeSequence,
            failed: state.failedGap === gap.beforeSequence,
            load: () => void controller.loadGap(gap),
          };
        }}
        older={{ available: state.hasOlder, loading: state.loadingOlder, firstRow: listed[0]?.rowKey,
          error: state.olderError, load: () => void controller.loadOlder() }} />}
      {openedPhoto && <PersonPhotoViewer photo={openedPhoto} close={closePhoto} />}
      <ConfirmDialog open={!!deleteTarget} onOpenChange={(open) => { if (!open) setDeleteTarget(undefined); }}
        title={tr("conversationHistory.deleteMessage")} description={tr("conversationHistory.deleteForEveryone")}
        action={async () => {
          const row = deleteTarget && latestState.messages.find((message) => message.id === deleteTarget);
          if (row && canDelete(row)) void controller.deleteMessage(row.id).catch(() => setDeleteFailed(Date.now()));
        }} />
      {mainChat && gameLaunch?.scope === api.scope && (gameLaunch.kind === "toymix" ? toymix : familyIM?.canAsk) &&
        <MiniGameDialog key={gameLaunch.id} launch={gameLaunch} group={familyIM?.name ?? ""} api={api} close={closeGame} />}
      {reportTarget && <ContentReportDialog target={{ owner: api.owner, messageId: reportTarget }} close={() => setReportTarget(undefined)} />}
      <VStack
        className="virtual-history"
        gap={0}
        onWheelCapture={(event) => {
          visit.reveal();
          if (!isSelecting()) setSelectionPreservesViewport(false);
          if (event.deltaY !== 0) readerInteracted.current = true;
        }}
        onPointerDownCapture={(event) => {
          visit.reveal();
          if (!isSelecting()) setSelectionPreservesViewport(false);
          if (!(event.target as Element).closest("[data-sync-gap]")) readerInteracted.current = true;
        }}
        onKeyDownCapture={(event) => {
          if (
            [
              "ArrowUp",
              "ArrowDown",
              "PageUp",
              "PageDown",
              "Home",
              "End",
            ].includes(event.key)
          ) {
            visit.reveal();
            if (!isSelecting()) setSelectionPreservesViewport(false);
            readerInteracted.current = true;
          }
        }}
        role="log"
        aria-label={tr("conversationHistory.messages")}
        aria-live="polite"
        aria-busy={context.working || undefined}
        data-loaded-messages={state.messages.length}
      >
        <VirtuosoMessageList<HistoryMessage, MessageContext>
          ref={list}
          data={seed.current}
          onScrollElementChange={bindScroller}
          context={context}
          computeItemKey={messageKey}
          itemIdentity={messageIdentity}
          estimateHeight={estimatedMessageHeight}
          ItemContent={MessageRow}
          itemAnchorSelector="[data-message-id]"
          Header={HistoryHeader}
          Footer={HistoryBottomSpace}
          onScroll={onScroll}
          onUnreadCountChange={setUnread}
          countsAsUnread={countsAsHistoryUnread}
          increaseViewportBy={HISTORY_OVERSCAN}
          followMeasuredBottom
          preserveScrollPosition={preservesViewport}
          selectionPaused={selectionPaused}
        />
        {mentionTarget && !forward?.selecting && <MentionJumpButton jump={() => jumpToMention(mentionTarget)} />}
        {deleteFailed && (
          <HStack className="history-jump history-notice" hAlign="center" data-raised={!atBottom || undefined}>
            <small role="alert">{tr("conversationHistory.couldNotDelete")}</small>
          </HStack>
        )}
        {!atBottom && (
          <HStack className="history-jump" hAlign="center">
            <Button
              icon={<ArrowDown />}
              label={
                unread
                  ? tr("conversationHistory.unreadBelow", { unread })
                  : tr("conversationHistory.scrollToBottom")
              }
              isIconOnly={!unread}
              tooltip={unread ? undefined : tr("conversationHistory.scrollToBottom")}
              elevation="low"
              onClick={() => {
                visit.reveal();
                if (isSelecting()) {
                  window.getSelection()?.removeAllRanges();
                  return;
                }
                setSelectionPreservesViewport(false);
                list.current?.scrollToItem({
                  index: "LAST",
                  align: "end",
                  behavior: "auto",
                });
              }}
            />
          </HStack>
        )}
      </VStack>
    </History.Provider>
  );
}

const HISTORY_OVERSCAN = 1600;

function MessageRow({ data, context }: ItemContentProps<HistoryMessage, MessageContext>) {
  const history = useContext(History)!;
  const gap = data.gap;
  if (gap) {
    const { loadingOlder, loadingGap, failedGap } = history.state;
    return <HStack className="history-page-control chat-content-width" data-sync-gap={gap.beforeSequence} hAlign="center" padding={3}>
      <Button variant="ghost" isDisabled={loadingOlder}
        label={tr(loadingGap === gap.beforeSequence ? "conversationHistory.loadingEarlierMessages" :
          failedGap === gap.beforeSequence ? "conversationHistory.retryEarlierMessages" : "conversationHistory.loadEarlierMessages")}
        onClick={() => void history.controller.loadGap(gap)} />
    </HStack>;
  }
  if (data.role === "system") return <GroupEventLine message={data} agent={context.name} newMessages={context.unreadFrom === data.id} />;
  return (
    <ChatFileMessage.Provider value={history.controller.historyPath === "/conversation" && !data.unplaced ? data.id : undefined}>
      <MessageContent
        data={data}
        context={context}
        newMessages={!data.placeholder && context.unreadFrom === data.id}
      />
    </ChatFileMessage.Provider>
  );
}

const MessageContent = memo(function MessageContent({
  data: message,
  context,
  newMessages,
}: ItemContentProps<HistoryMessage, MessageContext> & { newMessages?: boolean }) {
  const { name, onReply } = context;
  const navigate = useNavigate();
  const debug = useDebugMode();
  const timeLabel = message.timeLabel;
  const outgoing = message.outgoing;
  const isUser = message.role === "user";
  const result = !message.unplaced && !message.placeholder ? taskResultLink(message) : undefined;
  const widgetsDisabled = context.uiDisabled || !!result;
  const driveFile = isUser ? messageDriveFile(message.parts) : undefined;
  const voice = isUser ? messageVoice(message.parts) : undefined;
  const voiceTextOpen = useVoiceTextOpen(message.rowKey);
  const shownText = voice ? "" : isUser ? message.text || outgoing?.delivery.text || "" : message.text;
  // Widgets are blocks in the reply's text (contracts/reply-parts.md, Widgets).
  const widgetHost = useMemo<WidgetHost | undefined>(
    () =>
      isUser
        ? undefined
        : { disabled: widgetsDisabled, onAction: context.onUIAction },
    [isUser, widgetsDisabled, context.onUIAction],
  );
  const { groupReplyLinks } = context;
  const sendGroupReplyLink = groupReplyLinks?.send;
  const onGroupReplyLink = useCallback(
    (label: string) => sendGroupReplyLink?.(message.id, message.text, label),
    [sendGroupReplyLink, message.id, message.text],
  );
  const onReplyLink = groupReplyLinks
    ? offersReplyLinks(message) && !groupReplyLinks.used.has(message.id) ? onGroupReplyLink : undefined
    : context.replyLinks === message.id ? context.onReplyLink : undefined;
  const inProgress = !isUser && !!message.replyOpen;
  const status =
    message.status === "failed"
      ? (replyErrorNotice(message.replyError) ?? tr("conversationHistory.replyFailed"))
      : message.status === "cancelled"
        ? tr("conversationHistory.replyStopped")
        : !inProgress
          ? undefined
          : replyActivity(message, message.status === "reconnecting" ? tr("chat.reconnecting") : undefined);
  const date = messageDate(message.createdAt);
  const time = date && (
    <time
      className="message-time"
      dateTime={message.createdAt}
      title={date.toLocaleString(interfaceLanguage())}
    >
      {date.toLocaleTimeString(interfaceLanguage(), {
        hour: "numeric",
        minute: "2-digit",
      })}
    </time>
  );
  const origin = gadgetOrigin(message);
  const group = origin || message.author?.kind === "gadget" ? undefined : context.familyIM;
  const replyToAgent = !!group && message.role === "assistant";
  const question = replyToAgent ? context.groupQuestions?.get(message.rowKey) : undefined;
  const tagged = !!group && isGroupQuestion({
    role: message.role,
    text: shownText,
    addressedTo: outgoing?.command.body.addressedTo === "agent" ? "agent" : message.addressedTo,
  });
  const call = callSession(message);
  // Events, Live sessions and Calls are lines in the conversation, not bubbles.
  const gadgetLine =
    origin?.origin === "event" || origin?.origin === "live_session" || !!call;
  const quiet = !drawsRow(message);
  // Someone else's message: on the left with their picture and name (contracts/family.md, Others' messages on the left).
  const other = othersAuthor(message, context.access);
  const outgoingMark = outgoing && <OutgoingMark row={outgoing}
    retry={context.canRetryOutgoing?.(outgoing) === false ? undefined : context.retryOutgoing}
    dismiss={context.dismissOutgoing} withoutFile={context.sendWithoutFile} />;
  const markOnParts = !(isUser && (message.sticker || shownText || voice));
  const forward = context.forward;
  const entry = forward && !message.gap ? context.forwardEntry?.(message) : undefined;
  const forwardable = !!entry && isSelectable(entry.item);
  const forwardMark = forward?.selecting ? { selectable: forwardable, selected: forward.selected.has(message.id) } : undefined;
  return (
    <VStack
      className="virtual-message-row chat-content-width"
      gap={0}
      data-time-label={!!timeLabel || undefined}
      data-quiet={quiet || undefined}
    >
      {newMessages && (
        <HStack
          className="message-day new-messages"
          role="separator"
          aria-label={tr("conversationHistory.newMessages")}
          gap={3}
          vAlign="center"
          data-new-messages
        >
          <span>{tr("conversationHistory.newMessages")}</span>
        </HStack>
      )}
      {timeLabel && (
        <HStack
          className="time-label"
          role="heading"
          aria-level={3}
          hAlign="center"
        >
          <time dateTime={message.createdAt}>{timeLabel}</time>
        </HStack>
      )}
      {quiet ? null : <ForwardRowFrame mark={forwardMark} label={entry?.item.text || entry?.item.fileNames.join(", ") || ""}
        onToggle={() => entry && forward?.toggle(entry)}>{driveFile?.change && group ? (
        <VStack as="article" gap={0} data-message-id={message.id} data-row-key={message.rowKey} data-sequence={message.sequence}>
          <DriveChatFile file={driveFile} author={other?.name} />
        </VStack>
      ) : call ? (
        <SessionLine
          message={message}
          label={callLabel(call.startedAt, call.endedAt)}
          lines={call.transcript.map((line) => callTranscriptLine(line, context.gadgetName ?? name))}
        />
      ) : gadgetLine && origin ? (
        <GadgetLine
          message={message}
          origin={origin}
          date={date}
          gadgetName={context.gadgetName}
        />
      ) : (
        <HStack
          className={`message ${other ? "other" : isUser ? "user" : "agent"}${replyToAgent ? " group-agent-reply" : ""}`}
          gap={2}
          vAlign="start"
          as="article"
          data-message-id={message.id}
          data-row-key={message.rowKey}
          data-image-reveal={context.highlighted === message.rowKey || undefined}
          data-mentions-me={(!!group && (!!other || !isUser) && mentionsReader(message)) || undefined}
          data-sequence={message.unplaced ? undefined : message.sequence}
          aria-busy={deliveryPresentation(outgoing?.delivery) === "indicator" || undefined}
          aria-label={
            isUser
              ? other
                ? tr("conversationHistory.nameSMessage", { name: other.name })
                : tr("conversationHistory.yourMessage")
              : tr("conversationHistory.valueSReply", { value: context.gadget ? gadgetLabel(context.gadgetName) : name })
          }
        >
          {other && <MentionableFace mention={forward?.selecting ? undefined : context.familyIM?.mention}
            person={other.kind === "member" && message.author?.userId ? { userId: message.author.userId, name: other.name } : undefined}>
            <AuthorFace author={other} open={forward?.selecting ? undefined : context.openPhoto} />
          </MentionableFace>}
          <VStack className="message-main" gap={isUser ? 1 : 2}>
            {other && <small className="message-author">{other.name}</small>}
            {context.familyIM && !isUser && <HStack className="group-reply-header" gap={2} vAlign="center">
              <PersonalAgentAvatar size="sm" />
              <small className="message-author">{name}</small>
              {replyToAgent && <small className="group-ask-badge">{tr("groupAsk.ai")}</small>}
            </HStack>}
            {question && <MessageQuote quote={question} />}
            {tagged && <small className="group-ask-badge">{tr("groupAsk.tag")}</small>}
            <MessageActionSurface
              message={message}
              onReply={onReply}
              replyToAgent={replyToAgent}
              askGroupAgent={group?.canAsk && isUser}
              onDelete={context.canDelete?.(message) ? () => context.requestDelete?.(message) : undefined}
              onForward={forwardable && entry && !forward?.selecting ? () => forward?.open([entry]) : undefined}
              onSelectMessages={forwardable && entry && !forward?.selecting ? () => forward?.start(entry) : undefined}
              onReport={context.canReport?.(message) ? () => context.requestReport?.(message) : undefined}
              imageActions={!!context.openImage}
              onShowInFiles={navigate}
              voiceText={voice && (message.text || !outgoing) ? { open: voiceTextOpen, toggle: () => toggleVoiceText(message.rowKey) } : undefined}
            >
              <VStack className="message-body" gap={3}>
                {driveFile && !driveFile.change && <DriveChatFile file={driveFile} />}
                {message.body === "unavailable" && !hasMessageContent(message) && !message.sticker &&
                  <small className="muted">{tr("conversationHistory.messageUnavailable")}</small>}
                {isUser && message.sticker ? (
                  <OutgoingAnchor mark={outgoingMark}><StickerMessage id={message.sticker} emoji={message.text} /></OutgoingAnchor>
                ) : shownText &&
                  (isUser ? (
                    <GameAction message={message} open={context.openGame}
                      group={!driveFile && !message.placeholder && !message.unplaced ? group?.name : undefined}
                      toymix={context.toymix && !origin && !driveFile && !message.placeholder && !message.unplaced && !forward?.selecting}
                      disabled={!group?.canAsk || !!forward?.selecting}>
                      <OutgoingAnchor mark={outgoingMark}><MessageText text={shownText} mentions={message.mentions?.map((mention) => mention.name)} /></OutgoingAnchor>
                    </GameAction>
                  ) : (
                    <Markdown
                      text={message.text}
                      reply
                      mapMessageID={message.status === "completed" ? message.id : undefined}
                      linkPhones={message.status === "completed"}
                      onReplyLink={onReplyLink}
                      replyLinksDisabled={groupReplyLinks?.disabled}
                      widgets={widgetHost}
                    />
                  ))}
                {voice && <VoiceNote item={() => context.voiceNote(message)} durationMs={voice.durationMs} words={voiceWords(message)}
                  mentions={message.mentions?.map((mention) => mention.name)}
                  unsent={outgoing?.delivery.phase === "failed" ? outgoing.command.voice?.id : undefined}
                  mark={outgoingMark ? (bubble) => <OutgoingAnchor mark={outgoingMark}>{bubble}</OutgoingAnchor> : undefined} />}
                <OutgoingAnchor mark={markOnParts ? outgoingMark : undefined}
                  first={deliveredMedia(message).length ? "image" : "file"}>
                  <MessageParts message={message} alignEnd={isUser && !other}
                    onOpenImage={context.openImage && ((file) => context.openImage?.(message.rowKey, file.fileId))} />
                </OutgoingAnchor>
                {message.role === "assistant" && (
                  <>
                    <BrowserCards
                      cards={browserCards(message.parts)}
                      onSignIn={
                        context.replyLinks === message.id
                          ? context.onReplyLink
                          : undefined
                      }
                    />
                  </>
                )}
              </VStack>
            </MessageActionSurface>
            {outgoing && <OutgoingTaskLink row={outgoing} />}
            {debug && isUser && !other && (() => {
              const line = outgoingTraceLine(message.trace, outgoing?.delivery.clientId ?? message.clientMessageId);
              return line && <HStack hAlign="end"><TraceLine {...line} /></HStack>;
            })()}
            {(origin?.origin === "voice" || origin?.origin === "spoken") && (
              <HStack
                className="gadget-caption"
                gap={1}
                vAlign="center"
                hAlign={isUser && !other ? "end" : "start"}
              >
                {origin.origin === "voice" ? (
                  <Mic aria-hidden="true" />
                ) : (
                  <Volume2 aria-hidden="true" />
                )}
                <small>
                  {origin.origin === "voice"
                    ? voiceCaption(context.gadgetName)
                    : spokenCaption()}
                </small>
              </HStack>
            )}
            {!isUser && !message.placeholder && <MessageDeviceRequests messageId={message.id} />}
            {result && context.openTaskResult && (
              <Button
                className="task-result-link"
                variant="ghost"
                size="sm"
                icon={result.scheduled ? <Clock size="var(--spacing-4)" /> : <SquareCheckBig size="var(--spacing-4)" />}
                label={result.title}
                endContent={<ChevronRight size="var(--spacing-3)" />}
                aria-label={`${tr(result.scheduled ? "tasks.trigger" : "gadgets.task")} · ${result.title} · ${tr("outgoingMessages.openTask")}`}
                tooltip={tr("outgoingMessages.openTask")}
                onClick={() => context.openTaskResult?.(result.taskId)}
              />
            )}
            {!isUser && message.text.trim() && !inProgress && message.status === "completed" ? (
              <ReplyActions
                message={message}
                onReply={onReply && (replyToAgent ? (text) => onReply(text, true) : onReply)}
                branch={context.branchable}
              >
                {time}
              </ReplyActions>
            ) : !isUser && !result ? (
              <HStack className="message-actions reply-footer" vAlign="center">
                {status && <HStack
                  className={`message-status${message.status === "failed" ? " attention" : ""}`}
                  gap={2}
                  vAlign="center"
                  role="status"
                >
                  <i
                    className={`status-dot${inProgress ? " pulse" : ""}`}
                    aria-hidden="true"
                  />
                  <small className={inProgress ? "shimmer" : undefined}>
                    {status}
                  </small>
                </HStack>}
                {debug && !inProgress && message.trace && <TraceLine {...traceLine(message.trace)} />}
              </HStack>
            ) : message.text.trim() ? (
              <HStack
                className="message-actions"
                gap={2}
                vAlign="center"
                hAlign={!other ? "end" : "start"}
              >
                {time}
                {!message.sticker && !!messageWords(message) && (
                  <CopyText
                    text={messageWords(message)}
                    label={tr("conversationHistory.copyMessage")}
                    compact
                  />
                )}
              </HStack>
            ) : null}
          </VStack>
          {isUser && !other && message.author?.self !== false && <PersonAvatar {...context.own} size={36} />}
        </HStack>
      )}</ForwardRowFrame>}
      {!quiet && !forward?.selecting && context.usageNote && context.usageNoteReply === message.id && message.status === "completed" &&
        <UsageNoteCard {...context.usageNote} />}
    </VStack>
  );
});

function OutgoingAnchor({ mark, first, children }: { mark?: ReactNode; first?: "image" | "file"; children: ReactNode }) {
  if (!mark) return <>{children}</>;
  return <span className="outgoing-anchor" data-first={first}>{children}{mark}</span>;
}

function AuthorFace({ author, open }: { author: OthersAuthor; open?: (photo: PersonPhoto) => void }) {
  if (author.kind === "gadget") return (
    <span className="person-face message-face" aria-hidden="true">
      <Waypoints strokeWidth={1.75} aria-hidden="true" />
    </span>
  );
  const { name, imageUrl } = author;
  const face = <PersonAvatar name={name} imageUrl={imageUrl} size={36} />;
  return open && imageUrl ? (
    <ClickableCard className="message-face-open" label={tr("deliveredImageGallery.openImageValueTotalName", { value: 1, total: 1, name })}
      variant="transparent" padding={0} width={36} height={36} onClick={() => open({ name, url: imageUrl })}>
      {face}
    </ClickableCard>
  ) : face;
}

/** A gadget event or Live session: a centered, muted line between the messages. */
function GadgetLine({
  message,
  origin,
  date,
  gadgetName,
}: {
  message: Message;
  origin: GadgetOrigin;
  date?: Date;
  gadgetName?: string;
}) {
  if (origin.origin === "event") {
    const time = date ? eventTime(date) : "";
    return (
      <HStack
        className="message-day gadget-event"
        gap={3}
        vAlign="center"
        as="article"
        data-message-id={message.id}
        data-sequence={message.sequence}
        aria-label={eventAccessibleLabel(gadgetName, origin.label, time)}
      >
        <span aria-hidden="true">
          {time ? tr("conversationHistory.timeLabel", { time, label: origin.label }) : origin.label}
        </span>
      </HStack>
    );
  }
  if (origin.origin !== "live_session") return null;
  return (
    <SessionLine
      message={message}
      label={liveLabel(origin.startedAt, origin.endedAt)}
      lines={origin.transcript.map((line) => transcriptLine(line, gadgetName))}
    />
  );
}

/** A finished Live or Call: `{label}` with a chevron that opens its transcript. */
function SessionLine({
  message,
  label,
  lines,
}: {
  message: Message;
  label: string;
  lines: string[];
}) {
  const [open, setOpen] = useState(false);
  return (
    <VStack
      className="gadget-live"
      gap={2}
      as="article"
      data-message-id={message.id}
      data-sequence={message.sequence}
    >
      <button
        type="button"
        className="message-day gadget-live-toggle"
        aria-expanded={open}
        onClick={() => setOpen(!open)}
      >
        <span>{label}</span>
        <ChevronRight aria-hidden="true" />
      </button>
      {open && (
        <VStack className="gadget-live-transcript" gap={1}>
          {lines.map((line, index) => (
            <p key={index} dir="auto">
              {line}
            </p>
          ))}
        </VStack>
      )}
    </VStack>
  );
}
