/**
 * Pure message-list state management — extracted from ChatMessageList.
 * No React, no DOM. 100% testable with plain unit tests.
 */
// Only tolerate fractional layout rounding; nearby history is not the bottom.
export const BOTTOM_ROUNDING_TOLERANCE = 1;
export function isAtConversationBottom(distance: number): boolean {
  return distance <= BOTTOM_ROUNDING_TOLERANCE;
}

export const PREPEND_START_INDEX = 1_000_000;

export type AppendBehaviorInput =
  | "auto"
  | "smooth"
  | false
  | ((ctx: { atBottom: boolean }) => "auto" | "smooth" | false);

export interface MessageListState<T> {
  items: T[];
  dataVersion: number;
  atBottom: boolean;
  firstItemIndex: number;
  unreadCount: number;
  pendingAppendBehavior: AppendBehaviorInput;
}

export function createInitialState<T>(initialData?: T[]): MessageListState<T> {
  return {
    items: initialData?.slice() ?? [],
    dataVersion: 0,
    atBottom: true,
    firstItemIndex: PREPEND_START_INDEX,
    unreadCount: 0,
    pendingAppendBehavior: false,
  };
}

export function appendItems<T>(
  state: MessageListState<T>,
  newItems: T[],
  behavior?: AppendBehaviorInput,
  countsAsUnread: (item: T) => boolean = () => true,
): MessageListState<T> {
  const resolvedBehavior = behavior ?? "auto";

  let effectiveBehavior: "auto" | "smooth" | false;
  if (typeof resolvedBehavior === "function") {
    effectiveBehavior = resolvedBehavior({ atBottom: state.atBottom });
  } else {
    effectiveBehavior = resolvedBehavior;
  }

  const items = [...state.items, ...newItems];

  const unreadCount =
    effectiveBehavior === false
      ? state.unreadCount + newItems.filter(countsAsUnread).length
      : 0;

  return {
    ...state,
    items,
    dataVersion: state.dataVersion + 1,
    unreadCount,
    pendingAppendBehavior: resolvedBehavior,
  };
}

export function prependItems<T>(
  state: MessageListState<T>,
  newItems: T[],
): MessageListState<T> {
  const items = [...newItems, ...state.items];
  return {
    ...state,
    items,
    dataVersion: state.dataVersion + 1,
    firstItemIndex: state.firstItemIndex - newItems.length,
    pendingAppendBehavior:
      state.pendingAppendBehavior === false
        ? false
        : state.pendingAppendBehavior,
  };
}

/**
 * Insert items at a dataset-relative index (0..length). Added for cctools to
 * match the paid @virtuoso.dev/message-list `data.insert(items, index)` that
 * dust's ConversationViewer relies on for ordered structural inserts (a new
 * message landing at its rank position rather than always at the bottom).
 *
 * firstItemIndex handling mirrors prependItems: an insert at index 0 is a
 * prepend (shift the virtuoso anchor so the visible scroll position holds);
 * inserts elsewhere leave the anchor untouched.
 */
export function insertItemsAt<T>(
  state: MessageListState<T>,
  newItems: T[],
  index: number,
): MessageListState<T> {
  if (newItems.length === 0) return state;
  const clamped = Math.max(0, Math.min(index, state.items.length));
  const items = [
    ...state.items.slice(0, clamped),
    ...newItems,
    ...state.items.slice(clamped),
  ];
  return {
    ...state,
    items,
    dataVersion: state.dataVersion + 1,
    firstItemIndex:
      clamped === 0
        ? state.firstItemIndex - newItems.length
        : state.firstItemIndex,
    pendingAppendBehavior:
      state.pendingAppendBehavior === false
        ? false
        : state.pendingAppendBehavior,
  };
}

export function replaceItems<T>(
  state: MessageListState<T>,
  items: T[],
): MessageListState<T> {
  const nextItems = items.slice();
  return {
    ...state,
    items: nextItems,
    dataVersion: state.dataVersion + 1,
    firstItemIndex: PREPEND_START_INDEX,
    atBottom: true,
    unreadCount: 0,
    pendingAppendBehavior: false,
  };
}

export interface VisibleMessage {
  index: number;
  viewportOffset: number;
  rowOffset: number;
}

