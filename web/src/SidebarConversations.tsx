import { useEffect, useRef } from "react";
import { useInfiniteQuery } from "@tanstack/react-query";
import { useGadgets, useSession } from "./session";
import {
  CONVERSATION_PAGE_SIZE,
  listedConversations,
  type TaskPage,
} from "./conversation-list";
/** Conversations page by page; the key sits under ["/tasks"], so the `tasks` sync event refreshes it. */
export function useConversationPages(enabled = true) {
  const { api } = useSession();
  const gadgets = useGadgets();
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
  return {
    pages,
    conversations: listedConversations(pages.data?.pages ?? [], gadgets.data?.gadgets),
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
