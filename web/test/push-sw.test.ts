import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import vm from "node:vm";
import { launchTarget, parseWorkerMessage } from "../src/push-logic.ts";
import { PUSH_STATE_STORE, PUSH_STATE_URL } from "../src/push.ts";

const source = readFileSync(
  new URL("../public/push-sw.js", import.meta.url),
  "utf8",
);
const REGISTRATION = "0f8fad5b-d9cb-469f-a165-70867728950e";
const plain = <T>(value: T): T => JSON.parse(JSON.stringify(value));

interface FakeWindow {
  url: string;
  focused: boolean;
  visibilityState: "visible" | "hidden";
  focuses: number;
  messages: unknown[];
  focus(): Promise<void>;
  postMessage(message: unknown): void;
}
function appWindow(
  path = "/app/",
  focused = false,
  visibilityState: FakeWindow["visibilityState"] = "visible",
): FakeWindow {
  const client: FakeWindow = {
    url: `https://impo.ai${path}`,
    focused,
    visibilityState,
    focuses: 0,
    messages: [],
    focus: async () => {
      client.focuses++;
    },
    postMessage: (message) => client.messages.push(plain(message)),
  };
  return client;
}

interface Shown {
  title: string;
  body: string;
  tag: string;
  renotify: boolean;
  data: unknown;
  closed: boolean;
  close(): void;
}

function worker(
  options: { state?: unknown; windows?: FakeWindow[] } = {},
) {
  const state =
    "state" in options ? options.state : { registrationId: REGISTRATION };
  const listeners = new Map<string, (event: unknown) => void>();
  const shown: Shown[] = [];
  const opened: string[] = [];
  const windows = options.windows ?? [];
  const self = {
    location: { origin: "https://impo.ai" },
    addEventListener: (name: string, listener: (event: unknown) => void) =>
      listeners.set(name, listener),
    skipWaiting: async () => {},
    clients: {
      claim: async () => {},
      matchAll: async () => windows,
      openWindow: async (url: string) => void opened.push(url),
    },
    registration: {
      showNotification: async (
        title: string,
        shownOptions: { body: string; tag: string; renotify: boolean; data: unknown },
      ) => {
        const notification: Shown = {
          title,
          body: shownOptions.body,
          tag: shownOptions.tag,
          renotify: shownOptions.renotify,
          data: plain(shownOptions.data),
          closed: false,
          close: () => {
            notification.closed = true;
          },
        };
        shown.push(notification);
      },
    },
  };
  const caches = {
    open: async (name: string) => {
      assert.equal(name, PUSH_STATE_STORE);
      return {
        match: async (url: string) => {
          assert.equal(url, PUSH_STATE_URL);
          return state ? { json: async () => state } : undefined;
        },
      };
    },
  };
  vm.runInNewContext(source, { self, caches, URL });
  const dispatch = async (name: string, event: Record<string, unknown>) => {
    const waits: Promise<unknown>[] = [];
    listeners.get(name)!({
      ...event,
      waitUntil: (work: Promise<unknown>) => waits.push(work),
    });
    await Promise.all(waits);
  };
  const push = (data: Record<string, string>) =>
    dispatch("push", { data: { json: () => ({ data }) } });
  const click = async (data: unknown) => {
    const notification = {
      data,
      closed: false,
      close: () => {
        notification.closed = true;
      },
    };
    await dispatch("notificationclick", { notification });
    return notification;
  };
  return { push, click, shown, opened, windows };
}

const alert = (over: Record<string, string> = {}) => ({
  version: "1",
  eventId: "e1",
  ownerId: "o1",
  category: "tasks",
  targetId: "t1",
  sessionId: "s1",
  registrationId: REGISTRATION,
  expiresAt: new Date(Date.now() + 60_000).toISOString(),
  title: "Research today's AI news",
  body: "The result.",
  appBadge: "3",
  ...over,
});
const target = {
  eventId: "e1",
  ownerId: "o1",
  category: "tasks",
  targetId: "t1",
  registrationId: REGISTRATION,
  sessionId: "s1",
};

