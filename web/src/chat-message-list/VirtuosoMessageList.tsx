/**
 * VirtuosoMessageList — an open-source, drop-in reimplementation of the paid
 * `@virtuoso.dev/message-list` component, backed by the MIT-licensed
 * `react-virtuoso`. The public interface (props, ref methods, the
 * `useVirtuosoMethods` / `useVirtuosoLocation` context hooks, and the
 * `VirtuosoMessageListLicense` wrapper) mirrors the commercial package so that
 * code written against it — notably Dust's ConversationViewer — ports over by
 * changing only the import path. We replace the implementation, not the API.
 *
 * Data ownership lives INSIDE the component (a reducer over the pure helpers in
 * ./messageListLogic). Drive it through the ref or `useVirtuosoMethods()`:
 *
 *   ref.current.data.append([msg], autoScroll);
 *   ref.current.data.insert([msg], index, autoScroll);
 *   ref.current.scrollToItem({ index: "LAST", align: "end", behavior: "smooth" });
 */
import {
  createContext,
  forwardRef,
  useCallback,
  useContext,
  useEffect,
  useLayoutEffect,
  useImperativeHandle,
  useMemo,
  useReducer,
  useRef,
  useState,
  type ComponentType,
  type CSSProperties,
  type ForwardedRef,
  type ReactElement,
  type ReactNode,
  type Ref,
} from "react";
import { Virtuoso, type ListRange, type VirtuosoHandle } from "react-virtuoso";
import {
  BOTTOM_ROUNDING_TOLERANCE,
  isAtConversationBottom,
  appendItems,
  clearPendingAppendBehavior,
  createInitialState,
  findAndDeleteItem,
  findAndUpdateItem,
  findItem,
  getItems,
  insertItemsAt,
  prependItems,
  replaceItems,
  replaceMappedItems,
  resumeMessageList,
  setAtBottom,
  type MessageListState,
  type VisibleMessage,
} from "./messageListLogic";
import { VStack } from "../ui";
import { usePageFrame, usePageWork } from "../page-activity";
import { pauseProgrammaticScroll } from "../history-selection";
import { followsAfterScroll, measuredBottomScroll, scrollsUp } from "../history-bottom";
import { handlesArrowKeys, scrollStep } from "../list-keys";

// ─── Public types (mirror @virtuoso.dev/message-list) ────────────────────

/** A commercial-compatible scroll behavior. The object form (used by Dust's
 * `customSmoothScroll`) is approximated as a smooth scroll here. */
export type VirtuosoScrollBehavior =
  | "auto"
  | "smooth"
  | "instant"
  | { animationFrameCount?: number; easing?: (x: number) => number };

export interface ScrollLocationWithAlign {
  index: number | "LAST";
  align?: "start" | "center" | "end";
  behavior?: VirtuosoScrollBehavior;
  offset?: number;
}

/** Snapshot of the scroller geometry, as read by `onScroll`,
 * `getScrollLocation()` and `useVirtuosoLocation()`. */
export interface ListScrollLocation {
  scrollHeight: number;
  scrollTop: number;
  viewportHeight: number;
  /** Alias kept for parity with the commercial API. */
  visibleListHeight: number;
  /** Distance (px) from the viewport bottom to the list bottom. 0 at bottom. */
  bottomOffset: number;
  /** Distance (px) from the list top to the viewport top; negative when scrolled down. */
  listOffset: number;
  isAtBottom: boolean;
}

/** Controls whether/how to scroll after an append/insert. `true` → stick to
 * bottom; `false` → stay put; a function decides from the live geometry. */
export type AutoScrollControl<D> =
  | boolean
  | ((params: {
      data: D[];
      scrollLocation: ListScrollLocation;
    }) => ScrollLocationWithAlign | boolean);

export interface DataWithScrollModifier<D> {
  data: D[] | undefined;
  scrollModifier?: {
    type: "item-location";
    location: ScrollLocationWithAlign;
    purgeItemSizes?: boolean;
  };
}

export interface VirtuosoMessageListData<D> {
  get: () => D[];
  find: (predicate: (item: D, index: number) => boolean) => D | undefined;
  findAndDelete: (predicate: (item: D, index: number) => boolean) => void;
  findAndUpdate: (
    predicate: (item: D, index: number) => boolean,
    update: (item: D) => D,
  ) => void;
  map: (mapper: (item: D, index: number) => D) => void;
  append: (items: D[], autoScroll?: AutoScrollControl<D>) => void;
  insert: (
    items: D[],
    index: number,
    autoScroll?: AutoScrollControl<D>,
  ) => void;
  prepend: (items: D[]) => void;
  replace: (items: D[]) => void;
}

export interface VirtuosoMessageListMethods<D, _C = unknown> {
  data: VirtuosoMessageListData<D>;
  scrollToItem: (location: ScrollLocationWithAlign) => void;
  getScrollLocation: () => ListScrollLocation;
  setSelectionPaused: (selecting: boolean) => void;
  resumeAfterSelection: (items: D[]) => void;
}

export interface ItemContentProps<D, C> {
  data: D;
  context: C;
}

