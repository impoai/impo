import test from "node:test";
import assert from "node:assert/strict";
import { ImpoClient } from "../src/api/client";
import {
  SESSION_LIST_LIMIT,
  alertPath,
  alertSpace,
  consumeAlert,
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
  type OpenAlertTarget,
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
  assert.equal(alertPath({ category: "tasks", targetId: "t1" }), "/");
  assert.equal(
    alertPath({ category: "scheduledTasks", targetId: "t2" }),
    "/",
  );
  assert.equal(alertPath({ category: "reminders", targetId: "p1" }), "/triggers?reminder=p1");
  assert.equal(alertPath({ category: "brief", targetId: "b1" }), "/feed?post=b1");
  assert.equal(alertPath({ category: "gadgets", targetId: "g1" }), "/gadgets");
  assert.equal(
    alertPath({ category: "gadgets", targetId: "G1" }, [{ pairingId: "g0" }, { pairingId: "g1" }]),
    "/gadgets/g1",
  );
  assert.equal(
    alertPath({ category: "family", targetId: "f1" }),
    "/settings?space=1#family",
  );
});

test("a task alert opens a known Gadget or the Main Chat for this space", () => {
  const target = { category: "tasks", targetId: "TaskA" } as const;
  const gadgets = [{ pairingId: "PairA", conversation: { taskId: "taska" } }];
  assert.equal(alertPath(target, gadgets), "/gadgets/PairA");
  assert.equal(alertPath(target, []), "/");
});

test("a Personal-addressed invite opens the exact invitation without leaving a Group-only space", () => {
  const invite: OpenAlertTarget = { ownerId: "me", category: "family", targetId: "invite1" };
  const input = { owner: "group1", account: "me", gate: true, contexts: [{ ownerId: "group2", kind: "family" }] };
  const picked = consumeAlert(invite, { ...input, familyOnly: true });
  assert.deepEqual(picked.open, { target: invite, space: "group1", receivedInvite: true });
  assert.equal(alertPath(invite, [], picked.open?.receivedInvite), "/settings?received=1&invite=invite1&space=1#family");
  assert.equal(consumeAlert(invite, input).open?.space, undefined);
  assert.equal(consumeAlert({ ...invite, ownerId: "group2" }, { ...input, familyOnly: true }).open?.space, "group2");
});

test("an alert opens in the space GET /contexts lists for its owner, after this launch's reads", () => {
  const contexts = [
    { ownerId: "me", kind: "personal" },
    { ownerId: "fam1", kind: "family" },
    { ownerId: "fam2", kind: "family" },
  ];
  const open = (space: string | undefined) => ({ kind: "open", space });
  assert.deepEqual(alertSpace("FAM1", { owner: undefined, gate: true, contexts }), open("fam1"));
  assert.deepEqual(alertSpace("fam1", { owner: "fam2", gate: true, contexts }), open("fam1"));
  assert.deepEqual(alertSpace("me", { owner: "fam1", gate: true, contexts }), open(undefined));
  assert.deepEqual(alertSpace("me", { owner: undefined, gate: true, contexts }), open(undefined));
  assert.deepEqual(alertSpace("FAM2", { owner: "fam2", gate: undefined, contexts: undefined }), open("fam2"));
  assert.deepEqual(alertSpace("fam1", { owner: "fam2", gate: undefined, contexts: undefined }), { kind: "wait" });
  assert.deepEqual(alertSpace("fam1", { owner: undefined, gate: true, contexts: undefined }), { kind: "wait" });
  assert.deepEqual(alertSpace("me", { owner: undefined, gate: false, contexts: undefined }), open(undefined));
  assert.deepEqual(alertSpace("me", { owner: "fam1", gate: false, contexts: undefined }), { kind: "wait" });
  assert.deepEqual(alertSpace("gone", { owner: undefined, gate: true, contexts }), { kind: "drop" });
});

const keptFamilies = { fam1: { name: "The Lins", people: [] } };
const groupAlert: OpenAlertTarget = { ownerId: "FAM1", category: "tasks", targetId: "task1" };

