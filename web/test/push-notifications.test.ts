import test from "node:test";
import assert from "node:assert/strict";
import {
  PUSH_SCOPE,
  closePushNotifications,
  closeReadPushNotifications,
} from "../src/push-notifications.ts";

interface Shown {
  tag: string;
  data: unknown;
  closed: boolean;
  close(): void;
}
function shownAlert(tag: string, data: unknown): Shown {
  const notification: Shown = {
    tag,
    data,
    closed: false,
    close: () => {
      notification.closed = true;
    },
  };
  return notification;
}
const session = (sessionId: string, category = "tasks") =>
  shownAlert(sessionId, { ownerId: "o1", category, targetId: `t-${sessionId}`, sessionId });

function browser(shown: Shown[] | undefined) {
  const scopes: string[] = [];
  const filters: Array<string | undefined> = [];
  const registration = shown && {
    getNotifications: async (filter?: { tag?: string }) => {
      filters.push(filter?.tag);
      return shown.filter(
        (notification) =>
          !notification.closed && (!filter?.tag || notification.tag === filter.tag),
      );
    },
  };
  const serviceWorker = {
    getRegistration: async (scope: string) => {
      scopes.push(scope);
      return registration;
    },
  };
  const host = (globalThis as { navigator?: object }).navigator ?? {};
  Object.defineProperty(host, "serviceWorker", {
    value: serviceWorker,
    configurable: true,
  });
  if (!("navigator" in globalThis))
    Object.defineProperty(globalThis, "navigator", {
      value: host,
      configurable: true,
    });
  return { scopes, filters };
}

test("a read of a session closes that session's notifications only", async () => {
  const shown = [
    session("s1"),
    session("s2"),
    shownAlert("e5", { ownerId: "o1", category: "reminders", targetId: "p1" }),
  ];
  const { scopes, filters } = browser(shown);
  await closePushNotifications("s1");
  assert.deepEqual(
    shown.map((notification) => notification.closed),
    [true, false, false],
  );
  assert.deepEqual(scopes, [PUSH_SCOPE]);
  assert.deepEqual(filters, ["s1"]);
});

test("a page load closes the notifications of sessions that are read, and keeps the others", async () => {
  const shown = [
    session("s1"),
    session("s2"),
    session("s3", "chat"),
    shownAlert("e5", { ownerId: "o1", category: "reminders", targetId: "p1" }),
  ];
  const { filters } = browser(shown);
  await closeReadPushNotifications([{ sessionId: "S2" }]);
  assert.deepEqual(
    shown.map((notification) => notification.closed),
    [true, false, true, false],
  );
  assert.deepEqual(filters, [undefined]);
});

test("sign-out closes every notification", async () => {
  const shown = [
    session("s1"),
    shownAlert("e5", { ownerId: "o1", category: "reminders", targetId: "p1" }),
  ];
  browser(shown);
  await closePushNotifications();
  assert.deepEqual(
    shown.map((notification) => notification.closed),
    [true, true],
  );
});

test("a browser without the worker closes nothing and reports no error", async () => {
  browser(undefined);
  await closePushNotifications("s1");
  await closeReadPushNotifications([]);
});
