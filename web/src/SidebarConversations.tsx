import { startedBy } from "./family";
import {
  useEffect,
  useLayoutEffect,
  useRef,
  useState,
  type CSSProperties,
} from "react";
import { Link, useLocation } from "react-router";
import { useInfiniteQuery } from "@tanstack/react-query";
import { ChevronRight, Clock3, MessageCircle, Plus } from "lucide-react";
import { useGadgets, useSession } from "./session";
import {
  CONVERSATION_PAGE_SIZE,
  lastModifiedLabel,
  listedConversations,
  type TaskPage,
} from "./conversation-list";
import type { Task } from "./api/types";
import { useMinuteClock } from "./use-minute-clock";
import { TaskUnreadMark, useMarks } from "./read-state";
import { badgeText } from "./read-state-logic";

/** Conversations page by page; the key sits under ["/tasks"], so the `tasks` sync event refreshes it. */
export function useConversationPages(enabled = true) {
  const { api } = useSession();
  const gadgets = useGadgets(enabled);
  const pages = useInfiniteQuery({
    queryKey: ["/tasks", "pages"],
    initialPageParam: "",
    queryFn: ({ pageParam, signal }) =>
      api.get<TaskPage>(
        `/tasks?limit=${CONVERSATION_PAGE_SIZE}${pageParam ? `&cursor=${encodeURIComponent(pageParam)}` : ""}`,
        signal,
      ),
    getNextPageParam: (page) => page.nextCursor || undefined,
    enabled,
  });
  const gadgetTaskIds = new Set(
    gadgets.data?.gadgets.flatMap((gadget) =>
      gadget.conversation ? [gadget.conversation.taskId] : [],
    ),
  );
  return {
    pages,
    gadgets,
    conversations: listedConversations(pages.data?.pages ?? [], gadgetTaskIds),
  };
}

/** Calls `onVisible` when the returned element is in view, and again after each `loaded` change while it still is. */
export function useLoadMore<T extends Element = HTMLDivElement>(
  onVisible: () => void,
  loaded: number,
  rootMargin = "200px",
) {
  const ref = useRef<T>(null);
  const latest = useRef(onVisible);
  latest.current = onVisible;
  useEffect(() => {
    const element = ref.current;
    if (!element) return;
    const observer = new IntersectionObserver(
      (entries) => {
        if (entries.some((entry) => entry.isIntersecting)) latest.current();
      },
      { rootMargin },
    );
    observer.observe(element);
    return () => observer.disconnect();
  }, [loaded, rootMargin]);
  return ref;
}

const expandedKey = "impo.sidebar.conversations.expanded";
function storedExpanded() {
  try {
    return localStorage.getItem(expandedKey) !== "false";
  } catch {
    return true;
  }
}

/**
 * One line at rest; a title that does not fit slides to its end while the pointer
 * rests on the row (Rebyte's sidebar row). The distance is measured from the text; 12 ms per pixel keeps every title at the same speed.
 */
function HoverScrollTitle({ title }: { title: string }) {
  const viewport = useRef<HTMLSpanElement>(null);
  const moving = useRef<HTMLSpanElement>(null);
  const [overflow, setOverflow] = useState(0);
  useLayoutEffect(() => {
    const box = viewport.current;
    const text = moving.current;
    if (!box || !text) return;
    const measure = () =>
      setOverflow(Math.max(0, Math.ceil(text.scrollWidth - box.clientWidth)));
    measure();
    const observer = new ResizeObserver(measure);
    observer.observe(box);
    observer.observe(text);
    return () => observer.disconnect();
  }, [title]);
  const style = {
    "--title-shift": `${-overflow}px`,
    "--title-scroll-duration": `${overflow * 12}ms`,
  } as CSSProperties;
  return (
    <span
      ref={viewport}
      className="sidebar-conversation-title"
      data-overflowing={overflow > 0}
    >
      <span className="sidebar-conversation-title-static">{title}</span>
      <span
        ref={moving}
        aria-hidden
        className="sidebar-conversation-title-moving"
        style={style}
      >
        {title}
      </span>
    </span>
  );
}

