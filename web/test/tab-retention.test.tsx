import assert from "node:assert/strict";
import test from "node:test";
import { JSDOM } from "jsdom";
import { Activity, act, useEffect, useRef, useState } from "react";
import { createPortal } from "react-dom";
import {
  MemoryRouter,
  Route,
  useLocation,
  useNavigate,
  useParams,
} from "react-router";
import {
  QueryClient,
  QueryClientProvider,
  useQuery,
} from "@tanstack/react-query";
import {
  RetainedTabRoutes,
  useRetainedTabDestination,
} from "../src/RetainedTabRoutes";
import {
  TabResourceOwner,
  useTabResources,
} from "../src/retained-tab-resources";
import { useHoldToTalk } from "../src/HoldToTalk";
import { usePageFrame, usePageWork } from "../src/page-activity";
import { usePageVisit, useVisitSnapshot } from "../src/page-visits";

const dom = new JSDOM("<!doctype html><html><body></body></html>", {
  url: "https://example.test/app/",
});
Object.assign(globalThis, {
  window: dom.window,
  document: dom.window.document,
  HTMLElement: dom.window.HTMLElement,
  Element: dom.window.Element,
  IS_REACT_ACT_ENVIRONMENT: true,
});
const { createRoot } = await import("react-dom/client");
const settle = () => new Promise<void>((resolve) => setImmediate(resolve));

test("idle tab resources keep their complete model on hide and dispose on removal or account teardown", async () => {
  const container = document.createElement("main");
  document.body.append(container);
  const root = createRoot(container);
  let constructions = 0,
    disposals = 0,
    connected = 0;
  let update!: (value: {
    visible: boolean;
    card: boolean;
    scope: string;
  }) => void;
  let edit!: () => void;
  function Card() {
    const owner = useTabResources()!,
      key = useRef({}),
      model = useRef<{ value: number }>(undefined);
    const [value, show] = useState(0);
    useEffect(() => {
      if (!model.current) {
        constructions++;
        model.current = { value: 0 };
      }
      owner.attach(key.current, () => {
        disposals++;
        model.current = undefined;
      });
      connected++;
      show(model.current.value);
      edit = () => {
        show(++model.current!.value);
      };
      return () => {
        connected--;
        owner.detach(key.current);
      };
    }, [owner]);
    return <output>{value}</output>;
  }
  function Host() {
    const [state, setState] = useState({
      visible: true,
      card: true,
      scope: "alice",
    });
    update = setState;
    return (
      <TabResourceOwner key={state.scope} visible={state.visible}>
        <Activity mode={state.visible ? "visible" : "hidden"}>
          {state.card && <Card />}
        </Activity>
      </TabResourceOwner>
    );
  }
  try {
    await act(async () => root.render(<Host />));
    await act(async () => edit());
    await act(async () =>
      update({ visible: false, card: true, scope: "alice" }),
    );
    assert.equal(connected, 0);
    assert.equal(disposals, 0);
    await act(async () =>
      update({ visible: true, card: true, scope: "alice" }),
    );
    assert.equal(constructions, 1);
    assert.equal(container.textContent, "1");
    await act(async () =>
      update({ visible: true, card: false, scope: "alice" }),
    );
    assert.equal(disposals, 1, "visible card removal releases its model");
    await act(async () =>
      update({ visible: true, card: true, scope: "alice" }),
    );
    await act(async () =>
      update({ visible: false, card: false, scope: "alice" }),
    );
    await act(async () =>
      update({ visible: true, card: false, scope: "alice" }),
    );
    assert.equal(disposals, 2, "card removed while hidden is pruned on return");
    await act(async () =>
      update({ visible: true, card: true, scope: "alice" }),
    );
    await act(async () =>
      update({ visible: false, card: true, scope: "alice" }),
    );
    await act(async () => update({ visible: true, card: true, scope: "bob" }));
    assert.equal(disposals, 3, "old account's hidden model is released");
    assert.equal(container.textContent, "0");
  } finally {
    await act(async () => root.unmount());
    container.remove();
  }
  assert.equal(disposals, constructions);
});

