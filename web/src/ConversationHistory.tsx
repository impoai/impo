import { OutgoingRows, OutgoingSending, OutgoingStatus, outgoingForMessage } from "./OutgoingMessages";
import { deliveryPresentation, replyAwaited } from "./outgoing-presentation";
import { displayOrder, splitAfterOutgoing } from "./outgoing-order";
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
  type MouseEvent as ReactMouseEvent,
} from "react";
import { ArrowDown, ChevronRight, Copy, Mic, Quote, TextCursor, Volume2, Waypoints } from "lucide-react";
import { ContextMenu } from "@astryxdesign/core/ContextMenu";
import { VStack, HStack, Button, Dialog, DialogBody, DialogHeader } from "./ui";
import { ImpoMark } from "./ImpoMark";
import { PersonalAgentAvatar } from "./PersonalAgentAvatar";
import { avatarURL } from "./personal-agent";
import { Markdown, MessageParts, CopyText } from "./content";
import { ReplyActions } from "./ReplyActions";
import { replyActivity } from "./reply-activity";
import { replyLinksAsLabels, replyLinksMessage } from "./reply-parts";
import type { WidgetHost } from "./Widget";
import { BrowserCards } from "./PersonalBrowser";
import { browserCards } from "./api/browser";
import { messageDate, messageDaySeparator } from "./message-time";
import {
  eventAccessibleLabel,
  eventTime,
  gadgetLabel,
  gadgetOrigin,
  liveLabel,
  quietReply,
  unstartedReply,
  spokenCaption,
  transcriptLine,
  voiceCaption,
  type GadgetOrigin,
} from "./gadget-conversation";
import { othersAuthor, type OthersAuthor } from "./family";
import { PersonAvatar } from "./FamilyContext";
import { callLabel, callSession, callTranscriptLine } from "./call-session";
import { useMessageCalendar } from "./use-message-calendar";
import { openingAnchor, readThrough, sessionUnread } from "./read-state-logic";
import { keepsBottom, type HistorySizes } from "./history-bottom";
import { onAttentionChange } from "./attention";
import { usePageVisit, useVisitSnapshot } from "./page-visits";
import { usePageFrame, usePageWork } from "./page-activity";
import { record, terminal, type Branch, type Message, type Profile } from "./api/types";
import { BranchHeader } from "./BranchHeader";
import { MessageDeviceRequests } from "./DeviceRecoveries";
import type {
  ConversationController,
  ConversationState,
} from "./api/conversation";
import { countsAsUnread, type ConversationFeed } from "./conversation-view";
import {
  VirtuosoMessageList,
  useVirtuosoMethods,
  type VirtuosoMessageListMethods,
  type ItemContentProps,
  type ListScrollLocation,
} from "./chat-message-list/VirtuosoMessageList";

/** The chosen look, defaulting to the Impo tile; unavailable device photos retain the in-app mark. */
export function AgentMark({ profile }: { profile?: Profile }) {
  return avatarURL(profile?.avatarIndex) ? (
    <PersonalAgentAvatar profile={profile} size="sm" />
  ) : (
    <span className="brand-mark agent-mark">
      <ImpoMark />
    </span>
  );
}