function ConversationRow({ task, active }: { task: Task; active: boolean }) {
  return (
    <li>
      <Link
        to={`/tasks/${task.taskId}`}
        className="sidebar-conversation"
        aria-current={active ? "page" : undefined}
      >
        <span className="sidebar-conversation-line">
          <MessageCircle
            className="sidebar-conversation-icon"
            strokeWidth={1.75}
            aria-hidden
          />
          <HoverScrollTitle title={task.title} />
          {task.scheduleId && (
            <Clock3
              className="sidebar-conversation-trigger"
              strokeWidth={1.75}
              aria-label="Trigger"
            />
          )}
          <TaskUnreadMark taskId={task.taskId} onScreen={active} />
        </span>
        <span className="sidebar-conversation-time">
          <LastModified task={task} />
          {/* contracts/family.md, Authorship: who started it, when someone else did. */}
          {startedBy(task.author) && ` · ${startedBy(task.author)}`}
        </span>
      </Link>
    </li>
  );
}

/** A leaf: the minute clock renders this label, not the list. */
function LastModified({ task }: { task: Task }) {
  return <>{lastModifiedLabel(task, useMinuteClock())}</>;
}

function RowSkeleton() {
  return (
    <li className="sidebar-conversation-skeleton" aria-hidden>
      <span />
      <span />
    </li>
  );
}

/** The desktop sidebar's conversation list, after Rebyte's: one-line rows, newest first, more as it scrolls. */
export function SidebarConversations() {
  const location = useLocation();
  const { pages, conversations } = useConversationPages();
  const [expanded, setExpanded] = useState(storedExpanded);
  const toggle = () =>
    setExpanded((value) => {
      try {
        localStorage.setItem(expandedKey, String(!value));
      } catch {
        // Per-viewer convenience only.
      }
      return !value;
    });
  const more = useLoadMore<HTMLLIElement>(
    () => {
      if (pages.hasNextPage && !pages.isFetchingNextPage && !pages.isError)
        void pages.fetchNextPage();
    },
    pages.data?.pages.length ?? 0,
    "100px",
  );
  const counts = useMarks();
  const hidden = expanded ? 0 : counts?.conversations ?? 0;
  const label = expanded
    ? "Collapse conversations"
    : hidden > 0
      ? `Expand conversations, ${hidden} unread messages`
      : "Expand conversations";
  return (
    <section className="sidebar-conversations" aria-label="Conversations">
      <div className="sidebar-conversations-header" onClick={toggle}>
        <span className="sidebar-conversations-heading">Conversations</span>
        <button
          type="button"
          className="sidebar-conversations-icon-button"
          aria-label={label}
          aria-expanded={expanded}
          title={label}
          onClick={(event) => {
            event.stopPropagation();
            toggle();
          }}
        >
          <ChevronRight
            className="sidebar-conversations-chevron"
            data-expanded={expanded}
          />
        </button>
        {hidden > 0 && (
          <span className="unread-count" aria-hidden="true" data-testid="conversations-count">
            {badgeText(hidden)}
          </span>
        )}
        <Link
          to="/tasks/new"
          className="sidebar-conversations-icon-button sidebar-conversations-new"
          aria-label="New conversation"
          title="New conversation"
          onClick={(event) => event.stopPropagation()}
        >
          <Plus />
        </Link>
      </div>
      <div
        className="sidebar-conversations-body"
        data-expanded={expanded}
        hidden={!expanded}
      >
        <ul className="sidebar-conversations-list">
          {pages.isPending ? (
            <>
              <RowSkeleton />
              <RowSkeleton />
              <RowSkeleton />
            </>
          ) : pages.isError && !conversations.length ? (
            <li className="sidebar-conversations-note">
              Couldn't load conversations.{" "}
              <button type="button" onClick={() => void pages.refetch()}>
                Try again
              </button>
            </li>
          ) : !conversations.length && !pages.hasNextPage ? (
            <li className="sidebar-conversations-note">No conversations yet</li>
          ) : (
            conversations.map((task) => (
              <ConversationRow
                key={task.taskId}
                task={task}
                active={location.pathname === `/tasks/${task.taskId}`}
              />
            ))
          )}
          {pages.isFetchingNextPage && (
            <>
              <RowSkeleton />
              <RowSkeleton />
              <RowSkeleton />
            </>
          )}
          {!pages.isError && pages.hasNextPage && (
            <li ref={more} className="sidebar-conversations-end" aria-hidden />
          )}
        </ul>
      </div>
    </section>
  );
}