test("a tap switches to a kept Group before the profile and contexts reads answer", () => {
  const cold = { owner: "fam2", gate: undefined, contexts: undefined, keptFamilies };
  assert.deepEqual(alertSpace(groupAlert.ownerId, cold), { kind: "open", space: "fam1" });
  assert.deepEqual(alertSpace(groupAlert.ownerId, { ...cold, gate: true }), { kind: "open", space: "fam1" });
  assert.deepEqual(alertSpace(groupAlert.ownerId, { ...cold, gate: true, contexts: [] }), { kind: "drop" });
});

test("an unknown Group alert stays pending until this launch's reads name it", () => {
  const unknown = { ...groupAlert, ownerId: "new-group" };
  const cold = { owner: undefined, gate: undefined, contexts: undefined, keptFamilies };
  const contexts = [{ kind: "family", ownerId: "new-group" }];
  assert.equal(consumeAlert(unknown, cold).pending, unknown);
  assert.equal(consumeAlert(unknown, { ...cold, gate: true }).pending, unknown);
  assert.equal(consumeAlert(unknown, { ...cold, contexts }).pending, unknown);
  assert.deepEqual(consumeAlert(unknown, { ...cold, gate: true, contexts }), {
    pending: undefined,
    open: { target: unknown, space: "new-group" },
  });
});

test("a tap is consumed before a kept Group refuses access, so Personal does not switch again", async () => {
  const cold = { owner: undefined, gate: undefined, contexts: undefined, keptFamilies };
  const next = consumeAlert(groupAlert, cold);
  assert.deepEqual(next.open, { target: groupAlert, space: "fam1" });
  let owner: string | undefined = next.open.space;
  const api = new ImpoClient("person", async () => "test", async () =>
    Response.json({ error: { code: "owner_unavailable" } }, { status: 403 }),
  ).forOwner(owner);
  api.onOwnerUnavailable = () => { owner = undefined; };
  await assert.rejects(api.get("/profile"), { code: "owner_unavailable" });
  assert.equal(owner, undefined);
  const contexts = [{ kind: "family", ownerId: "fam1" }];
  assert.deepEqual(consumeAlert(next.pending, { ...cold, owner, gate: true, contexts }), { pending: undefined });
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

test("the installation is written again when the token or the permission changed, or after seven days", () => {
  const registration = {
    account: "alice",
    registrationId: REGISTRATION,
    enabled: true,
    tokenDigest: "abc",
    registeredAt: 1,
  };
  const now = 2;
  assert.deepEqual(
    pushSyncStep({ now, registration, permission: "granted", tokenDigest: "abc" }),
    { kind: "none" },
  );
  assert.deepEqual(
    pushSyncStep({ now, registration, permission: "granted", tokenDigest: "def" }),
    { kind: "register", tokenDigest: "def" },
  );
  assert.deepEqual(
    pushSyncStep({ now, registration, permission: "granted", tokenDigest: undefined }),
    { kind: "none" },
  );
  assert.deepEqual(
    pushSyncStep({ now, registration, permission: "denied", tokenDigest: undefined }),
    { kind: "disable" },
  );
  assert.deepEqual(
    pushSyncStep({
      now,
      registration: { ...registration, enabled: false },
      permission: "denied",
      tokenDigest: undefined,
    }),
    { kind: "none" },
  );
  assert.deepEqual(
    pushSyncStep({
      now,
      registration: undefined,
      permission: "granted",
      tokenDigest: "abc",
    }),
    { kind: "none" },
  );
  assert.deepEqual(
    pushSyncStep({ now: 1 + 7 * 86_400_000, registration, permission: "granted", tokenDigest: "abc" }),
    { kind: "register", tokenDigest: "abc" },
  );
  assert.deepEqual(
    pushSyncStep({ now, registration: { ...registration, registeredAt: undefined }, permission: "granted", tokenDigest: "abc" }),
    { kind: "register", tokenDigest: "abc" },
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