test("hiding a retained composer ends its hold, keeping the words, and permits a fresh gesture on return", async () => {
  const container = document.createElement("main");
  document.body.append(container);
  const root = createRoot(container);
  let holding!: ReturnType<typeof useHoldToTalk>,
    setVisible!: (visible: boolean) => void;
  let began = 0,
    sent = 0,
    cancelled = 0,
    tapped = 0,
    interrupted = 0;
  function Composer() {
    holding = useHoldToTalk({
      mode: "voice",
      canHold: true,
      onBegin: () => began++,
      onSend: () => sent++,
      onCancel: () => cancelled++,
      onTap: () => tapped++,
      onInterrupt: () => interrupted++,
    });
    return <output>{String(holding.holding)}</output>;
  }
  function Host() {
    const [visible, set] = useState(true);
    setVisible = set;
    return (
      <Activity mode={visible ? "visible" : "hidden"}>
        <Composer />
      </Activity>
    );
  }
  const down = () =>
    holding.bar.onKeyDown({
      key: " ",
      repeat: false,
      preventDefault() {},
    } as never);
  try {
    await act(async () => root.render(<Host />));
    await act(async () => down());
    assert.equal(began, 1);
    await act(async () => setVisible(false));
    assert.equal(interrupted, 1);
    assert.equal(cancelled, 0);
    assert.equal(sent, 0);
    await act(async () => setVisible(true));
    assert.equal(holding.holding, false);
    await act(async () => down());
    assert.equal(began, 2);
    await act(async () =>
      holding.bar.onKeyUp({ key: " ", preventDefault() {} } as never),
    );
    assert.equal(tapped, 1, "a quick Space press is a tap: hands-free");
    assert.equal(sent, 0);
  } finally {
    await act(async () => root.unmount());
    container.remove();
  }
});

async function fixture(t: test.TestContext) {
  document.body.innerHTML = '<main id="astryx-app-shell-main"></main>';
  const container = document.getElementById("astryx-app-shell-main")!;
  const root = createRoot(container);
  const created: string[] = [],
    active = new Set<string>(),
    notices: string[] = [],
    consumed: string[] = [];
  const locations: Array<{ page: string; path: string; taskId?: string }> = [];
  const reads: string[] = [];
  const counters = new Map<string, () => void>();
  let navigate!: ReturnType<typeof useNavigate>,
    changeScope!: (scope: string) => void;
  const cache = new QueryClient({
    defaultOptions: { queries: { staleTime: Infinity, retry: false } },
  });
  function Page({ name, scope }: { name: string; scope: string }) {
    const id = `${scope}:${name}`,
      location = useLocation(),
      params = useParams();
    const [count, setCount] = useState(() => {
      created.push(id);
      return 0;
    });
    counters.set(id, () => setCount((value) => value + 1));
    locations.push({
      page: id,
      path: location.pathname,
      taskId: params.taskId,
    });
    useQuery({
      queryKey: [scope, name],
      queryFn: async () => {
        reads.push(id);
        return id;
      },
    });
    useEffect(() => {
      active.add(id);
      const notice = () => notices.push(id);
      window.addEventListener("retention-notice", notice);
      return () => {
        active.delete(id);
        window.removeEventListener("retention-notice", notice);
      };
    }, [id]);
    useEffect(() => {
      if (location.state?.draft) consumed.push(`${id}:${location.state.draft}`);
    }, [id, location.key]);
    return (
      <section data-page={id}>
        <input aria-label={id} defaultValue="" />
        <output>{count}</output>
        <article data-scroll={id} />
        {createPortal(<aside data-portal={id}>Portal</aside>, document.body)}
      </section>
    );
  }
  function Host() {
    navigate = useNavigate();
    const [scope, setScope] = useState("alice:live");
    changeScope = setScope;
    return (
      <RetainedTabRoutes
        key={scope}
        tabs={[
          { path: "/", element: <Page key="chat" name="chat" scope={scope} /> },
          {
            path: "/feed",
            element: <Page key="today" name="today" scope={scope} />,
          },
          {
            path: "/gadgets",
            element: <Page key="gadgets" name="gadgets" scope={scope} />,
          },
          {
            path: "/rewind",
            element: <Page key="rewind" name="rewind" scope={scope} />,
          },
        ]}
      >
        <Route
          path="/tasks/:taskId"
          element={<Page key="task" name="task" scope={scope} />}
        />
      </RetainedTabRoutes>
    );
  }
  await act(async () => {
    root.render(
      <QueryClientProvider client={cache}>
        <MemoryRouter>
          <Host />
        </MemoryRouter>
      </QueryClientProvider>,
    );
    await settle();
  });
  t.after(async () => {
    await act(async () => root.unmount());
    cache.clear();
    document.body.innerHTML = "";
  });
  return {
    container,
    created,
    active,
    notices,
    consumed,
    locations,
    reads,
    cache,
    page: (name = "chat", scope = "alice:live") =>
      document.querySelector<HTMLElement>(`[data-page="${scope}:${name}"]`),
    go: async (path: string, state?: object) => {
      await act(async () => {
        navigate(path, { state });
        await settle();
      });
    },
    scope: async (scope: string) => {
      await act(async () => {
        changeScope(scope);
        await settle();
      });
    },
    increment: async (name: string) => {
      await act(async () => counters.get(`alice:live:${name}`)!());
    },
    notice: async () => {
      await act(async () =>
        window.dispatchEvent(new dom.window.Event("retention-notice")),
      );
    },
  };
}

