import test from "node:test";
import assert from "node:assert/strict";
import {
  SESSION_LIST_LIMIT,
  alertPath,
  alertSpace,
  firebaseWebConfig,
  launchTarget,
  nextRevision,
  parseAlertTarget,
  parseWorkerMessage,
  pushSwitch,
  pushSyncStep,
  readInstallation,
  readNotifications,
  readRegistration,
  withoutLaunchTarget,
  workerState,
  writeRegistration,
  type PushStorage,
} from "../src/push-logic.ts";

const REGISTRATION = "0f8fad5b-d9cb-469f-a165-70867728950e";

function memory() {
  const data = new Map<string, string>();
  const storage: PushStorage = {
    getItem: (key) => data.get(key) ?? null,
    setItem: (key, value) => void data.set(key, value),
    removeItem: (key) => void data.delete(key),
  };
  return { storage, data };
}
function ids(...values: string[]) {
  const left = [...values];
  return () => left.shift() ?? "99999999-9999-4999-8999-999999999999";
}

test("an alert opens the destination of its category", () => {
  assert.equal(alertPath({ category: "chat", targetId: "c1" }), "/");
  assert.equal(alertPath({ category: "tasks", targetId: "t1" }), "/tasks/t1");
  assert.equal(
    alertPath({ category: "scheduledTasks", targetId: "t2" }),
    "/tasks/t2",
  );
  assert.equal(alertPath({ category: "reminders", targetId: "p1" }), "/triggers");
  assert.equal(alertPath({ category: "brief", targetId: "b1" }), "/feed");
  assert.equal(alertPath({ category: "gadgets", targetId: "g1" }), "/gadgets");
  assert.equal(
    alertPath({ category: "gadgets", targetId: "G1" }, ["g0", "g1"]),
    "/gadgets/g1",
  );
  assert.equal(
    alertPath({ category: "family", targetId: "f1" }),
    "/settings#family",
  );
});

test("an alert opens in its Family, or in Personal for any other owner", () => {
  assert.equal(alertSpace("FAM1", ["fam1", "fam2"]), "fam1");
  assert.equal(alertSpace("me", ["fam1"]), undefined);
  assert.equal(alertSpace("me", []), undefined);
});

test("a destination is read only when it is complete and safe to put in a path", () => {
  const target = {
    ownerId: "o1",
    category: "tasks",
    targetId: "t1",
    sessionId: "s1",
    registrationId: REGISTRATION,
    eventId: "e1",
  };
  assert.deepEqual(parseAlertTarget(target), {
    ownerId: "o1",
    category: "tasks",
    targetId: "t1",
    sessionId: "s1",
    registrationId: REGISTRATION,
  });
  assert.deepEqual(
    parseAlertTarget({ ownerId: "o1", category: "brief", targetId: "b1" }),
    { ownerId: "o1", category: "brief", targetId: "b1" },
  );
  for (const broken of [
    null,
    "tasks",
    { ...target, category: "other" },
    { ...target, targetId: "../settings" },
    { ...target, targetId: "" },
    { ...target, ownerId: 3 },
  ])
    assert.equal(parseAlertTarget(broken), undefined);
  assert.equal(
    parseAlertTarget({ ...target, registrationId: "nope" })?.registrationId,
    undefined,
  );
});

test("the launch parameter carries a destination and is removed once read", () => {
  const target = { ownerId: "o1", category: "chat", targetId: "c1" };
  const search = `?push=${encodeURIComponent(JSON.stringify(target))}&x=1`;
  assert.deepEqual(launchTarget(search), target);
  assert.equal(withoutLaunchTarget(search), "?x=1");
  assert.equal(withoutLaunchTarget("?push=%7B%7D"), "");
  assert.equal(launchTarget(""), undefined);
  assert.equal(launchTarget("?push=nope"), undefined);
  assert.equal(launchTarget(`?push=${"x".repeat(3000)}`), undefined);
});

test("the worker tells the page about a shown alert and about a click; anything else is ignored", () => {
  assert.deepEqual(parseWorkerMessage({ type: "impo:push" }), { kind: "alert" });
  assert.deepEqual(parseWorkerMessage({ type: "impo:push", appBadge: "0" }), {
    kind: "alert",
    appBadge: 0,
  });
  assert.deepEqual(parseWorkerMessage({ type: "impo:push", appBadge: "-1" }), {
    kind: "alert",
  });
  assert.deepEqual(
    parseWorkerMessage({
      type: "impo:open-notification",
      target: { ownerId: "o1", category: "chat", targetId: "c1" },
    }),
    { kind: "open", target: { ownerId: "o1", category: "chat", targetId: "c1" } },
  );
  assert.equal(
    parseWorkerMessage({ type: "impo:open-notification", target: {} }),
    undefined,
  );
  assert.equal(parseWorkerMessage({ type: "other" }), undefined);
  assert.equal(parseWorkerMessage("impo:push"), undefined);
});

test("the installation is made once and its revision only grows", () => {
  const { storage } = memory();
  const made = readInstallation(
    storage,
    ids(
      "11111111-1111-4111-8111-111111111111",
      "22222222-2222-4222-8222-222222222222",
    ),
  );
  assert.deepEqual(made, {
    id: "11111111-1111-4111-8111-111111111111",
    secret: "22222222-2222-4222-8222-222222222222",
    revision: 0,
  });
  const again = readInstallation(storage, () => {
    throw new Error("a kept installation is not made again");
  });
  assert.deepEqual(again, made);
  const first = nextRevision(storage, made!);
  assert.equal(first?.revision, 1);
  const second = nextRevision(storage, readInstallation(storage)!);
  assert.equal(second?.revision, 2);
  assert.equal(readInstallation(storage)?.revision, 2);
  assert.equal(readInstallation(storage)?.id, made!.id);
});