export function ConversationLayout({
  children,
  composer,
}: {
  children: ReactNode;
  composer: ReactNode;
}) {
  return (
    <VStack className="chat-layout virtual-chat-layout" gap={0}>
      <VStack className="chat-history-region" gap={0}>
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

type MessageContext = {
  outgoing: OutgoingCommand[];
  retryOutgoing: (row: OutgoingCommand) => void;
  dismissOutgoing?: (row: OutgoingCommand) => void;
  calendar: Date;
  name: string;
  /** A gadget's standing conversation: accessible reply labels identify the gadget. */
  gadget: boolean;
  /** The gadget whose standing conversation this is, when known. */
  gadgetName?: string;
  /** A shared gadget's conversation: others' typed messages are on the left (contracts/gadget-sharing.md). */
  access?: ConversationState["access"];
  working: boolean;
  pendingBelow: boolean;
  uiDisabled: boolean;
  onUIAction: (text: string) => void;
  onReply?: (text: string) => void;
  /** Main Chat: finished replies offer Branch (contracts/branches.md). */
  branchable: boolean;
  /** The one reply whose reply links send, and how they send. */
  replyLinks?: string;
  onReplyLink: (label: string) => void;
  /** The first unread agent message, under a "New messages" separator (contracts/read-state.md). */
  unreadFrom?: string;
  familyIM?: { profile?: Profile };
};
type HistoryContext = {
  localOutgoing: OutgoingCommand[];
  held: Message[];
  messages: MessageContext;
  retryOutgoing: (row: OutgoingCommand) => void;
  dismissOutgoing?: (row: OutgoingCommand) => void;
  state: Pick<ConversationState, "hasOlder" | "loadingOlder" | "olderError">;
  controller: ConversationController;
  branch?: Branch;
  footer: (element: HTMLElement | null) => void;
};
const History = createContext<HistoryContext | null>(null);
function HistoryFooter() {
  const value = useContext(History)!;
  const { held, messages } = value;
  const replying = held.some((message) => message.role !== "user" && !terminal(message.status));
  return (
    <div ref={value.footer}>
      <OutgoingRows rows={value.localOutgoing} retry={value.retryOutgoing} dismiss={value.dismissOutgoing} />
      {held.map((message, index) => (
        <MessageContent
          key={message.id}
          data={message}
          context={{ ...messages, pendingBelow: false }}
          prevData={held[index - 1]}
          nextData={held[index + 1]}
        />
      ))}
      {replyAwaited(messages.working, value.localOutgoing) && messages.pendingBelow && !held.length && !replying && <ThinkingLine />}
    </div>
  );
}
function HistoryHeader() {
  const history = useContext(History)!;
  const { state, controller, branch } = history;
  // The branch header is the top of the history, so it waits for the first page.
  if (!state.hasOlder && !state.olderError)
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
            ? "Loading earlier messages…"
            : state.olderError
              ? "Retry earlier messages"
              : "Load earlier messages"
        }
        isDisabled={state.loadingOlder}
        onClick={() => void controller.loadOlder()}
      />
    </VStack>
  );
}
const messageKey = ({ data }: { data: Message }) => data.id;