test("primary tabs are lazy and preserve their React instance, local state and DOM across repeated switches", async (t) => {
  const f = await fixture(t);
  assert.deepEqual(f.created, ["alice:live:chat"]);
  const chat = f.page()!,
    input = chat.querySelector("input")!,
    scroll = chat.querySelector<HTMLElement>("article")!;
  input.value = "Unsent draft";
  scroll.scrollTop = 321;
  await f.increment("chat");
  for (let i = 0; i < 4; i++) {
    await f.go("/feed");
    await f.go("/gadgets");
    await f.go("/rewind");
    await f.go("/");
  }
  assert.deepEqual(f.created, [
    "alice:live:chat",
    "alice:live:today",
    "alice:live:gadgets",
    "alice:live:rewind",
  ]);
  assert.equal(f.page(), chat);
  assert.equal(input.value, "Unsent draft");
  assert.equal(scroll.scrollTop, 321);
  assert.equal(chat.querySelector("output")?.textContent, "1");
});

test("hidden pages stop effects, portals and query observers; cached reselect does not duplicate reads", async (t) => {
  const f = await fixture(t);
  await f.go("/feed");
  assert.deepEqual([...f.active], ["alice:live:today"]);
  await f.notice();
  assert.deepEqual(f.notices, ["alice:live:today"]);
  assert.equal(f.page()?.style.display, "none");
  assert.equal(
    document.querySelector<HTMLElement>('[data-portal="alice:live:chat"]')
      ?.style.display,
    "none",
  );
  await act(async () => {
    await f.cache.invalidateQueries({ queryKey: ["alice:live", "chat"] });
  });
  assert.equal(
    f.reads.filter((id) => id === "alice:live:chat").length,
    1,
    "hidden query must not refetch",
  );
  await f.go("/");
  await act(settle);
  assert.equal(
    f.reads.filter((id) => id === "alice:live:chat").length,
    2,
    "one invalidated read on return",
  );
  await f.go("/feed");
  await f.go("/");
  assert.equal(
    f.reads.filter((id) => id === "alice:live:chat").length,
    2,
    "fresh cached query stays cached",
  );
});

