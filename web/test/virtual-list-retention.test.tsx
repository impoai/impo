import assert from "node:assert/strict";
import test from "node:test";
import { JSDOM } from "jsdom";
import { act, useMemo, useRef, useState } from "react";
import { MemoryRouter, useNavigate } from "react-router";
import { RetainedTabRoutes } from "../src/RetainedTabRoutes";
import { usePageVisit } from "../src/page-visits";
import type { VirtuosoMessageListMethods } from "../src/chat-message-list/VirtuosoMessageList";

const dom = new JSDOM("<!doctype html><body></body>", {
  url: "https://example.test/",
});
const frames = new Map<number, FrameRequestCallback>();
let frameId = 0;
Object.assign(globalThis, {
  window: dom.window,
  document: dom.window.document,
  HTMLElement: dom.window.HTMLElement,
  Element: dom.window.Element,
  MutationObserver: dom.window.MutationObserver,
  ResizeObserver: class {
    observe() {}
    unobserve() {}
    disconnect() {}
  },
  requestAnimationFrame: (fn: FrameRequestCallback) => {
    frames.set(++frameId, fn);
    return frameId;
  },
  cancelAnimationFrame: (id: number) => frames.delete(id),
  IS_REACT_ACT_ENVIRONMENT: true,
});
const { createRoot } = await import("react-dom/client");
const { VirtuosoMockContext } = await import("react-virtuoso");
const { VirtuosoMessageList } = await import(
  "../src/chat-message-list/VirtuosoMessageList"
);
const tick = async () => {
  await act(async () => {
    await new Promise((resolve) => setTimeout(resolve, 50));
  });
  for (let n = 0; n < 5 && frames.size; n++) {
    await act(async () => {
      const current = [...frames.values()];
      frames.clear();
      current.forEach((fn) => fn(n * 16));
    });
  }
};

for (const initiallyEmpty of [false, true])
  test(`the actual message list retains its scroller across Activity and does not follow catch-up data (initially empty: ${initiallyEmpty})`, async () => {
    const container = document.createElement("main");
    document.body.append(container);
    const root = createRoot(container);
    let navigate!: ReturnType<typeof useNavigate>,
      update!: (value: number[]) => void;
    let scroller: HTMLElement | null = null;
    let methods: VirtuosoMessageListMethods<number, undefined> | null = null;
    const scrolls: number[] = [];
    let reveal = () => {};
    const onScroller = (element: HTMLElement | null) => {
      scroller = element;
      if (element) {
        Object.defineProperties(element, {
          scrollHeight: { configurable: true, get: () => 2000 },
          clientHeight: { configurable: true, get: () => 500 },
          offsetHeight: { configurable: true, get: () => 500 },
        });
        element.scrollTo = ((options: ScrollToOptions) => {
          scrolls.push(options.top ?? 0);
          element.scrollTop = options.top ?? 0;
          element.dispatchEvent(new dom.window.Event("scroll"));
        }) as typeof element.scrollTo;
      }
    };
    function Page({ items }: { items: number[] }) {
      const visit = usePageVisit();
      reveal = visit.reveal;
      const data = useMemo(() => ({ data: items }), [items]);
      const list = useRef<VirtuosoMessageListMethods<number, undefined>>(null);
      return (
        <VirtuosoMockContext.Provider
          value={{ viewportHeight: 500, itemHeight: 100 }}
        >
          <VirtuosoMessageList<number, undefined>
            ref={(value) => {
              list.current = value;
              methods = value;
            }}
            context={undefined}
            data={data}
            computeItemKey={({ data }) => data}
            ItemContent={({ data }) => <p>{data}</p>}
            preserveScrollPosition={visit.preservesViewport}
            stickToBottom={!initiallyEmpty}
            onScrollElementChange={onScroller}
          />
        </VirtuosoMockContext.Provider>
      );
    }
    function Host() {
      navigate = useNavigate();
      const [items, set] = useState(
        initiallyEmpty ? [] : [1, 2, 3, 4, 5, 6, 7, 8],
      );
      update = set;
      return (
        <RetainedTabRoutes
          tabs={[
            { path: "/", element: <Page items={items} /> },
            { path: "/feed", element: <p>Today</p> },
          ]}
        />
      );
    }
    try {
      await act(async () =>
        root.render(
          <MemoryRouter>
            <Host />
          </MemoryRouter>,
        ),
      );
      await tick();
      assert.ok(scroller);
      if (!initiallyEmpty)
        assert.ok(
          scrolls.length > 0,
          "the real virtualizer must issue its initial scroll in this harness",
        );
      const original = scroller as HTMLElement;
      const savedPosition = original.scrollTop;
      if (!initiallyEmpty) assert.ok(savedPosition > 0);
      await act(async () => navigate("/feed"));
      await act(async () => update([1, 2, 3, 4, 5, 6, 7, 8, 9, 10]));
      const beforeReturn = scrolls.length;
      await act(async () => navigate("/"));
      await tick();
      assert.equal(scroller, original);
      assert.equal(original.scrollTop, savedPosition);
      assert.equal(
        scrolls.length,
        beforeReturn,
        "catch-up replacement must not schedule bottom scrolling",
      );
      assert.equal(methods!.data.get().length, 10);
      if (initiallyEmpty) {
        await act(async () => reveal());
        await tick();
        assert.equal(
          scrolls.length,
          beforeReturn,
          "first history arriving while hidden cannot leave a deferred initial jump for user interaction",
        );
      }
    } finally {
      await act(async () => root.unmount());
      container.remove();
      frames.clear();
    }
  });