test("an installation that cannot be kept is not used", () => {
  const broken: PushStorage = {
    getItem: () => null,
    setItem: () => {
      throw new Error("full");
    },
    removeItem: () => {},
  };
  assert.equal(readInstallation(broken), undefined);
  assert.equal(
    nextRevision(broken, {
      id: "11111111-1111-4111-8111-111111111111",
      secret: "22222222-2222-4222-8222-222222222222",
      revision: 3,
    }),
    undefined,
  );
});

test("the registration belongs to one account and is dropped on sign-out", () => {
  const { storage } = memory();
  assert.equal(readRegistration(storage, "alice"), undefined);
  writeRegistration(storage, {
    account: "alice",
    registrationId: REGISTRATION,
    enabled: true,
    tokenDigest: "abc",
  });
  assert.deepEqual(readRegistration(storage, "alice"), {
    account: "alice",
    registrationId: REGISTRATION,
    enabled: true,
    tokenDigest: "abc",
  });
  assert.equal(readRegistration(storage, "bob"), undefined);
  writeRegistration(storage, undefined);
  assert.equal(readRegistration(storage, "alice"), undefined);
});

test("the switch is on only with permission and the person's choice", () => {
  const on = { supported: true, permission: "granted", enabled: true } as const;
  assert.equal(pushSwitch(on), "on");
  assert.equal(pushSwitch({ ...on, enabled: false }), "off");
  assert.equal(pushSwitch({ ...on, permission: "default" }), "off");
  assert.equal(pushSwitch({ ...on, permission: "denied" }), "blocked");
  assert.equal(pushSwitch({ ...on, supported: false }), "unsupported");
  assert.equal(pushSwitch({ ...on, permission: undefined }), "unsupported");
});

test("the installation is written again only when the token or the permission changed", () => {
  const registration = {
    account: "alice",
    registrationId: REGISTRATION,
    enabled: true,
    tokenDigest: "abc",
  };
  assert.deepEqual(
    pushSyncStep({ registration, permission: "granted", tokenDigest: "abc" }),
    { kind: "none" },
  );
  assert.deepEqual(
    pushSyncStep({ registration, permission: "granted", tokenDigest: "def" }),
    { kind: "register", tokenDigest: "def" },
  );
  assert.deepEqual(
    pushSyncStep({ registration, permission: "granted", tokenDigest: undefined }),
    { kind: "none" },
  );
  assert.deepEqual(
    pushSyncStep({ registration, permission: "denied", tokenDigest: undefined }),
    { kind: "disable" },
  );
  assert.deepEqual(
    pushSyncStep({
      registration: { ...registration, enabled: false },
      permission: "denied",
      tokenDigest: undefined,
    }),
    { kind: "none" },
  );
  assert.deepEqual(
    pushSyncStep({
      registration: undefined,
      permission: "granted",
      tokenDigest: "abc",
    }),
    { kind: "none" },
  );
});

test("the Firebase config comes from the build, complete or not at all", () => {
  const env = {
    VITE_FIREBASE_API_KEY: "key",
    VITE_FIREBASE_PROJECT_ID: "project",
    VITE_FIREBASE_MESSAGING_SENDER_ID: "123",
    VITE_FIREBASE_APP_ID: "1:123:web:abc",
    VITE_FIREBASE_VAPID_KEY: " vapid ",
  };
  assert.deepEqual(firebaseWebConfig(env), {
    apiKey: "key",
    projectId: "project",
    messagingSenderId: "123",
    appId: "1:123:web:abc",
    vapidKey: "vapid",
  });
  assert.equal(
    firebaseWebConfig({ ...env, VITE_FIREBASE_VAPID_KEY: "" }),
    undefined,
  );
  assert.equal(firebaseWebConfig({}), undefined);
});

test("the worker is told the registration only while notifications are on", () => {
  const registration = {
    account: "alice",
    registrationId: REGISTRATION,
    enabled: true,
    tokenDigest: "abc",
  };
  assert.deepEqual(workerState(registration), { registrationId: REGISTRATION });
  assert.equal(workerState({ ...registration, enabled: false }), null);
  assert.equal(workerState(undefined), null);
});

test("the notifications of sessions that are read are the ones to close", () => {
  const of = (category: string, targetId: string, sessionId?: string) => ({
    data: { ownerId: "o1", category, targetId, ...(sessionId ? { sessionId } : {}) },
  });
  const read = of("tasks", "t1", "s1");
  const unread = of("tasks", "t2", "S2");
  const mainChat = of("chat", "s3", "s3");
  const reminder = of("reminders", "p1");
  const foreign = { data: "other" };
  const bare = {};
  const shown = [read, unread, mainChat, reminder, foreign, bare];
  assert.deepEqual(readNotifications(shown, [{ sessionId: "s2" }]), [
    read,
    mainChat,
  ]);
  assert.deepEqual(
    readNotifications(shown, [{ sessionId: "s1" }, { sessionId: "s2" }, { sessionId: "s3" }]),
    [],
  );
  assert.deepEqual(readNotifications(shown, []), [read, unread, mainChat]);
  assert.deepEqual(readNotifications([], [{ sessionId: "s2" }]), []);
});

test("a full session list may be cut, so nothing is closed from it", () => {
  assert.equal(SESSION_LIST_LIMIT, 200);
  const shown = [{ data: { ownerId: "o1", category: "tasks", targetId: "t1", sessionId: "s1" } }];
  const rows = (count: number) =>
    Array.from({ length: count }, (_, index) => ({ sessionId: `u${index}` }));
  assert.equal(readNotifications(shown, rows(199)).length, 1);
  assert.equal(readNotifications(shown, rows(200)).length, 0);
});