test("a retained page keeps its own router location and params while only the active page consumes deep links", async (t) => {
  const f = await fixture(t);
  await f.go("/rewind?note=first");
  await f.go("/tasks/task-42", { draft: "For a task" });
  assert.deepEqual(f.consumed, ["alice:live:task:For a task"]);
  assert.ok(
    f.locations
      .filter((entry) => entry.page === "alice:live:chat")
      .every((entry) => entry.path === "/" && entry.taskId === undefined),
  );
  assert.ok(
    f.locations
      .filter((entry) => entry.page === "alice:live:rewind")
      .every((entry) => entry.path === "/rewind" && entry.taskId === undefined),
  );
  await f.go("/", { draft: "For Chat" });
  assert.deepEqual(f.consumed, [
    "alice:live:task:For a task",
    "alice:live:chat:For Chat",
  ]);
  assert.equal(f.created.filter((id) => id === "alice:live:chat").length, 1);
});

test("each primary tab restores the shared app-shell scroll position", async (t) => {
  const f = await fixture(t);
  f.container.scrollTop = 418;
  f.container.dispatchEvent(new dom.window.Event("scroll"));
  await f.go("/feed");
  assert.equal(f.container.scrollTop, 0);
  f.container.scrollTop = 905;
  f.container.dispatchEvent(new dom.window.Event("scroll"));
  await f.go("/");
  assert.equal(f.container.scrollTop, 418);
  await f.go("/feed");
  assert.equal(f.container.scrollTop, 905);
});

test("account and mode replacement discard all retained pages and subscriptions", async (t) => {
  const f = await fixture(t);
  await f.go("/feed");
  await f.go("/");
  const old = f.page();
  await f.scope("bob:live");
  assert.equal(f.page("chat", "alice:live"), null);
  assert.deepEqual([...f.active], ["bob:live:chat"]);
  assert.equal(
    f.page("today", "bob:live"),
    null,
    "unvisited new account remains lazy",
  );
  assert.notEqual(f.page("chat", "bob:live"), old);
  await f.scope("bob:fixture");
  assert.equal(f.page("chat", "bob:live"), null);
  assert.deepEqual([...f.active], ["bob:fixture:chat"]);
});

test("late page work cannot navigate or focus after hiding, returning or changing account", async () => {
  const container = document.createElement("main");
  document.body.append(container);
  const root = createRoot(container);
  let start!: ReturnType<typeof usePageWork>,
    setState!: (state: { shown: boolean; account: string }) => void;
  function Page() {
    start = usePageWork();
    return <input />;
  }
  function Host() {
    const [state, update] = useState({ shown: true, account: "alice" });
    setState = update;
    return (
      <Activity key={state.account} mode={state.shown ? "visible" : "hidden"}>
        <Page />
      </Activity>
    );
  }
  try {
    await act(async () => root.render(<Host />));
    const oldWork = start();
    assert.ok(oldWork());
    await act(async () => setState({ shown: false, account: "alice" }));
    assert.equal(oldWork(), false);
    await act(async () => setState({ shown: true, account: "alice" }));
    assert.equal(oldWork(), false);
    const newWork = start();
    assert.ok(newWork());
    await act(async () => setState({ shown: true, account: "bob" }));
    assert.equal(newWork(), false);
    assert.ok(start()());
  } finally {
    await act(async () => root.unmount());
    container.remove();
  }
});