export function resumeMessageList<T>(
  state: MessageListState<T>,
  items: T[],
  visible: readonly VisibleMessage[],
  identify: (item: T) => string,
  countsAsUnread: (item: T) => boolean = () => true,
): { state: MessageListState<T>; anchor?: VisibleMessage } {
  const indices = new Map(items.map((item, index) => [identify(item), index]));
  let firstItemIndex = state.firstItemIndex;
  let anchor: VisibleMessage | undefined;
  for (const row of visible) {
    const previousItem = state.items[row.index];
    if (previousItem === undefined) continue;
    const index = indices.get(identify(previousItem));
    if (index === undefined) continue;
    firstItemIndex += row.index - index;
    anchor = { ...row, index };
    break;
  }
  const known = new Set(state.items.map(identify));
  const lastKnown = items.reduce((last, item, index) => known.has(identify(item)) ? index : last, -1);
  const unread = lastKnown < 0 ? 0 : items.slice(lastKnown + 1).filter(countsAsUnread).length;
  return {
    state: {
      ...state,
      items,
      dataVersion: state.dataVersion + 1,
      firstItemIndex,
      unreadCount: state.unreadCount + unread,
      pendingAppendBehavior: false,
    },
    anchor,
  };
}

export function mapItems<T>(
  state: MessageListState<T>,
  fn: (item: T, index: number) => T,
): MessageListState<T> {
  const items = state.items.map(fn);
  return replaceMappedItems(state, items);
}

export function replaceMappedItems<T>(
  state: MessageListState<T>,
  items: T[],
): MessageListState<T> {
  return {
    ...state,
    items: items.slice(),
    dataVersion: state.dataVersion + 1,
    pendingAppendBehavior: false,
  };
}

export function findItem<T>(
  state: MessageListState<T>,
  predicate: (item: T, index: number) => boolean,
): T | undefined {
  return state.items.find(predicate);
}

export function findAndUpdateItem<T>(
  state: MessageListState<T>,
  predicate: (item: T, index: number) => boolean,
  updater: (item: T) => T,
): { state: MessageListState<T>; found: boolean } {
  const idx = state.items.findIndex(predicate);
  if (idx === -1) return { state, found: false };
  const items = [...state.items];
  items[idx] = updater(items[idx]);
  return {
    state: {
      ...state,
      items,
      dataVersion: state.dataVersion + 1,
      pendingAppendBehavior: false,
    },
    found: true,
  };
}

export function findAndDeleteItem<T>(
  state: MessageListState<T>,
  predicate: (item: T, index: number) => boolean,
): { state: MessageListState<T>; found: boolean } {
  const idx = state.items.findIndex(predicate);
  if (idx === -1) return { state, found: false };
  const items = [...state.items.slice(0, idx), ...state.items.slice(idx + 1)];
  return {
    state: {
      ...state,
      items,
      dataVersion: state.dataVersion + 1,
      pendingAppendBehavior: false,
      firstItemIndex:
        idx === 0 ? state.firstItemIndex + 1 : state.firstItemIndex,
    },
    found: true,
  };
}

export function updateItemAt<T>(
  state: MessageListState<T>,
  index: number,
  item: T,
): MessageListState<T> {
  if (index < 0 || index >= state.items.length) return state;
  const items = state.items.slice();
  items[index] = item;
  return {
    ...state,
    items,
    dataVersion: state.dataVersion + 1,
    pendingAppendBehavior: false,
  };
}

export function deleteItemAt<T>(
  state: MessageListState<T>,
  index: number,
): MessageListState<T> {
  if (index < 0 || index >= state.items.length) return state;
  const items = [
    ...state.items.slice(0, index),
    ...state.items.slice(index + 1),
  ];
  return {
    ...state,
    items,
    dataVersion: state.dataVersion + 1,
    pendingAppendBehavior: false,
    firstItemIndex:
      index === 0 ? state.firstItemIndex + 1 : state.firstItemIndex,
    atBottom: items.length === 0 ? true : state.atBottom,
    unreadCount: items.length === 0 ? 0 : state.unreadCount,
  };
}

export function setAtBottom<T>(
  state: MessageListState<T>,
  atBottom: boolean,
): MessageListState<T> {
  if (state.atBottom === atBottom && (!atBottom || state.unreadCount === 0)) {
    return state;
  }
  return {
    ...state,
    atBottom,
    unreadCount: atBottom ? 0 : state.unreadCount,
  };
}

export function clearUnread<T>(
  state: MessageListState<T>,
): MessageListState<T> {
  if (state.unreadCount === 0) return state;
  return {
    ...state,
    unreadCount: 0,
  };
}

export function clearPendingAppendBehavior<T>(
  state: MessageListState<T>,
): MessageListState<T> {
  if (state.pendingAppendBehavior === false) return state;
  return {
    ...state,
    pendingAppendBehavior: false,
  };
}

export function getItems<T>(state: MessageListState<T>): readonly T[] {
  return state.items.slice();
}

export function getLength(state: MessageListState<unknown>): number {
  return state.items.length;
}