/** Adapts Impo's authoritative message state to Rebyte's incremental list API. */
export function ConversationHistory({
  feed,
  controller,
  name,
  gadgetName,
  uiDisabled,
  onUIAction,
  onReply,
  readPosition,
  onRead,
  branchable = false,
  branch,
  familyIM,
  outgoing = [], retryOutgoing = () => {}, dismissOutgoing,
}: {
  /** The conversation state; this list is the one component that reads every delta. */
  outgoing?: OutgoingCommand[];
  retryOutgoing?: (row: OutgoingCommand) => void;
  dismissOutgoing?: (row: OutgoingCommand) => void;
  feed: ConversationFeed;
  controller: ConversationController;
  name: string;
  gadgetName?: string;
  uiDisabled: boolean;
  onUIAction: (text: string) => void;
  onReply?: (text: string) => void;
  readPosition?: number | null;
  onRead?: (sequence: number, coversNewest: boolean) => void;
  branchable?: boolean;
  /** A branch's header above its first message (contracts/branches.md). */
  branch?: Branch;
  familyIM?: { profile?: Profile };
}) {
  const state = useSyncExternalStore(feed.subscribe, feed.get);
  const list =
    useRef<VirtuosoMessageListMethods<Message, MessageContext>>(null);
  const [opening] = useState(() =>
    typeof readPosition === "number"
      ? {
          position: readPosition,
          anchor: openingAnchor(
            state.messages,
            readPosition,
            state.hasOlder,
            0,
            !!state.catchingUp,
          ),
        }
      : undefined,
  );
  const visit = usePageVisit();
  const readFrom = useVisitSnapshot(
    typeof readPosition === "number" ? readPosition : undefined,
  );
  const [unreadFrom, setUnreadFrom] = useState(
    opening?.anchor.kind === "message" ? opening.anchor.id : undefined,
  );
  const [anchored, setAnchored] = useState(
    readPosition === undefined || opening?.anchor.kind === "bottom",
  );
  const anchoredRef = useRef(anchored);
  anchoredRef.current = anchored;
  const olderPages = useRef(0);
  useLayoutEffect(() => {
    olderPages.current = 0;
    if (visit.returning) {
      setUnreadFrom(undefined);
      setAnchored(true);
    }
  }, [visit.generation]);
  const [olderTick, setOlderTick] = useState(0);
  const seed = useRef<{
    data: Message[];
    scrollModifier?: {
      type: "item-location";
      location: { index: number; align: "start"; behavior: "auto" };
    };
  }>({
    data: state.messages,
    ...(opening?.anchor.kind === "message"
      ? {
          scrollModifier: {
            type: "item-location",
            location: {
              index: opening.anchor.index,
              align: "start",
              behavior: "auto",
            },
          },
        }
      : {}),
  });
  const scroller = useRef<HTMLElement | null>(null);
  const [scrollerElement, setScrollerElement] = useState<HTMLElement | null>(
    null,
  );
  const [footerElement, setFooterElement] = useState<HTMLElement | null>(null);
  const atBottomNow = useRef(false);
  const keepsViewport = useRef(false);
  const messagesRef = useRef(state.messages);
  messagesRef.current = state.messages;
  const readFrame = usePageFrame();
  const pageWork = usePageWork();
  // Sends the highest finished sequence that is on screen, once the opening position is settled.
  const reportRead = useCallback(() => {
    if (!onRead) return;
    readFrame(() => {
      const element = scroller.current;
      if (!anchoredRef.current || !element) return;
      const box = element.getBoundingClientRect();
      const seen: number[] = [];
      for (const row of element.querySelectorAll<HTMLElement>(
        "[data-sequence]",
      )) {
        const rect = row.getBoundingClientRect();
        if (rect.bottom > box.top && rect.top < box.bottom)
          seen.push(Number(row.dataset.sequence));
      }
      const read = readThrough(messagesRef.current, seen);
      if (read) onRead(read, !sessionUnread(messagesRef.current, read));
    });
  }, [onRead, readFrame]);
  const readyForOlder = useRef(false);
  const readerInteracted = useRef(false);
  const [atBottom, setAtBottom] = useState(true);
  const [following, setFollowing] = useState(true);
  const [unread, setUnread] = useState(0);
  const calendar = useMessageCalendar();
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
  // Without the gadget's record, its history parts still mark the conversation as a gadget's.
  const gadget =
    gadgetName !== undefined || state.messages.some((m) => !!gadgetOrigin(m));
  const localOutgoing = useMemo(
    () => outgoing.filter((row) => !state.messages.some((message) => outgoingForMessage([row], message))),
    [outgoing, state.messages],
  );
  const heldAfter = useRef(new Map<string, number>());
  const inFlight = localOutgoing.filter((row) => row.delivery.phase !== "failed");
  const latestSequence = state.messages.at(-1)?.sequence ?? -Infinity;
  for (const id of [...heldAfter.current.keys()])
    if (!inFlight.some((row) => row.delivery.clientId === id)) heldAfter.current.delete(id);
  for (const row of inFlight)
    if (!heldAfter.current.has(row.delivery.clientId)) heldAfter.current.set(row.delivery.clientId, latestSequence);
  const holdAfter = inFlight.length
    ? Math.min(...inFlight.map((row) => heldAfter.current.get(row.delivery.clientId) ?? latestSequence))
    : undefined;
  const { listed, held } = useMemo(() => splitAfterOutgoing(state.messages.filter((message) => !unstartedReply(message)), holdAfter), [state.messages, holdAfter]);
  const pendingBelow = localOutgoing.length > 0;
  const context = useMemo(
    () => ({
      outgoing, retryOutgoing, dismissOutgoing,
      calendar,
      name,
      gadget,
      gadgetName,
      access: state.access,
      working: state.active.length > 0,
      pendingBelow,
      uiDisabled,
      onUIAction,
      onReply,
      branchable,
      replyLinks,
      onReplyLink,
      unreadFrom,
      familyIM,
    }),
    [
      outgoing, retryOutgoing, dismissOutgoing,
      pendingBelow,
      unreadFrom,
      familyIM,
      calendar,
      name,
      gadget,
      gadgetName,
      state.access,
      state.active.length,
      uiDisabled,
      onUIAction,
      onReply,
      branchable,
      replyLinks,
      onReplyLink,
    ],
  );
  const latestOutgoing = outgoing.at(-1)?.delivery;
  useEffect(() => {
    if (!latestOutgoing || !["preparing", "sending"].includes(latestOutgoing.phase) || visit.preservesViewport) return;
    setAnchored(true);
    setFollowing(true);
    const frame = requestAnimationFrame(() => {
      const element = scroller.current;
      if (element) element.scrollTop = element.scrollHeight;
    });
    return () => cancelAnimationFrame(frame);
  }, [latestOutgoing?.clientId, visit.preservesViewport]);
  keepsViewport.current = visit.preservesViewport;
  const failedOutgoing =
    latestOutgoing?.phase === "failed" ? latestOutgoing.clientId : undefined;
  useLayoutEffect(() => {
    if (!failedOutgoing || !scrollerElement) return;
    if (!atBottomNow.current || keepsViewport.current) return;
    scrollerElement.scrollTop = scrollerElement.scrollHeight;
  }, [failedOutgoing]);
  useEffect(() => {
    if (!scrollerElement || typeof ResizeObserver === "undefined") return;
    let before: HistorySizes | undefined;
    const observer = new ResizeObserver(() => {
      const now = {
        viewport: scrollerElement.clientHeight,
        footer: footerElement?.offsetHeight ?? 0,
      };
      if (!now.viewport) return;
      const known = before;
      before = now;
      if (!known || keepsViewport.current) return;
      if (!keepsBottom(scrollerElement, known, now)) return;
      scrollerElement.scrollTop = scrollerElement.scrollHeight;
      atBottomNow.current = true;
      setAtBottom(true);
    });
    observer.observe(scrollerElement);
    if (footerElement) observer.observe(footerElement);
    return () => observer.disconnect();
  }, [scrollerElement, footerElement]);
  const onScroll = useCallback(
    (location: ListScrollLocation) => {
      if (!pageWork()()) return;
      atBottomNow.current = location.isAtBottom;
      reportRead();
      setAtBottom(location.isAtBottom);
      if (visit.preservesViewport) return;
      if (location.isAtBottom) {
        readyForOlder.current = true;
        setFollowing(true);
      } else if (readyForOlder.current) setFollowing(false);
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
      reportRead,
      state.hasOlder,
      state.loadingOlder,
      state.olderError,
      pageWork,
      visit.preservesViewport,
    ],
  );
  // The position arrived after opening, or the first unread message is in older pages.
  useEffect(() => {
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
      !visit.returning && !!state.catchingUp,
    );
    if (anchor.kind === "wait") return;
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
    if (anchor.kind === "message") return setUnreadFrom(anchor.id);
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
    state.catchingUp,
    controller,
    visit.generation,
    visit.returning,
  ]);
  // Holds the separator at the top until the list settles: a prepend's anchor
  // correction can move the viewport for a while. Reading starts only afterwards.
  useEffect(() => {
    if (anchored || !unreadFrom) return;
    let frame = 0,
      stable = 0,
      raf = 0;
    const step = () => {
      const element = scroller.current;
      const separator = element?.querySelector("[data-new-messages]");
      const offset =
        element && separator
          ? separator.getBoundingClientRect().top -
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
  }, [anchored, unreadFrom]);
  useEffect(() => {
    if (!anchored) return;
    reportRead();
    return onAttentionChange(reportRead);
  }, [anchored, reportRead, state.messages]);
  useEffect(() => {
    const view = list.current;
    if (!view) return;
    const loaded = view.data.get();
    const existing = new Set(loaded.map((m) => m.id));
    // Authoritative sequence numbers can reorder optimistic messages when
    // another client submits at the same time.
    const retained = listed.filter((m) => existing.has(m.id));
    if (loaded.some((m, index) => retained[index] !== m))
      view.data.map((m, index) => retained[index] ?? m);
    const missing = listed.filter((m) => !existing.has(m.id));
    const oldest = retained[0]?.sequence ?? Infinity;
    const older = missing.filter((m) => m.sequence < oldest);
    if (older.length) view.data.prepend(older);
    for (const message of missing) {
      if (message.sequence < oldest) continue;
      const current = view.data.get();
      const index = current.findIndex((m) => displayOrder(m, message) > 0);
      // The person's own new message, typed or spoken, always comes into view with its reply.
      // In a shared gadget's conversation another person's message does not move the reader.
      const own = message.role === "user" && message.author?.self !== false;
      if (own && !visit.preservesViewport) setFollowing(true);
      if (index < 0)
        view.data.append(
          [message],
          ({ scrollLocation }) =>
            !visit.preservesViewport && (own || scrollLocation.isAtBottom),
        );
      else view.data.insert([message], index, false);
    }
  }, [listed, visit.preservesViewport]);
  // The header draws only the paging fields; deltas leave this value as it was.
  const { hasOlder, loadingOlder, olderError } = state;
  const header = useMemo(
    () => ({
      localOutgoing,
      held,
      messages: context,
      retryOutgoing, dismissOutgoing,
      state: { hasOlder, loadingOlder, olderError },
      controller,
      branch,
      footer: setFooterElement,
    }),
    [hasOlder, loadingOlder, olderError, controller, branch, localOutgoing, held, context, retryOutgoing, dismissOutgoing],
  );
  return (
    <History.Provider value={header}>
      <VStack
        className="virtual-history"
        gap={0}
        onWheelCapture={(event) => {
          visit.reveal();
          if (event.deltaY !== 0) setFollowing(false);
          if (event.deltaY < 0) readerInteracted.current = true;
        }}
        onPointerDownCapture={() => {
          visit.reveal();
          setFollowing(false);
          readerInteracted.current = true;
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
            setFollowing(false);
          }
          if (["ArrowUp", "PageUp", "Home"].includes(event.key))
            readerInteracted.current = true;
        }}
        role="log"
        aria-label="Conversation"
        aria-live="polite"
        aria-busy={context.working || undefined}
        data-loaded-messages={state.messages.length}
      >
        <VirtuosoMessageList<Message, MessageContext>
          ref={list}
          data={seed.current}
          onScrollElementChange={(element) => {
            scroller.current = element;
            if (element) setScrollerElement(element);
          }}
          context={context}
          computeItemKey={messageKey}
          ItemContent={MessageRow}
          itemAnchorSelector="[data-message-id]"
          Header={HistoryHeader}
          Footer={HistoryFooter}
          onScroll={onScroll}
          onUnreadCountChange={setUnread}
          countsAsUnread={countsAsUnread}
          increaseViewportBy={8192}
          stickToBottom={
            !visit.preservesViewport && context.working && following
          }
          preserveScrollPosition={visit.preservesViewport}
        />
        {!atBottom && (
          <HStack className="history-jump" hAlign="center">
            <Button
              icon={<ArrowDown />}
              label={
                unread
                  ? `${unread} new message${unread === 1 ? "" : "s"} below`
                  : "Latest messages"
              }
              isIconOnly={!unread}
              tooltip={unread ? undefined : "Latest messages"}
              elevation="low"
              onClick={() => {
                visit.reveal();
                setFollowing(true);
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

function MessageRow({
  data,
  context,
  prevData,
  nextData,
  index,
}: ItemContentProps<Message, MessageContext>) {
  const list = useVirtuosoMethods<Message, MessageContext>();
  const day = messageDaySeparator(list.data.get(), index, context.calendar);
  return (
    <MessageContent
      data={data}
      context={context}
      prevData={prevData}
      nextData={nextData}
      dayKey={day?.key}
      dayLabel={day?.label}
      newMessages={context.unreadFrom === data.id}
    />
  );
}

const MessageContent = memo(function MessageContent({
  data: message,
  context,
  prevData,
  nextData,
  dayKey,
  dayLabel,
  newMessages,
}: Pick<
  ItemContentProps<Message, MessageContext>,
  "data" | "context" | "prevData" | "nextData"
> & { dayKey?: string; dayLabel?: string; newMessages?: boolean }) {
  const { name, working } = context;
  const outgoing = outgoingForMessage(context.outgoing, message);
  const isUser = message.role === "user";
  const shownText = isUser ? message.text || outgoing?.delivery.text || "" : message.text;
  // Widgets are blocks in the reply's text (contracts/reply-parts.md, Widgets).
  const widgetHost = useMemo<WidgetHost | undefined>(
    () =>
      isUser
        ? undefined
        : { disabled: context.uiDisabled, onAction: context.onUIAction },
    [isUser, context.uiDisabled, context.onUIAction],
  );
  const inProgress = !isUser && !terminal(message.status);
  const status =
    message.status === "failed"
      ? message.replyError === "content_policy_violation"
        ? "The model blocked this reply after a content safety check."
        : "Reply failed"
      : message.status === "cancelled"
        ? "Reply stopped"
        : message.status === "reconnecting"
          ? "Reconnecting…"
          : inProgress
            ? replyActivity(message)
            : undefined;
  const date = messageDate(message.createdAt);
  const time = date && (
    <time
      className="message-time"
      dateTime={message.createdAt}
      title={date.toLocaleString()}
    >
      {date.toLocaleTimeString(undefined, {
        hour: "numeric",
        minute: "2-digit",
      })}
    </time>
  );
  const showDay = !!dayKey;
  const origin = gadgetOrigin(message);
  const call = callSession(message);
  // Events, Live sessions and Calls are lines in the conversation, not bubbles.
  const gadgetLine =
    origin?.origin === "event" || origin?.origin === "live_session" || !!call;
  const quiet = quietReply(message);
  // Someone else's message: on the left with their picture and name (contracts/family.md, Others' messages on the left).
  const other = othersAuthor(message, context.access);
  return (
    <VStack
      className="virtual-message-row chat-content-width"
      gap={0}
      data-turn-start={
        (isUser && !!prevData && !showDay && !newMessages && !gadgetLine) ||
        undefined
      }
      data-last-message={!nextData || undefined}
      data-quiet={quiet || undefined}
    >
      {showDay && (
        <HStack
          className="message-day"
          role="heading"
          aria-level={3}
          gap={3}
          vAlign="center"
        >
          <time dateTime={dayKey}>{dayLabel}</time>
        </HStack>
      )}
      {newMessages && (
        <HStack
          className="message-day new-messages"
          role="separator"
          aria-label="New messages"
          gap={3}
          vAlign="center"
          data-new-messages
        >
          <span>New messages</span>
        </HStack>
      )}
      {quiet ? null : call ? (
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
          className={`message ${other ? "other" : isUser ? "user" : "agent"}`}
          gap={2}
          vAlign="start"
          as="article"
          data-message-id={message.id}
          data-sequence={message.sequence}
          aria-busy={deliveryPresentation(outgoing?.delivery) === "indicator" || undefined}
          aria-label={
            isUser
              ? other
                ? `${other.name}'s message`
                : "Your message"
              : `${context.gadget ? gadgetLabel(context.gadgetName) : name}'s reply`
          }
        >
          {other && <AuthorFace author={other} />}
          {context.familyIM && !isUser && <PersonalAgentAvatar profile={context.familyIM.profile} size="sm" />}
          <VStack className="message-main" gap={isUser ? 1 : 2}>
            {other && <small className="message-author">{other.name}</small>}
            {context.familyIM && !isUser && <small className="message-author">{name}</small>}
            <MessageActionSurface message={message} onReply={context.onReply}>
              <VStack className="message-body" gap={3}>
                {shownText &&
                  (isUser ? (
                    <p className="user-text" dir="auto">
                      {shownText}
                    </p>
                  ) : (
                    <Markdown
                      text={message.text}
                      reply
                      onReplyLink={
                        context.replyLinks === message.id
                          ? context.onReplyLink
                          : undefined
                      }
                      widgets={widgetHost}
                    />
                  ))}
                <MessageParts message={message} alignEnd={isUser && !other} />
                <OutgoingSending row={outgoing} />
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
            {outgoing && <>
              <MessageParts message={{ id: message.id, parts: outgoing.command.parts?.filter((part) => part.type === "data-instant-file" && !message.parts?.some((canonical) => canonical.type === part.type && (canonical.data as { fileId?: string })?.fileId === (part.data as { fileId?: string })?.fileId)) }} alignEnd />
              <OutgoingStatus row={outgoing} retry={context.retryOutgoing} dismiss={context.dismissOutgoing} />
            </>}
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
                    : spokenCaption}
                </small>
              </HStack>
            )}
            {status && (
              <HStack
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
              </HStack>
            )}
            {!isUser && <MessageDeviceRequests messageId={message.id} />}
            {message.text.trim() &&
              !inProgress &&
              (!isUser && message.status === "completed" ? (
                <ReplyActions
                  message={message}
                  onReply={context.onReply}
                  branch={context.branchable}
                >
                  {time}
                </ReplyActions>
              ) : (
                <HStack
                  className="message-actions"
                  gap={2}
                  vAlign="center"
                  hAlign={isUser && !other ? "end" : "start"}
                >
                  {time}
                  {isUser && (
                    <CopyText
                      text={message.text}
                      label="Copy message"
                      compact
                    />
                  )}
                </HStack>
              ))}
          </VStack>
        </HStack>
      )}
      {replyAwaited(working, outgoing ? [outgoing] : []) && isUser && !nextData && !context.pendingBelow && <ThinkingLine />}
    </VStack>
  );
});

function ThinkingLine() {
  return (
    <HStack className="message-status" gap={2} vAlign="center" role="status">
      <i className="status-dot pulse" aria-hidden="true" />
      <small className="shimmer">Thinking…</small>
    </HStack>
  );
}

function MessageActionSurface({ message, onReply, children }: {
  message: Message;
  onReply?: (text: string) => void;
  children: ReactNode;
}) {
  const [selection, setSelection] = useState<string>();
  const text = useMemo(() => {
    if (message.text.trim()) {
      const text = message.role === "assistant" ? replyLinksAsLabels(message.text) : message.text;
      if (text.trim()) return text;
    }
    return (message.parts ?? []).flatMap((part) => {
      const file = record(part.data);
      return part.type === "data-instant-file" && file?.schemaVersion === 1 &&
        typeof file.fileId === "string" && typeof file.name === "string" ? [file.name] : [];
    }).join("\n");
  }, [message]);
  if (!text) return children;

  const copy = async (value: string) => {
    try { await navigator.clipboard.writeText(value); }
    catch { setSelection(value); }
  };
  const dismissSelection = (open: boolean) => { if (!open) setSelection(undefined); };
  return (
    <>
      <ContextMenu
        label="Message actions"
        data-message-context-menu=""
        presentation="adaptive"
        tabIndex={0}
        onContextMenuCapture={(event: ReactMouseEvent<HTMLDivElement>) => {
          const selected = window.getSelection();
          if (selected && !selected.isCollapsed && selected.anchorNode && selected.focusNode &&
              event.currentTarget.contains(selected.anchorNode) && event.currentTarget.contains(selected.focusNode))
            event.stopPropagation();
        }}
        onKeyDown={(event) => {
          if (event.target !== event.currentTarget ||
              (event.key !== "ContextMenu" && !(event.shiftKey && event.key === "F10"))) return;
          event.preventDefault();
          event.currentTarget.dispatchEvent(new MouseEvent("contextmenu", { bubbles: true, cancelable: true }));
        }}
        items={[
          ...(onReply ? [{ label: "Reply", icon: <Quote />, onClick: () => queueMicrotask(() => onReply(text)) }] : []),
          { label: "Copy", icon: <Copy />, onClick: () => void copy(text) },
          { label: "Select text", icon: <TextCursor />, onClick: () => setSelection(text) },
        ]}
      >
        {children}
      </ContextMenu>
      <Dialog isOpen={selection !== undefined} onOpenChange={dismissSelection}>
        <DialogHeader title="Select text" onOpenChange={dismissSelection} />
        <DialogBody>
          <p className="message-selection">{selection}</p>
          <HStack gap={2} hAlign="end">
            <Button label="Copy all" onClick={() => { if (selection !== undefined) void copy(selection); }} />
            <Button label="Done" onClick={() => setSelection(undefined)} />
          </HStack>
        </DialogBody>
      </Dialog>
    </>
  );
}

/** Someone else's 36 pt picture: a member's photo over their initials, or a gadget's icon. Decorative. */
function AuthorFace({ author }: { author: OthersAuthor }) {
  return author.kind === "gadget" ? (
    <span className="person-face message-face" aria-hidden="true">
      <Waypoints strokeWidth={1.75} aria-hidden="true" />
    </span>
  ) : (
    <PersonAvatar name={author.name} imageUrl={author.imageUrl} size={36} />
  );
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
          {time ? `${time} · ${origin.label}` : origin.label}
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