test("New marks snapshot each visible visit while the page, draft and viewport remain retained", async () => {
  const container = document.createElement("main");
  document.body.append(container);
  const root = createRoot(container);
  let navigate!: ReturnType<typeof useNavigate>,
    position!: (value: number | undefined) => void,
    constructions = 0;
  function Page({ current }: { current: number | undefined }) {
    const [draft] = useState(() => {
      constructions++;
      return "unsent";
    });
    const seen = useVisitSnapshot(current);
    return (
      <article data-visit-page>
        <input defaultValue={draft} />
        <output>{seen ?? "unknown"}</output>
      </article>
    );
  }
  function Host() {
    navigate = useNavigate();
    const [current, set] = useState<number>();
    position = set;
    return (
      <RetainedTabRoutes
        tabs={[
          { path: "/feed", element: <Page current={current} /> },
          { path: "/gadgets", element: <p>Gadgets</p> },
        ]}
      />
    );
  }
  const go = (path: string) =>
    act(async () => {
      navigate(path);
    });
  try {
    await act(async () =>
      root.render(
        <MemoryRouter initialEntries={["/feed"]}>
          <Host />
        </MemoryRouter>,
      ),
    );
    const page = container.querySelector<HTMLElement>("[data-visit-page]")!;
    const value = () => page.querySelector("output")!.textContent;
    page.scrollTop = 180;
    page.querySelector("input")!.value = "edited draft";
    assert.equal(value(), "unknown");
    await act(async () => position(1));
    assert.equal(value(), "1");
    await act(async () => position(3));
    assert.equal(
      value(),
      "1",
      "reading during a visit keeps that visit's New marks",
    );
    await go("/gadgets");
    await act(async () => position(6));
    assert.equal(value(), "1", "hidden updates do not create another visit");
    await go("/feed");
    assert.equal(value(), "6", "returning uses the current read position");
    assert.equal(container.querySelector("[data-visit-page]"), page);
    assert.equal(page.scrollTop, 180);
    assert.equal(page.querySelector("input")!.value, "edited draft");
    await act(async () => position(9));
    assert.equal(value(), "6");
    await go("/gadgets");
    await go("/feed");
    assert.equal(value(), "9");
    await go("/gadgets");
    await act(async () => position(Number.MAX_SAFE_INTEGER));
    await go("/feed");
    assert.equal(value(), String(Number.MAX_SAFE_INTEGER));
    await go("/gadgets");
    await act(async () => position(12));
    await go("/feed");
    assert.equal(
      value(),
      "12",
      "a prior all-read sentinel cannot pin future visits",
    );
    assert.equal(constructions, 1);
  } finally {
    await act(async () => root.unmount());
    container.remove();
  }
});

test("returning snapshots are independent from automatic following and explicit viewport reveal", async () => {
  const container = document.createElement("main");
  document.body.append(container);
  const root = createRoot(container);
  let navigate!: ReturnType<typeof useNavigate>,
    update!: (value: number) => void;
  let follows = 0,
    creations = 0;
  function Page({ revision }: { revision: number }) {
    const visit = usePageVisit();
    const seen = useVisitSnapshot(revision);
    const page = useRef<HTMLElement>(null);
    const [draft] = useState(() => {
      creations++;
      return "draft";
    });
    useEffect(() => {
      if (!visit.preservesViewport) {
        follows++;
        page.current!.scrollTop = revision * 100;
      }
    }, [revision, visit.preservesViewport]);
    return (
      <article ref={page} data-follow-page>
        <output>{seen}</output>
        <input defaultValue={draft} />
        <button onClick={visit.reveal}>Latest</button>
      </article>
    );
  }
  function Host() {
    navigate = useNavigate();
    const [revision, set] = useState(1);
    update = set;
    return (
      <RetainedTabRoutes
        tabs={[
          { path: "/", element: <Page revision={revision} /> },
          { path: "/feed", element: <p>Today</p> },
        ]}
      />
    );
  }
  const go = (path: string) =>
    act(async () => {
      navigate(path);
    });
  try {
    await act(async () =>
      root.render(
        <MemoryRouter>
          <Host />
        </MemoryRouter>,
      ),
    );
    const page = container.querySelector<HTMLElement>("[data-follow-page]")!;
    assert.equal(follows, 1);
    page.scrollTop = 175;
    await go("/feed");
    await act(async () => update(4));
    assert.equal(follows, 1, "hidden catch-up cannot run page effects");
    await go("/");
    assert.equal(page.querySelector("output")!.textContent, "4");
    assert.equal(
      page.scrollTop,
      175,
      "return refreshes New without following catch-up data",
    );
    assert.equal(follows, 1);
    await act(async () => update(5));
    assert.equal(
      page.scrollTop,
      175,
      "live updates do not override the restored viewport",
    );
    await act(async () => page.querySelector("button")!.click());
    assert.equal(page.scrollTop, 500, "explicit Latest releases the viewport");
    assert.equal(
      page.querySelector("output")!.textContent,
      "4",
      "reveal does not create another read visit",
    );
    await go("/feed");
    await act(async () => update(8));
    await go("/");
    assert.equal(
      page.scrollTop,
      500,
      "the next ordinary return preserves again",
    );
    assert.equal(page.querySelector("output")!.textContent, "8");
    assert.equal(creations, 1);
  } finally {
    await act(async () => root.unmount());
    container.remove();
  }
});

