import {
  createContext,
  memo,
  useCallback,
  useContext,
  useEffect,
  useMemo,
  useRef,
  useState,
  type ReactNode,
} from "react";
import { ArrowDown } from "lucide-react";
import { VStack, HStack, Button } from "./ui";
import { ImpoMark } from "./ImpoMark";
import { PersonalAgentAvatar } from "./PersonalAgentAvatar";
import { avatarURL } from "./personal-agent";
import { Markdown, MessageParts, CopyText } from "./content";
import { replyActivity } from "./reply-activity";
import { GeneratedUICards } from "./GeneratedUICards";
import { BrowserCards } from "./PersonalBrowser";
import { browserCards } from "./api/browser";
import { messageDate, messageDaySeparator } from "./message-time";
import { useMessageCalendar } from "./use-message-calendar";
import { terminal, type Message, type Profile } from "./api/types";
import { MessageDeviceRequests } from "./DeviceRecoveries";
import type {
  ConversationController,
  ConversationState,
} from "./api/conversation";
import {
  VirtuosoMessageList,
  useVirtuosoMethods,
  type VirtuosoMessageListMethods,
  type ItemContentProps,
  type ListScrollLocation,
} from "./chat-message-list/VirtuosoMessageList";

/** The agent's small mark: the chosen avatar, or the full-colour Impo mark on its paper tile. */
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
  calendar: Date;
  name: string;
  profile?: Profile;
  working: boolean;
  uiDisabled: boolean;
  onUIAction: (text: string) => void;
};
type HistoryContext = {
  state: ConversationState;
  controller: ConversationController;
};
const History = createContext<HistoryContext | null>(null);
function HistoryHeader() {
  const history = useContext(History)!;
  const { state, controller } = history;
  if (!state.hasOlder && !state.olderError) return null;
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
  state,
  controller,
  name,
  profile,
  uiDisabled,
  onUIAction,
}: HistoryContext & {
  name: string;
  profile?: Profile;
  uiDisabled: boolean;
  onUIAction: (text: string) => void;
}) {
  const list =
    useRef<VirtuosoMessageListMethods<Message, MessageContext>>(null);
  const seed = useRef(state.messages);
  const readyForOlder = useRef(false);
  const readerInteracted = useRef(false);
  const [atBottom, setAtBottom] = useState(true);
  const [following, setFollowing] = useState(true);
  const [unread, setUnread] = useState(0);
  const calendar = useMessageCalendar();
  const context = useMemo(
    () => ({
      calendar,
      name,
      profile,
      working: state.active.length > 0,
      uiDisabled,
      onUIAction,
    }),
    [calendar, name, profile, state.active.length, uiDisabled, onUIAction],
  );
  const onScroll = useCallback(
    (location: ListScrollLocation) => {
      setAtBottom(location.isAtBottom);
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
    [controller, state.hasOlder, state.loadingOlder, state.olderError],
  );
  useEffect(() => {
    const view = list.current;
    if (!view) return;
    const loaded = view.data.get();
    const existing = new Set(loaded.map((m) => m.id));
    // Authoritative sequence numbers can reorder optimistic messages when
    // another client submits at the same time.
    const retained = state.messages.filter((m) => existing.has(m.id));
    if (loaded.some((m, index) => retained[index] !== m))
      view.data.map((m, index) => retained[index] ?? m);
    const missing = state.messages.filter((m) => !existing.has(m.id));
    const oldest = retained[0]?.sequence ?? Infinity;
    const older = missing.filter((m) => m.sequence < oldest);
    if (older.length) view.data.prepend(older);
    for (const message of missing) {
      if (message.sequence < oldest) continue;
      const current = view.data.get();
      const index = current.findIndex((m) => m.sequence > message.sequence);
      if (index < 0)
        view.data.append(
          [message],
          ({ scrollLocation }) => scrollLocation.isAtBottom,
        );
      else view.data.insert([message], index, false);
    }
  }, [state.messages]);
  return (
    <History.Provider value={{ state, controller }}>
      <VStack
        className="virtual-history"
        gap={0}
        onWheelCapture={(event) => {
          if (event.deltaY < 0) readerInteracted.current = true;
        }}
        onPointerDownCapture={() => {
          readerInteracted.current = true;
        }}
        onKeyDownCapture={(event) => {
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
          data={{ data: seed.current }}
          context={context}
          computeItemKey={messageKey}
          ItemContent={MessageRow}
          itemAnchorSelector="[data-message-id]"
          Header={HistoryHeader}
          onScroll={onScroll}
          onUnreadCountChange={setUnread}
          increaseViewportBy={8192}
          stickToBottom={context.working && following}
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
}: Pick<
  ItemContentProps<Message, MessageContext>,
  "data" | "context" | "prevData" | "nextData"
> & { dayKey?: string; dayLabel?: string }) {
  const { name, working, profile } = context;
  const isUser = message.role === "user";
  const inProgress = !isUser && !terminal(message.status);
  const status =
    message.status === "failed"
      ? "Reply failed"
      : message.status === "cancelled"
        ? "Reply stopped"
        : message.status === "reconnecting"
          ? "Reconnecting…"
          : inProgress
            ? replyActivity(message)
            : undefined;
  const date = messageDate(message.createdAt);
  const showDay = !!dayKey;
  return (
    <VStack
      className="virtual-message-row chat-content-width"
      gap={0}
      data-turn-start={(isUser && !!prevData && !showDay) || undefined}
      data-last-message={!nextData || undefined}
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
      <HStack
        className={`message ${isUser ? "user" : "agent"}`}
        gap={2}
        vAlign="start"
        as="article"
        data-message-id={message.id}
        data-sequence={message.sequence}
        aria-label={isUser ? "Your message" : `${name}'s reply`}
      >
        <VStack className="message-main" gap={isUser ? 1 : 2}>
          {!isUser && (!prevData || prevData.role === "user") && (
            <HStack
              className="message-identity"
              gap={2}
              vAlign="center"
              aria-hidden="true"
            >
              <AgentMark profile={profile} />
              <b>{name}</b>
            </HStack>
          )}
          <VStack className="message-body" gap={3}>
            {message.text &&
              (isUser ? (
                <p className="user-text" dir="auto">
                  {message.text}
                </p>
              ) : (
                <Markdown text={message.text} />
              ))}
            <MessageParts message={message} />
            {message.role === "assistant" && (
              <>
                <GeneratedUICards
                  parts={message.parts}
                  disabled={context.uiDisabled}
                  onAction={context.onUIAction}
                />
                <BrowserCards cards={browserCards(message.parts)} />
              </>
            )}
          </VStack>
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
              <small>{status}</small>
            </HStack>
          )}
          {!isUser && <MessageDeviceRequests messageId={message.id} />}
          {message.text.trim() && !inProgress && (
            <HStack
              className="message-actions"
              gap={2}
              vAlign="center"
              hAlign={isUser ? "end" : "start"}
            >
              {!isUser && (
                <CopyText text={message.text} label="Copy response" compact />
              )}
              {date && (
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
              )}
              {isUser && (
                <CopyText text={message.text} label="Copy message" compact />
              )}
            </HStack>
          )}
        </VStack>
      </HStack>
      {working && isUser && !nextData && (
        <HStack
          className="message-status"
          gap={2}
          vAlign="center"
          role="status"
        >
          <i className="status-dot pulse" aria-hidden="true" />
          <small>Thinking…</small>
        </HStack>
      )}
    </VStack>
  );
});
