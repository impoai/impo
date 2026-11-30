import type { ConversationState } from "./api/conversation";
import { needsMessageHydration, terminal } from "./api/types";
import type { Message } from "./api/types";
import { quietReply } from "./gadget-conversation";

/** The return-to-latest badge counts incoming agent replies, never user messages. */
export function countsAsUnread(message: Message): boolean {
  return message.role === "assistant" && !quietReply(message);
}

/**
 * The newest conversation state, for the one component that draws messages.
 * A reply changes it many times per second; the page around the list reads
 * `ConversationSummary` instead (docs/web-rendering.md).
 */
export class ConversationFeed {
  private listeners = new Set<() => void>();
  constructor(private state: ConversationState) {}
  get = () => this.state;
  set(state: ConversationState) {
    if (state === this.state) return;
    this.state = state;
    this.listeners.forEach((listener) => listener());
  }
  subscribe = (listener: () => void) => {
    this.listeners.add(listener);
    return () => {
      this.listeners.delete(listener);
    };
  };
}

/** What the chat page draws besides the messages. It changes per action, not per delta. */
export interface ConversationSummary {
  loading: boolean;
  recoveringEmpty: boolean;
  connection?: ConversationState["connection"];
  conversationId?: string;
  title?: string;
  /** Active submission ids, joined: equal strings mean the same runs. */
  active: string;
  working: boolean;
  hasMessages: boolean;
  /** Every loaded message still waits for its content. */
  restoring: boolean;
  /** The highest sequence of a finished message, or 0. */
  newestFinished: number;
  branch?: ConversationState["branch"];
  access?: ConversationState["access"];
}

/** The summary of `state`; `previous` when nothing in it changed, so a set of it is skipped. */
export function conversationSummary(
  state: ConversationState,
  previous?: ConversationSummary,
): ConversationSummary {
  let newestFinished = 0;
  for (const message of state.messages)
    if (terminal(message.status) && message.sequence > newestFinished)
      newestFinished = message.sequence;
  const next: ConversationSummary = {
    loading: state.loading,
    recoveringEmpty: !!state.recoveringEmpty,
    connection: state.connection,
    conversationId: state.conversationId,
    title: state.title,
    active: state.active.join(","),
    working: state.active.length > 0,
    hasMessages: state.messages.length > 0,
    restoring:
      state.messages.length > 0 && state.messages.every(needsMessageHydration),
    newestFinished,
    branch: state.branch,
    access: state.access,
  };
  return previous &&
    (Object.keys(next) as (keyof ConversationSummary)[]).every(
      (key) => next[key] === previous[key],
    )
    ? previous
    : next;
}