export interface VirtuosoMessageListProps<D, C> {
  /** Seed (and reset) the dataset + optional initial scroll. After the first
   * non-empty seed the list owns its data; mutate via the ref / hooks. */
  data?: DataWithScrollModifier<D>;
  context: C;
  computeItemKey: (params: {
    data: D;
    context: C;
    index: number;
  }) => string | number;
  /** Stable identity for an item across data mutations (recycling hint). */
  itemIdentity?: (item: D) => string;
  /** Preserve this content's viewport position when prepending changes a row header. */
  itemAnchorSelector?: string;
  estimateHeight?: (item: D) => number;
  ItemContent: ComponentType<ItemContentProps<D, C>>;
  StickyHeader?: ComponentType<{ context: C }>;
  StickyFooter?: ComponentType<{ context: C }>;
  EmptyPlaceholder?: ComponentType;
  Header?: ComponentType;
  Footer?: ComponentType;
  onScroll?: (location: ListScrollLocation) => void;
  onRenderedDataChange?: (data: D[]) => void;
  /** Fired when the unread count changes — messages appended while the user is
   * scrolled up off the bottom accumulate; returning to the bottom resets to 0. */
  onUnreadCountChange?: (count: number) => void;
  /** Only eligible incoming messages contribute to the unread count. */
  countsAsUnread?: (item: D) => boolean;
  /** Exposes Virtuoso's internal scroll element for overlays such as scrollspy nav. */
  onScrollElementChange?: (element: HTMLElement | null) => void;
  /** Overscan in px on each side (commercial: increaseViewportBy). */
  increaseViewportBy?: number;
  /** Force bottom anchoring across item updates, not only item appends. */
  stickToBottom?: boolean;
  followMeasuredBottom?: boolean;
  /** A retained tab return preserves its viewport until the reader explicitly resumes following. */
  preserveScrollPosition?: boolean;
  selectionPaused?: boolean;
  shortSizeAlign?: "top" | "bottom";
  enforceStickyFooterAtBottom?: boolean;
  className?: string;
  style?: CSSProperties;
}

// ─── Context (useVirtuosoMethods / useVirtuosoLocation) ───────────────────

const VirtuosoMethodsContext = createContext<VirtuosoMessageListMethods<
  unknown,
  unknown
> | null>(null);
const VirtuosoLocationContext = createContext<ListScrollLocation | null>(null);
const READER_INPUT = ["wheel", "keydown", "touchstart", "touchmove", "pointerdown"] as const;
const FIRST_FRAME_ITEMS = 24;
const FIRST_FRAME_STEP = 4;

function FirstFrame({ total, from, renderRow, footer }: {
  total: number;
  from?: number;
  renderRow: (position: number) => ReactNode;
  footer: ReactNode;
}) {
  const box = useRef<HTMLDivElement>(null);
  const [count, setCount] = useState(FIRST_FRAME_STEP);
  const fromTop = from !== undefined;
  const start = fromTop ? Math.min(Math.max(0, from), total - 1) : Math.max(0, total - count);
  const end = fromTop ? Math.min(total, start + count) : total;
  const available = Math.min(FIRST_FRAME_ITEMS, fromTop ? total - start : total);
  useLayoutEffect(() => {
    const element = box.current;
    const first = element?.firstElementChild;
    const last = element?.lastElementChild;
    if (!element || !first || !last || count >= available) return;
    const drawn = last.getBoundingClientRect().bottom - first.getBoundingClientRect().top;
    if (drawn < element.clientHeight) setCount(count + FIRST_FRAME_STEP);
  }, [count, available]);
  return (
    <div ref={box} className="cml-first-frame" data-align={fromTop ? "start" : "end"} aria-hidden="true">
      {Array.from({ length: end - start }, (_, offset) => renderRow(start + offset))}
      {footer}
    </div>
  );
}

export function useVirtuosoMethods<
  D,
  C = unknown,
>(): VirtuosoMessageListMethods<D, C> {
  const methods = useContext(VirtuosoMethodsContext);
  if (!methods) {
    throw new Error(
      "useVirtuosoMethods must be used inside a VirtuosoMessageList",
    );
  }
  return methods as unknown as VirtuosoMessageListMethods<D, C>;
}

export function useVirtuosoLocation(): ListScrollLocation {
  const location = useContext(VirtuosoLocationContext);
  return location ?? EMPTY_LOCATION;
}

const EMPTY_LOCATION: ListScrollLocation = {
  scrollHeight: 0,
  scrollTop: 0,
  viewportHeight: 0,
  visibleListHeight: 0,
  bottomOffset: 0,
  listOffset: 0,
  isAtBottom: true,
};

/** No-op license wrapper — the commercial component gates on a key; ours is
 * free, so this just renders its children. */
export function VirtuosoMessageListLicense({
  children,
}: {
  licenseKey?: string;
  children: ReactNode;
}): ReactElement {
  return <>{children}</>;
}

// ─── Reducer (wraps the pure helpers in messageListLogic) ────────────────

type Action<D> =
  | { type: "append"; items: D[]; countsAsUnread?: (item: D) => boolean }
  | { type: "insert"; items: D[]; index: number }
  | { type: "prepend"; items: D[] }
  | { type: "replace"; items: D[] }
  | { type: "commit"; state: MessageListState<D> }
  | { type: "setAtBottom"; atBottom: boolean }
  | { type: "clearPendingAppendBehavior" };