test("a session alert shows a notification tagged with its session, another alert with its event", async () => {
  const open = appWindow("/app/feed");
  const { push, shown } = worker({ windows: [open] });
  await push(alert());
  assert.equal(shown.length, 1);
  assert.equal(shown[0]!.title, "Research today's AI news");
  assert.equal(shown[0]!.body, "The result.");
  assert.equal(shown[0]!.tag, "s1");
  assert.equal(shown[0]!.renotify, true);
  assert.deepEqual(shown[0]!.data, target);
  assert.deepEqual(open.messages, [{ type: "impo:push", appBadge: "3" }]);
  assert.deepEqual(parseWorkerMessage(open.messages[0]), {
    kind: "alert",
    appBadge: 3,
  });
  await push(
    alert({ eventId: "e2", category: "reminders", targetId: "p1", sessionId: "s1" }),
  );
  assert.equal(shown[1]!.tag, "e2");
  assert.deepEqual(shown[1]!.data, {
    eventId: "e2",
    ownerId: "o1",
    category: "reminders",
    targetId: "p1",
    registrationId: REGISTRATION,
  });
});

test("every complete alert is shown: late, of any category, and while the app is focused", async () => {
  const focused = appWindow("/app/", true);
  const { push, shown } = worker({ windows: [focused] });
  await push(alert({ expiresAt: new Date(Date.now() - 1000).toISOString() }));
  await push(alert({ eventId: "e2", category: "brief", targetId: "b1" }));
  await push(alert({ eventId: "e3", category: "later", targetId: "x1" }));
  const { expiresAt: _expiresAt, appBadge: _appBadge, ...short } = alert({
    eventId: "e4",
    category: "chat",
    targetId: "s4",
    sessionId: "s4",
    body: "",
  });
  await push(short);
  assert.deepEqual(
    shown.map((notification) => notification.tag),
    ["s1", "e2", "e3", "s4"],
  );
  assert.equal(shown[3]!.body, "");
  assert.equal(focused.messages.length, 4);
  assert.deepEqual(focused.messages[3], { type: "impo:push" });
  assert.deepEqual(parseWorkerMessage(focused.messages[3]), { kind: "alert" });
});

test("nothing is shown for another registration, a signed-out browser or an incomplete message", async () => {
  const open = appWindow();
  const signedIn = worker({ windows: [open] });
  await signedIn.push(
    alert({ registrationId: "11111111-1111-4111-8111-111111111111" }),
  );
  await signedIn.push(alert({ title: " " }));
  await signedIn.push(alert({ targetId: "" }));
  await signedIn.push(alert({ category: "" }));
  await signedIn.push(alert({ version: "2" }));
  await signedIn.push({
    version: "1",
    type: "clear",
    sessionId: "s1",
    registrationId: REGISTRATION,
  });
  assert.equal(signedIn.shown.length, 0);
  assert.deepEqual(open.messages, []);
  const signedOut = worker({ state: null });
  await signedOut.push(alert());
  assert.equal(signedOut.shown.length, 0);
});

test("a click closes the notification, focuses an open app window and tells it where to go", async () => {
  const site = appWindow("/pricing", true);
  const hidden = appWindow("/app/tasks", false, "hidden");
  const visible = appWindow("/app/feed", false, "visible");
  const { click, opened } = worker({ windows: [site, hidden, visible] });
  const notification = await click(target);
  assert.equal(notification.closed, true);
  assert.equal(visible.focuses, 1);
  assert.deepEqual(visible.messages, [
    { type: "impo:open-notification", target },
  ]);
  assert.deepEqual(parseWorkerMessage(visible.messages[0]), {
    kind: "open",
    target: {
      ownerId: "o1",
      category: "tasks",
      targetId: "t1",
      sessionId: "s1",
      registrationId: REGISTRATION,
    },
  });
  assert.equal(hidden.focuses + site.focuses, 0);
  assert.deepEqual(hidden.messages.concat(site.messages), []);
  assert.deepEqual(opened, []);
});

test("a click with no app window opens the app at the destination", async () => {
  const { click, opened } = worker({ windows: [appWindow("/pricing", true)] });
  await click(target);
  assert.equal(opened.length, 1);
  const url = new URL(opened[0]!, "https://impo.ai");
  assert.equal(url.pathname, "/app/");
  assert.deepEqual(launchTarget(url.search), {
    ownerId: "o1",
    category: "tasks",
    targetId: "t1",
    sessionId: "s1",
    registrationId: REGISTRATION,
  });
});

test("a notification without a destination only closes", async () => {
  const open = appWindow();
  const { click, opened } = worker({ windows: [open] });
  const notification = await click(undefined);
  assert.equal(notification.closed, true);
  assert.equal(open.focuses, 0);
  assert.deepEqual(opened, []);
});

test("the worker reads the registration where the page writes it", () => {
  assert.ok(source.includes(`const STORE = "${PUSH_STATE_STORE}";`));
  assert.ok(source.includes(`const STATE_URL = "${PUSH_STATE_URL}";`));
});