test("a hidden pending read frame is cancelled and the returning page can schedule reads again", async () => {
  const oldRequest = globalThis.requestAnimationFrame,
    oldCancel = globalThis.cancelAnimationFrame;
  const pending = new Map<number, FrameRequestCallback>();
  let next = 0;
  globalThis.requestAnimationFrame = (callback) => {
    pending.set(++next, callback);
    return next;
  };
  globalThis.cancelAnimationFrame = (id) => {
    pending.delete(id);
  };
  const container = document.createElement("main");
  document.body.append(container);
  const root = createRoot(container);
  let read!: ReturnType<typeof usePageFrame>,
    visible!: (value: boolean) => void,
    reads = 0;
  function Page() {
    read = usePageFrame();
    return <p>Chat</p>;
  }
  function Host() {
    const [shown, set] = useState(true);
    visible = set;
    return (
      <Activity mode={shown ? "visible" : "hidden"}>
        <Page />
      </Activity>
    );
  }
  try {
    await act(async () => root.render(<Host />));
    read(() => reads++);
    read(() => reads++);
    assert.equal(pending.size, 1, "one frame per visible batch");
    const obsolete = [...pending.values()][0];
    await act(async () => visible(false));
    assert.equal(pending.size, 0);
    assert.equal(reads, 0);
    read(() => reads++);
    assert.equal(pending.size, 0);
    await act(async () => visible(true));
    read(() => reads++);
    assert.equal(pending.size, 1, "cleanup must clear the pending marker too");
    obsolete(1);
    assert.equal(
      reads,
      0,
      "a late callback cannot read hidden content or clear a newer frame",
    );
    read(() => reads++);
    assert.equal(pending.size, 1);
    const callback = [...pending.values()][0];
    pending.clear();
    callback(2);
    assert.equal(reads, 1);
  } finally {
    await act(async () => root.unmount());
    container.remove();
    globalThis.requestAnimationFrame = oldRequest;
    globalThis.cancelAnimationFrame = oldCancel;
  }
});

test("tab buttons restore page query state while explicit deep links and account reset take precedence", async () => {
  const container = document.createElement("main");
  document.body.append(container);
  const root = createRoot(container);
  let go!: ReturnType<typeof useNavigate>,
    target!: (path: string) => string,
    changeScope!: (value: string) => void;
  let shown!: ReturnType<typeof useLocation>;
  function Page() {
    return <p>Page</p>;
  }
  const tabs = [
    { path: "/feed", element: <Page /> },
    { path: "/rewind", element: <Page /> },
  ];
  function Host() {
    go = useNavigate();
    shown = useLocation();
    const [scope, setScope] = useState("alice:live");
    changeScope = setScope;
    target = useRetainedTabDestination(tabs, scope);
    return <RetainedTabRoutes key={scope} tabs={tabs} />;
  }
  try {
    await act(async () =>
      root.render(
        <MemoryRouter initialEntries={["/feed"]}>
          <Host />
        </MemoryRouter>,
      ),
    );
    await act(async () =>
      go("/rewind?note=first#quote-2", { state: { draft: "one-shot action" } }),
    );
    await act(async () => go("/feed"));
    await act(async () => go(target("/rewind")));
    assert.equal(shown.search + shown.hash, "?note=first#quote-2");
    assert.equal(shown.state, null);
    await act(async () => go("/rewind?note=second"));
    await act(async () => go("/feed"));
    assert.equal(target("/rewind"), "/rewind?note=second");
    await act(async () => changeScope("bob:live"));
    assert.equal(target("/rewind"), "/rewind");
    await act(async () => go(target("/rewind")));
    assert.equal(shown.search, "");
  } finally {
    await act(async () => root.unmount());
    container.remove();
  }
});