function reducer<D>(
  state: MessageListState<D>,
  action: Action<D>,
): MessageListState<D> {
  switch (action.type) {
    case "append":
      // We resolve scrolling ourselves (pendingScrollRef), so this `behavior` arg
      // only drives the unread counter — NOT any scroll. Append while the user is
      // at the bottom → seen (reset); while scrolled up → count eligible items.
      return appendItems(
        state,
        action.items,
        state.atBottom ? "auto" : false,
        action.countsAsUnread,
      );
    case "insert":
      return insertItemsAt(state, action.items, action.index);
    case "prepend":
      return prependItems(state, action.items);
    case "replace":
      return replaceItems(state, action.items);
    case "commit":
      return action.state;
    case "setAtBottom":
      return setAtBottom(state, action.atBottom);
    case "clearPendingAppendBehavior":
      return clearPendingAppendBehavior(state);
    default:
      return state;
  }
}

function VirtuosoMessageListInner<D, C>(
  props: VirtuosoMessageListProps<D, C>,
  forwardedRef: ForwardedRef<VirtuosoMessageListMethods<D, C>>,
) {
  const {
    data: dataProp,
    context,
    computeItemKey,
    itemIdentity,
    itemAnchorSelector,
    estimateHeight,
    ItemContent,
    StickyHeader,
    StickyFooter,
    EmptyPlaceholder,
    Header,
    Footer,
    onScroll,
    onRenderedDataChange,
    onUnreadCountChange,
    countsAsUnread,
    onScrollElementChange,
    increaseViewportBy = 200,
    stickToBottom = false,
    followMeasuredBottom = false,
    preserveScrollPosition = false,
    selectionPaused = false,
    enforceStickyFooterAtBottom = false,
    className,
    style,
  } = props;

  const virtuosoRef = useRef<VirtuosoHandle>(null);
  // The scroll container is Virtuoso's OWN scroller (it owns scrolling, exactly
  // like the commercial component). We capture it via Virtuoso's `scrollerRef`
  // and read geometry off it for onScroll / getScrollLocation / load-more.
  const scrollerElRef = useRef<HTMLElement | null>(null);
  const [scrollerEl, setScrollerEl] = useState<HTMLElement | null>(null);

  const [state, rawDispatch] = useReducer(
    reducer<D>,
    dataProp?.data,
    createInitialState<D>,
  );
  const stateRef = useRef(state);

  useEffect(() => {
    onUnreadCountChange?.(state.unreadCount);
  }, [state.unreadCount, onUnreadCountChange]);

  const dispatch = useCallback((action: Action<D>) => {
    const next = reducer(stateRef.current, action);
    if (next === stateRef.current) return;
    stateRef.current = next;
    rawDispatch(action);
  }, []);

  // Live scroll location, recomputed from the scroller element.
  const computeLocation = useCallback((): ListScrollLocation => {
    const el = scrollerElRef.current;
    if (!el) return EMPTY_LOCATION;
    const { scrollHeight, scrollTop, clientHeight } = el;
    const bottomOffset = scrollHeight - clientHeight - scrollTop;
    return {
      scrollHeight,
      scrollTop,
      viewportHeight: clientHeight,
      visibleListHeight: clientHeight,
      bottomOffset,
      listOffset: -scrollTop,
      isAtBottom: isAtConversationBottom(bottomOffset),
    };
  }, []);

  const [location, setLocation] = useState<ListScrollLocation>(EMPTY_LOCATION);
  const locationRef = useRef<ListScrollLocation>(EMPTY_LOCATION);
  const locationFrame = usePageFrame();
  const pageWork = usePageWork();
  const pausedForSelection = useRef(false);
  const savedScroll = useRef<{ top: number; left: number } | null>(null);
  const measuredBottom = useRef(false);
  const readerMovedUp = useRef(false);
  const measureBottomEnabled = useRef(false);
  measureBottomEnabled.current = followMeasuredBottom && !preserveScrollPosition && !selectionPaused;
  useLayoutEffect(() => {
    if (!preserveScrollPosition || !scrollerEl || !savedScroll.current || pausedForSelection.current) return;
    scrollerEl.scrollTop = savedScroll.current.top;
    scrollerEl.scrollLeft = savedScroll.current.left;
  }, [preserveScrollPosition, scrollerEl]);

  const refreshLocation = useCallback(() => {
    if (!pageWork()()) return;
    const loc = computeLocation();
    if (scrollerElRef.current)
      savedScroll.current = {
        top: loc.scrollTop,
        left: scrollerElRef.current.scrollLeft,
      };
    locationRef.current = loc;
    // onScroll fires every event (load-more / auto-scroll detection need it),
    // but the React state that drives useVirtuosoLocation is throttled to one
    // update per frame to avoid a re-render storm on fast scroll.
    onScroll?.(loc);
    locationFrame(() => setLocation(locationRef.current));
  }, [computeLocation, onScroll, pageWork, locationFrame]);

  // Stable scroll listener (its identity must not change so add/removeEventListener
  // pair up). It reads the latest refreshLocation through a ref.
  const refreshLocationRef = useRef(refreshLocation);
  refreshLocationRef.current = refreshLocation;
  const scrollListenerRef = useRef(() => {
    const scroller = scrollerElRef.current;
    if (scroller?.clientHeight) {
      const distance = scroller.scrollHeight - scroller.clientHeight - scroller.scrollTop;
      measuredBottom.current = followsAfterScroll(measuredBottom.current, distance, readerMovedUp.current);
      if (isAtConversationBottom(distance)) readerMovedUp.current = false;
    }
    refreshLocationRef.current();
  });
  const touchY = useRef<number | undefined>(undefined);
  const readerInputRef = useRef((event: Event) => {
    if (event.type === "wheel") {
      if ((event as WheelEvent).deltaY < 0) readerMovedUp.current = true;
    } else if (event.type === "keydown") {
      if (scrollsUp((event as KeyboardEvent).key, event.target)) readerMovedUp.current = true;
    } else if (event.type === "touchstart" || event.type === "touchmove") {
      const y = (event as TouchEvent).touches[0]?.clientY;
      if (event.type === "touchmove" && y !== undefined && touchY.current !== undefined && y > touchY.current)
        readerMovedUp.current = true;
      touchY.current = y;
    } else if (event.target === scrollerElRef.current) readerMovedUp.current = true;
  });

  // Virtuoso hands us its scroller element here (and null on unmount). Attach the
  // scroll listener to it — this is the element that actually scrolls.
  const handleScrollerRef = useCallback(
    (el: HTMLElement | Window | null) => {
      const prev = scrollerElRef.current;
      if (prev) {
        prev.removeEventListener("scroll", scrollListenerRef.current);
        for (const type of READER_INPUT) prev.removeEventListener(type, readerInputRef.current, { capture: true });
      }
      const node = el instanceof HTMLElement ? el : null;
      scrollerElRef.current = node;
      setScrollerEl(node);
      onScrollElementChange?.(node);
      if (node) {
        node.addEventListener("scroll", scrollListenerRef.current, {
          passive: true,
        });
        for (const type of READER_INPUT)
          node.addEventListener(type, readerInputRef.current, { passive: true, capture: true });
        if (!node.hasAttribute("tabindex")) node.tabIndex = -1;
        queueMicrotask(() => refreshLocationRef.current());
      }
    },
    [onScrollElementChange],
  );

  // ─── scrollToItem / scrollToBottom ─────────────────────────────────────

  const resolveBehavior = (
    behavior?: VirtuosoScrollBehavior,
  ): "auto" | "smooth" => {
    if (behavior === "instant") return "auto";
    if (behavior === "smooth" || behavior === undefined) return "smooth";
    if (typeof behavior === "object") return "smooth";
    return behavior;
  };

  const scrollToItem = useCallback(
    ({ index, align = "start", behavior, offset }: ScrollLocationWithAlign) => {
      if (!pageWork()() || pausedForSelection.current) return;
      const resolved =
        index === "LAST"
          ? Math.max(0, stateRef.current.items.length - 1)
          : index;
      if (measureBottomEnabled.current) {
        const bottom = index === "LAST" && align === "end";
        measuredBottom.current = bottom;
        if (bottom) readerMovedUp.current = false;
      }
      virtuosoRef.current?.scrollToIndex({
        index: resolved,
        align,
        behavior: resolveBehavior(behavior),
        offset,
      });
      locationFrame(() => refreshLocationRef.current());
    },
    [pageWork, locationFrame],
  );

  const pinMeasuredBottom = useCallback(() => {
    const scroller = scrollerElRef.current;
    if (!scroller || !measureBottomEnabled.current || pausedForSelection.current || !pageWork()()) return;
    const bottom = measuredBottomScroll(scroller, measuredBottom.current);
    if (bottom !== undefined) scroller.scrollTop = bottom;
  }, [pageWork]);

  useLayoutEffect(pinMeasuredBottom, [pinMeasuredBottom, state.dataVersion]);
  useLayoutEffect(() => {
    if (!followMeasuredBottom || !scrollerEl || typeof ResizeObserver === "undefined") return;
    const observer = new ResizeObserver(pinMeasuredBottom);
    observer.observe(scrollerEl);
    let observedList: Element | null = null;
    const observeList = () => {
      const list = scrollerEl.querySelector("[data-testid='virtuoso-item-list']");
      if (list === observedList) return;
      if (observedList) observer.unobserve(observedList);
      observedList = list;
      if (list) observer.observe(list);
    };
    observeList();
    const mutations = new MutationObserver(observeList);
    mutations.observe(scrollerEl, { childList: true, subtree: true });
    return () => { observer.disconnect(); mutations.disconnect(); };
  }, [followMeasuredBottom, scrollerEl, pinMeasuredBottom]);

  const stickToBottomFrame = usePageFrame();
  const stickToBottomRef = useRef(stickToBottom);
  stickToBottomRef.current = stickToBottom && !preserveScrollPosition && !selectionPaused;
  const scheduleStickToBottom = useCallback(() => {
    if (!stickToBottomRef.current) return;
    stickToBottomFrame(() => {
      if (!stickToBottomRef.current) return;
      scrollToItem({ index: "LAST", align: "end", behavior: "auto" });
    });
  }, [scrollToItem, stickToBottomFrame]);

  useEffect(() => {
    if (!stickToBottom || state.items.length === 0) return;
    scheduleStickToBottom();
  }, [
    scheduleStickToBottom,
    state.dataVersion,
    state.items.length,
    stickToBottom,
  ]);

  useEffect(() => {
    if (!stickToBottom || !scrollerEl || state.items.length === 0) return;

    const observer = new ResizeObserver(() => {
      scheduleStickToBottom();
    });
    const observed = new Set<Element>();

    const observe = (element: Element | null) => {
      if (!element || observed.has(element)) return;
      observed.add(element);
      observer.observe(element);
    };

    const observeVirtuosoTree = () => {
      for (const element of observed) observer.unobserve(element);
      observed.clear();

      observe(scrollerEl);
      for (const child of Array.from(scrollerEl.children)) {
        observe(child);
        for (const grandchild of Array.from(child.children)) {
          observe(grandchild);
        }
      }
    };

    const mutationObserver = new MutationObserver((mutations) => {
      if (mutations.some((mutation) => mutation.type === "childList")) {
        observeVirtuosoTree();
      }
      scheduleStickToBottom();
    });

    observeVirtuosoTree();
    mutationObserver.observe(scrollerEl, {
      childList: true,
      characterData: true,
      subtree: true,
    });
    scheduleStickToBottom();

    return () => {
      mutationObserver.disconnect();
      observer.disconnect();
    };
  }, [scheduleStickToBottom, scrollerEl, state.items.length, stickToBottom]);

  // ─── deferred auto-scroll after append/insert ──────────────────────────
  // The commercial append/insert second arg controls scrolling. We stash the
  // resolved target and apply it once the new data has committed/painted.
  const pendingScrollRef = useRef<ScrollLocationWithAlign | null>(null);
  // Stops the post-prepend anchor correction. Only a newer prepend or unmount
  // cancels it; a concurrent append must not.
  const stopAnchorCorrectionRef = useRef(() => {});
  useEffect(() => () => stopAnchorCorrectionRef.current(), []);
  const pendingContentAnchorRef = useRef<{
    index: number;
    viewportOffset: number;
    restoreInPlace?: boolean;
  } | null>(null);
  const selectionRows = useRef<VisibleMessage[]>([]);
  const resumeNativeScroll = useRef<() => void>(undefined);
  useLayoutEffect(() => {
    if (scrollerEl && pausedForSelection.current && !resumeNativeScroll.current)
      resumeNativeScroll.current = pauseProgrammaticScroll(scrollerEl);
    return () => {
      resumeNativeScroll.current?.();
      resumeNativeScroll.current = undefined;
    };
  }, [scrollerEl]);
  const setSelectionPaused = useCallback((selecting: boolean) => {
    const scroller = scrollerElRef.current;
    if (selecting) {
      pausedForSelection.current = true;
      pendingScrollRef.current = null;
      pendingContentAnchorRef.current = null;
      stopAnchorCorrectionRef.current();
      resumeNativeScroll.current?.();
      scroller?.scrollTo?.({ top: scroller.scrollTop, behavior: "instant" });
      resumeNativeScroll.current = scroller ? pauseProgrammaticScroll(scroller) : undefined;
      return;
    }
    selectionRows.current = [];
    if (!scroller) return;
    const viewport = scroller.getBoundingClientRect();
    for (const row of scroller.querySelectorAll<HTMLElement>("[data-item-index]")) {
      const bounds = row.getBoundingClientRect();
      if (bounds.bottom <= viewport.top || bounds.top >= viewport.bottom) continue;
      const content = itemAnchorSelector ? row.querySelector(itemAnchorSelector) : null;
      const contentTop = content?.getBoundingClientRect().top ?? bounds.top;
      selectionRows.current.push({
        index: Number(row.dataset.itemIndex) - stateRef.current.firstItemIndex,
        viewportOffset: contentTop - viewport.top,
        rowOffset: bounds.top - viewport.top,
      });
    }
  }, [itemAnchorSelector]);
  const resumeAfterSelection = useCallback((items: D[]) => {
    const identify = itemIdentity ?? ((item: D) => String(computeItemKey({ data: item, context, index: 0 })));
    const next = resumeMessageList(stateRef.current, items, selectionRows.current, identify, countsAsUnread);
    selectionRows.current = [];
    const { anchor } = next;
    if (anchor) {
      pendingScrollRef.current = { index: anchor.index, align: "start", behavior: "auto", offset: -anchor.rowOffset };
      pendingContentAnchorRef.current = { index: anchor.index, viewportOffset: anchor.viewportOffset, restoreInPlace: true };
    }
    pausedForSelection.current = false;
    resumeNativeScroll.current?.();
    resumeNativeScroll.current = undefined;
    dispatch({ type: "commit", state: next.state });
  }, [computeItemKey, context, countsAsUnread, dispatch, itemIdentity]);

  const resolveAutoScroll = useCallback(
    (
      autoScroll: AutoScrollControl<D> | undefined,
      itemsAfter: D[],
    ): ScrollLocationWithAlign | null => {
      if (autoScroll === undefined || autoScroll === true) {
        return { index: "LAST", align: "end", behavior: "smooth" };
      }
      if (autoScroll === false) return null;
      const decision = autoScroll({
        data: itemsAfter,
        scrollLocation: computeLocation(),
      });
      if (decision === false) return null;
      if (decision === true) {
        return { index: "LAST", align: "end", behavior: "smooth" };
      }
      return decision;
    },
    [computeLocation],
  );

  // Apply the pending scroll after each data version bump. react-virtuoso's
  // scrollToIndex schedules itself and retries internally until the target item
  // is measured, so a single call after the data commits is enough.
  useLayoutEffect(() => {
    if (pausedForSelection.current) return;
    const target = pendingScrollRef.current;
    if (!target) return;
    pendingScrollRef.current = null;
    const anchor = pendingContentAnchorRef.current;
    pendingContentAnchorRef.current = null;
    if (preserveScrollPosition && !anchor) return;
    const scroller = scrollerElRef.current;
    const anchorContent = () =>
      scroller
        ?.querySelector<HTMLElement>(
          `[data-item-index="${state.firstItemIndex + (anchor?.index ?? 0)}"]`,
        )
        ?.querySelector<HTMLElement>(itemAnchorSelector ?? "");
    const content = anchorContent();
    if (anchor?.restoreInPlace && content && scroller) {
      scroller.scrollTop += content.getBoundingClientRect().top - scroller.getBoundingClientRect().top - anchor.viewportOffset;
    } else if (anchor && itemAnchorSelector && target.index === anchor.index) {
      const row = scroller?.querySelector<HTMLElement>(
        `[data-item-index="${state.firstItemIndex + anchor.index}"]`,
      );
      if (row && content) {
        target.offset =
          content.getBoundingClientRect().top -
          row.getBoundingClientRect().top -
          anchor.viewportOffset;
      }
    }
    if (measureBottomEnabled.current && !anchor && target.index === "LAST" && target.behavior === "instant") {
      measuredBottom.current = true;
      readerMovedUp.current = false;
      pinMeasuredBottom();
    } else if (!anchor?.restoreInPlace || !content) scrollToItem(target);
    if (!anchor || !itemAnchorSelector || !scroller) return;
    stopAnchorCorrectionRef.current();
    // Virtuoso positions the row from estimated sizes of the page above it,
    // then re-measures; correct the residual against the measured anchor
    // until it settles, unless the reader takes over.
    let frame = 0;
    let stable = 0;
    let raf = 0;
    const stop = () => {
      cancelAnimationFrame(raf);
      scroller.removeEventListener("wheel", stop);
      scroller.removeEventListener("pointerdown", stop);
      scroller.removeEventListener("keydown", stop);
    };
    const correct = () => {
      if (pausedForSelection.current) { stop(); return; }
      const content = anchorContent();
      if (content) {
        const delta =
          content.getBoundingClientRect().top -
          scroller.getBoundingClientRect().top -
          anchor.viewportOffset;
        if (Math.abs(delta) >= 0.5) {
          scroller.scrollTop += delta;
          stable = 0;
        } else stable++;
      }
      if (++frame < 60 && stable < 4) raf = requestAnimationFrame(correct);
      else stop();
    };
    scroller.addEventListener("wheel", stop, { passive: true });
    scroller.addEventListener("pointerdown", stop);
    scroller.addEventListener("keydown", stop);
    raf = requestAnimationFrame(correct);
    stopAnchorCorrectionRef.current = stop;
  }, [
    state.dataVersion,
    state.firstItemIndex,
    itemAnchorSelector,
    scrollToItem,
    pinMeasuredBottom,
    preserveScrollPosition,
  ]);

  // ─── imperative methods (ref + context) ────────────────────────────────

  const methods = useMemo<VirtuosoMessageListMethods<D, C>>(() => {
    const data: VirtuosoMessageListData<D> = {
      get: () => getItems(stateRef.current) as D[],
      find: (predicate) => findItem(stateRef.current, predicate),
      findAndDelete: (predicate) => {
        const { state: next, found } = findAndDeleteItem(
          stateRef.current,
          predicate,
        );
        if (found) dispatch({ type: "commit", state: next });
      },
      findAndUpdate: (predicate, update) => {
        const { state: next, found } = findAndUpdateItem(
          stateRef.current,
          predicate,
          update,
        );
        if (found) dispatch({ type: "commit", state: next });
      },
      map: (mapper) => {
        const mapped = stateRef.current.items.map(mapper);
        dispatch({
          type: "commit",
          state: replaceMappedItems(stateRef.current, mapped),
        });
      },
      append: (items, autoScroll) => {
        if (items.length === 0) return;
        // A reply can arrive before Virtuoso emits its at-bottom callback.
        // Count against the actual scroll position at the time of arrival.
        dispatch({
          type: "setAtBottom",
          atBottom: computeLocation().isAtBottom,
        });
        const itemsAfter = [...stateRef.current.items, ...items];
        const target = resolveAutoScroll(autoScroll, itemsAfter);
        if (target || (!followMeasuredBottom && pendingScrollRef.current?.offset === undefined))
          pendingScrollRef.current = target;
        dispatch({ type: "append", items, countsAsUnread });
      },
      insert: (items, index, autoScroll) => {
        if (items.length === 0) return;
        const clamped = Math.max(
          0,
          Math.min(index, stateRef.current.items.length),
        );
        const itemsAfter = [
          ...stateRef.current.items.slice(0, clamped),
          ...items,
          ...stateRef.current.items.slice(clamped),
        ];
        const target = resolveAutoScroll(autoScroll, itemsAfter);
        if (target || (!followMeasuredBottom && pendingScrollRef.current?.offset === undefined))
          pendingScrollRef.current = target;
        dispatch({ type: "insert", items, index });
      },
      prepend: (items) => {
        if (items.length === 0) return;
        // Preserve the visible item, not an estimate of the new page's height.
        // Mixed Markdown rows can differ greatly from the initial size probe.
        const scroller = scrollerElRef.current;
        if (scroller && !(measureBottomEnabled.current && computeLocation().isAtBottom)) {
          const top = scroller.getBoundingClientRect().top;
          const anchor = Array.from(
            scroller.querySelectorAll<HTMLElement>("[data-item-index]"),
          ).find((element) => element.getBoundingClientRect().bottom > top);
          if (anchor) {
            const index =
              Number(anchor.dataset.itemIndex) -
              stateRef.current.firstItemIndex +
              items.length;
            const content = itemAnchorSelector
              ? anchor.querySelector<HTMLElement>(itemAnchorSelector)
              : null;
            pendingContentAnchorRef.current = content
              ? {
                  index,
                  viewportOffset: content.getBoundingClientRect().top - top,
                }
              : null;
            pendingScrollRef.current = {
              index,
              align: "start",
              behavior: "auto",
              offset: top - anchor.getBoundingClientRect().top,
            };
          }
        }
        dispatch({ type: "prepend", items });
      },
      replace: (items) => {
        dispatch({ type: "replace", items });
      },
    };
    return {
      data,
      scrollToItem,
      getScrollLocation: () => locationRef.current,
      setSelectionPaused,
      resumeAfterSelection,
    };
  }, [
    computeLocation,
    countsAsUnread,
    dispatch,
    followMeasuredBottom,
    itemAnchorSelector,
    resolveAutoScroll,
    resumeAfterSelection,
    scrollToItem,
    setSelectionPaused,
  ]);

  useImperativeHandle(forwardedRef, () => methods, [methods]);

  // ─── seed / reset from the `data` prop (+ scrollModifier) ───────────────
  const seededRef = useRef<D[] | undefined>(dataProp?.data);
  useEffect(() => {
    const incoming = dataProp?.data;
    if (incoming === undefined || incoming === seededRef.current) return;
    seededRef.current = incoming;
    dispatch({ type: "replace", items: incoming });
    const mod = dataProp?.scrollModifier;
    pendingScrollRef.current = mod
      ? mod.location
      : { index: "LAST", align: "end", behavior: "instant" };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [dataProp?.data]);

  // Bottom-anchor on first paint (chat default). Done post-mount via the ref
  // rather than Virtuoso's initialTopMostItemIndex, which mis-resolves against
  // a large firstItemIndex and can hand an out-of-range item to itemContent.
  const didInitialScrollRef = useRef(false);
  const [placing, setPlacing] = useState(true);
  const [averageHeight] = useState(() => estimateHeight && state.items.length
    ? Math.round(state.items.reduce((total, item) => total + estimateHeight(item), 0) / state.items.length)
    : undefined);
  const placingFrame = useRef(0);
  useEffect(() => () => cancelAnimationFrame(placingFrame.current), []);
  useEffect(() => {
    if (didInitialScrollRef.current || state.items.length === 0) return;
    didInitialScrollRef.current = true;
    // History first arriving while hidden must not leave a deferred first-open
    // jump that overrides the reader's next wheel/key interaction.
    if (preserveScrollPosition) {
      setPlacing(false);
      return;
    }
    const target = dataProp?.scrollModifier?.location ?? {
      index: "LAST",
      align: "end",
      behavior: "auto",
    };
    scrollToItem(target);
    let frames = 0;
    let still = 0;
    let last = -1;
    const settle = () => {
      const scroller = scrollerElRef.current;
      frames++;
      const top = scroller?.scrollTop ?? 0;
      still = top === last ? still + 1 : 0;
      last = top;
      const rendered = !!scroller?.querySelector("[data-item-index]");
      const settled = !scroller || (rendered && (target.index === "LAST"
        ? scroller.scrollHeight - top - scroller.clientHeight <= BOTTOM_ROUNDING_TOLERANCE + 1
        : still >= 2));
      if (settled || frames >= 30) setPlacing(false);
      else placingFrame.current = requestAnimationFrame(settle);
    };
    placingFrame.current = requestAnimationFrame(settle);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [state.items.length, preserveScrollPosition]);

  const handleAtBottomStateChange = useCallback(
    (atBottom: boolean) => {
      if (!pageWork()()) return;
      dispatch({ type: "setAtBottom", atBottom });
      queueMicrotask(refreshLocation);
    },
    [dispatch, refreshLocation, pageWork],
  );

  // ─── rendered-range → onRenderedDataChange ──────────────────────────────
  const lastRangeRef = useRef("");
  const handleRangeChanged = useCallback(
    (range: ListRange) => {
      if (!pageWork()() || !onRenderedDataChange) return;
      const items = stateRef.current.items;
      const start = Math.max(
        0,
        range.startIndex - state_firstIndex(stateRef.current),
      );
      const end = Math.min(
        items.length,
        range.endIndex - state_firstIndex(stateRef.current) + 1,
      );
      const key = `${start}:${end}:${stateRef.current.dataVersion}`;
      if (key === lastRangeRef.current) return;
      lastRangeRef.current = key;
      onRenderedDataChange(items.slice(start, end));
    },
    [onRenderedDataChange, pageWork],
  );

  // ─── item rendering ─────────────────────────────────────────────────────
  const toRelative = useCallback(
    (virtuosoIndex: number) =>
      virtuosoIndex - state_firstIndex(stateRef.current),
    [],
  );

  const renderItem = useCallback(
    (_virtuosoIndex: number, item: D) => <ItemContent data={item} context={context} />,
    [ItemContent, context],
  );

  const renderKey = useCallback(
    (virtuosoIndex: number, item: D) =>
      computeItemKey({ data: item, context, index: toRelative(virtuosoIndex) }),
    [computeItemKey, context, toRelative],
  );

  const components = useMemo(
    () => ({ Header: Header ? () => <Header /> : undefined, Footer: Footer ? () => <Footer /> : undefined }),
    [Header, Footer],
  );

  const overscan = useMemo(() => ({ top: increaseViewportBy, bottom: increaseViewportBy }), [increaseViewportBy]);

  const isEmpty = state.items.length === 0;
  const firstIndex = dataProp?.scrollModifier?.location.index;
  const fromTop = typeof firstIndex === "number";
  const showsFirstFrame = placing && !preserveScrollPosition && !isEmpty;

  return (
    <VirtuosoMethodsContext.Provider
      value={methods as unknown as VirtuosoMessageListMethods<unknown, unknown>}
    >
      <VirtuosoLocationContext.Provider value={location}>
        <VStack gap={0} className="cml-root" style={style} onKeyDown={(event) => {
          const scroller = scrollerElRef.current;
          if (!scroller || event.defaultPrevented || event.altKey || event.ctrlKey || event.metaKey || event.shiftKey) return;
          if (event.nativeEvent.isComposing || handlesArrowKeys(event.target)) return;
          const step = scrollStep(event.key, scroller.clientHeight);
          if (step === undefined) return;
          event.preventDefault();
          if (step === "end") scrollToItem({ index: "LAST", align: "end", behavior: "auto" });
          else if (step === "start") scroller.scrollTop = 0;
          else scroller.scrollBy({ top: step });
        }}>
          {StickyHeader ? (
            <VStack gap={0} className="cml-sticky-overlay cml-sticky-top">
              <StickyHeader context={context} />
            </VStack>
          ) : null}

          {isEmpty && EmptyPlaceholder ? (
            <EmptyPlaceholder />
          ) : (
            // Plain react-virtuoso, owning its own scroller — fully virtualized
            // (only the viewport window + overscan is in the DOM). No hacks: no
            // `initialItemCount` (SSR-only; forces full render), no `key` remount
            // (tears down virtualization), no `customScrollParent`. Margins on
            // items are removed in the consumer — margins break Virtuoso's
            // contentRect height measurement.
            <Virtuoso
              ref={virtuosoRef}
              scrollerRef={handleScrollerRef}
              className={className}
              style={{ height: "100%", ...style, ...(placing && state.items.length ? { visibility: "hidden" } : {}) }}
              data={state.items}
              firstItemIndex={state.firstItemIndex}
              computeItemKey={renderKey}
              itemContent={renderItem}
              rangeChanged={handleRangeChanged}
              // Default chat behavior follows only when already at the bottom;
              // callers can force bottom anchoring while live content streams.
              followOutput={followMeasuredBottom || selectionPaused || preserveScrollPosition ? false : (isAtBottom) =>
                !pausedForSelection.current && (stickToBottom || isAtBottom) ? "auto" : false}
              skipAnimationFrameInResizeObserver={followMeasuredBottom}
              atBottomStateChange={handleAtBottomStateChange}
              atBottomThreshold={BOTTOM_ROUNDING_TOLERANCE}
              {...(averageHeight ? { defaultItemHeight: averageHeight } : {})}
              increaseViewportBy={overscan}
              components={components}
              alignToBottom
            />
          )}

          {showsFirstFrame ? (
            <FirstFrame
              total={state.items.length}
              from={fromTop ? firstIndex : undefined}
              renderRow={(position) => {
                const item = state.items[position];
                const index = state.firstItemIndex + position;
                return <div key={renderKey(index, item)}>{renderItem(index, item)}</div>;
              }}
              footer={!fromTop && Footer ? <Footer /> : null}
            />
          ) : null}

          {StickyFooter ? (
            <VStack
              gap={0}
              className={[
                "cml-sticky-overlay",
                "cml-sticky-bottom",
                enforceStickyFooterAtBottom ? "cml-sticky-bottom-enforced" : "",
              ]
                .filter(Boolean)
                .join(" ")}
            >
              <StickyFooter context={context} />
            </VStack>
          ) : null}
        </VStack>
      </VirtuosoLocationContext.Provider>
    </VirtuosoMethodsContext.Provider>
  );
}

function state_firstIndex<D>(state: MessageListState<D>): number {
  return state.firstItemIndex;
}

export const VirtuosoMessageList = forwardRef(VirtuosoMessageListInner) as <
  D,
  C = unknown,
>(
  props: VirtuosoMessageListProps<D, C> & {
    ref?: Ref<VirtuosoMessageListMethods<D, C>>;
  },
) => ReactElement;
