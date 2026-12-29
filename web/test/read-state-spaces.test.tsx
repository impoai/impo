import test from "node:test";
import assert from "node:assert/strict";
import { JSDOM } from "jsdom";
import { act, useEffect, useState } from "react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import {
  decodeAppBadge,
  decodeSpaces,
  keptMarks,
  OneAtATime,
  spaceMark,
  spaceMarkLabel,
  spaceOf,
  unreadAfterTodayRead,
  unreadFromRead,
  type AccountUnread,
  type ReadState,
  type SessionUnread,
  type SpaceUnread,
} from "../src/read-state-logic.ts";
import { switchPlacement } from "../src/family.ts";
import { SessionContext, type Session } from "../src/session.tsx";

// contracts/read-state.md, Unread marks, Spaces and App badge; contracts/family-everyday.md, The switch's layout.

const personal = "11111111-1111-4111-8111-111111111111";
const smiths = "7d1f0e2a-3b4c-4d5e-8f60-718293a4b5c6";
const chens = "9e8d7c6b-5a49-4382-9170-6f5e4d3c2b1a";
const space = (ownerId: string, chatUnread = 0, todayNew = false): SpaceUnread => ({
  ownerId,
  chatUnread,
  todayNew,
});
const today = (hasUnread = false, at: string | null = null): ReadState["today"] => ({
  lastReadAt: at,
  lastReadBriefId: at ? "b1" : null,
  hasUnread,
});
const mainChat = (hasUnread = false, conversationId = "c"): ReadState["mainChat"] => ({
  conversationId,
  lastReadSequence: 1,
  hasUnread,
});
const row = (sessionId: string, ownerId: string, unreadCount: number, taskId: string | null = null): SessionUnread => ({
  sessionId,
  ownerId,
  taskId,
  lastReadSeq: 1,
  unread: true,
  unreadCount,
});
const kept = (spaces: SpaceUnread[], appBadge: number | undefined, sessions: SessionUnread[] = [], mainChats: Record<string, string> = {}): AccountUnread => ({
  spaces,
  sessions,
  mainChats,
  appBadge,
});

test("spaces decode to a chat count and Today's news; the badge is only the answer's appBadge", () => {
  assert.deepEqual(decodeSpaces(undefined), []);
  // Today never stands in for the badge: without appBadge it is unknown.
  assert.equal(decodeAppBadge({}), undefined);
  assert.equal(decodeAppBadge({ appBadge: 7 }), 7);
  assert.equal(decodeAppBadge({ appBadge: "7" }), undefined);
  assert.equal(decodeAppBadge({ appBadge: -1 }), undefined);
  // An unreadable list is empty; an unreadable entry is left out; a missing flag is false.
  assert.deepEqual(decodeSpaces({ ownerId: personal }), []);
  assert.deepEqual(
    decodeSpaces([
      { ownerId: personal, chatUnread: 2, todayNew: true },
      { ownerId: smiths, chatUnread: -1, todayNew: false },
      { ownerId: "", chatUnread: 1 },
      { ownerId: chens, chatUnread: 1.5 },
      null,
      { ownerId: chens, chatUnread: 0 },
      // The dropped fields of older answers are not read.
      { ownerId: smiths, todayUnread: 3, mainChatUnread: true },
    ]),
    [space(personal, 2, true), space(smiths), space(chens)],
  );
  assert.equal(spaceOf([space(personal), space(smiths), space(chens)], undefined)?.ownerId, personal);
  assert.equal(spaceOf([space(personal), space(smiths), space(chens)], chens.toUpperCase())?.ownerId, chens);
  assert.equal(spaceOf([], undefined), undefined);
});

test("a menu row ends with its chat count (99+ above 99), else a dot for new Today posts, else nothing", () => {
  assert.equal(spaceMark(undefined), undefined);
  assert.equal(spaceMark(space(smiths)), undefined);
  assert.deepEqual(spaceMark(space(smiths, 1)), { kind: "count", count: 1, text: "1" });
  assert.deepEqual(spaceMark(space(smiths, 99)), { kind: "count", count: 99, text: "99" });
  assert.deepEqual(spaceMark(space(smiths, 100)), { kind: "count", count: 100, text: "99+" });
  // A count wins over Today's dot.
  assert.deepEqual(spaceMark(space(smiths, 120, true)), { kind: "count", count: 120, text: "99+" });
  assert.deepEqual(spaceMark(space(smiths, 0, true)), { kind: "dot" });
  assert.equal(spaceMarkLabel(spaceMark(space(smiths, 1))), "1 unread message");
  assert.equal(spaceMarkLabel(spaceMark(space(smiths, 3))), "3 unread messages");
  assert.equal(spaceMarkLabel(spaceMark(space(smiths, 0, true))), "New posts in Moments");
  assert.equal(spaceMarkLabel(undefined), undefined);
});

test("a read answer learns the open space's Main Chat, keeps the sessions and takes the badge as it is", () => {
  const answer = {
    today: today(true),
    mainChat: mainChat(true, "main-p"),
    spaces: [space(personal, 2, true), space(smiths, 4)],
    appBadge: 6,
  };
  const merged = { today: answer.today, mainChat: answer.mainChat, sessions: [row("main-p", personal, 2), row("main-s", smiths, 4)] };
  assert.deepEqual(unreadFromRead(answer, undefined, merged, kept([], 1, [], { [smiths]: "main-s" })), {
    spaces: answer.spaces,
    sessions: merged.sessions,
    mainChats: { [smiths]: "main-s", personal: "main-p" },
    appBadge: 6,
    sessionsRead: true,
  });
});

test("a Today read's answer updates the open space's Today news and the badge only", () => {
  const before = kept([space(personal, 4, true), space(smiths, 3, true)], 7);
  assert.deepEqual(unreadAfterTodayRead(before, smiths, { today: today(false), appBadge: 7 }), {
    ...before,
    spaces: [space(personal, 4, true), space(smiths, 3, false)],
  });
  // Without appBadge the kept badge stays: Today never counts in it.
  assert.equal(unreadAfterTodayRead(before, undefined, { today: today(false) })?.appBadge, 7);
  // The answer of an earlier write, after a later one's: nothing changes.
  assert.equal(unreadAfterTodayRead(before, smiths, { today: today(true), appBadge: 9 }, false), before);
  // No list yet: the badge still follows.
  assert.deepEqual(unreadAfterTodayRead(undefined, smiths, { today: today(false), appBadge: 5 }), kept([], 5));
});

test("a read that raced this device's own write keeps the open space's known entry", () => {
  const raced = {
    today: today(true, "2026-11-19T07:00:00Z"),
    mainChat: mainChat(true, "main-p"),
    spaces: [space(personal, 3, true), space(smiths, 2)],
    appBadge: 5,
  };
  // This device already read Today and Main Chat: the open entry follows the known state, the badge the answer.
  const known = { today: today(false, "2026-11-19T08:00:00Z"), mainChat: mainChat(false, "main-p"), sessions: [row("t", personal, 1, "task")] };
  assert.deepEqual(unreadFromRead(raced, undefined, known).spaces, [space(personal, 1, false), space(smiths, 2)]);
  assert.equal(unreadFromRead(raced, undefined, known).appBadge, 5);
});

test("just after a switch, Main Chat's count and Today's dot come from what the account kept", () => {
  const account = kept([space(personal, 0, true), space(smiths, 5, true)], 5, [row("main-s", smiths, 3), row("t", smiths, 2, "task")], {
    [smiths]: "main-s",
  });
  assert.deepEqual(keptMarks(account, smiths.toUpperCase()), { mainChat: { kind: "count", count: 3, text: "3" }, todayNew: true });
  // Personal's Main Chat is not known yet in this run: no count, but its Today dot shows.
  assert.deepEqual(keptMarks(account, undefined), { mainChat: undefined, todayNew: true });
  assert.deepEqual(keptMarks(undefined, smiths), { mainChat: undefined, todayNew: false });
});

test("one read at a time: requests during a flight join one more run", async () => {
  let runs = 0;
  const pending: Array<(value: number) => void> = [];
  const flight = new OneAtATime(() => new Promise<number>((resolve) => {
    runs += 1;
    pending.push(resolve);
  }));
  const first = flight.request();
  const second = flight.request();
  const third = flight.request();
  assert.equal(runs, 1);
  // The two requests during the flight share one queued run.
  assert.equal(second, third);
  pending.shift()!(1);
  assert.equal(await first, 1);
  await new Promise((resolve) => setTimeout(resolve, 0));
  assert.equal(runs, 2);
  pending.shift()!(2);
  assert.equal(await second, 2);
  // Nothing in flight: a request starts at once.
  const fourth = flight.request();
  assert.equal(runs, 3);
  pending.shift()!(3);
  assert.equal(await fourth, 3);
  // A failed flight still lets the queued run go.
  const failing = new OneAtATime(() => (runs += 1) === 4 ? Promise.reject(new Error("offline")) : Promise.resolve(runs));
  const bad = failing.request();
  const after = failing.request();
  await assert.rejects(bad);
  assert.equal(await after, 5);
});

test("the switch stays on the bar's centre and its name shortens; under 64 px of name it moves between the buttons", () => {
  // A 375 px phone header: no leading button (its edge counts as one at the 16 px padding), Auto read and the menu
  // button on the right, so the room is 16…267 and the bar's centre is 46 px right of the room's.
  const phone = { left: 0, width: 375 };
  const room = { left: 16, width: 251 };
  // A short row fits on the centre whole; it may grow up to 159 px there.
  assert.deepEqual(switchPlacement(phone, room, { width: 120, name: 60 }), { offset: 46, width: 159 });
  // A long Family name (88 px of padding, faces, gaps and chevron) shortens on the centre: 71 px of name stays.
  assert.deepEqual(switchPlacement(phone, room, { width: 579, name: 491 }), { offset: 46, width: 159 });
  // A long agent name (68 px of the rest) keeps 91 px.
  assert.deepEqual(switchPlacement(phone, room, { width: 334, name: 266 }), { offset: 46, width: 159 });
  // At 320 px the centre holds only 104 px: under 64 px of name, so the row is centred between the buttons.
  const narrow = { left: 0, width: 320 };
  const narrowRoom = { left: 16, width: 196 };
  assert.deepEqual(switchPlacement(narrow, narrowRoom, { width: 334, name: 266 }), { offset: 0, width: 196 });
  // A row that fits whole stays on the centre even when its name is short.
  assert.deepEqual(switchPlacement(narrow, narrowRoom, { width: 100, name: 30 }), { offset: 46, width: 104 });
  // Exactly 64 px of name stays on the centre.
  assert.deepEqual(switchPlacement(narrow, narrowRoom, { width: 300, name: 260 }), { offset: 46, width: 104 });
  assert.deepEqual(switchPlacement(narrow, narrowRoom, { width: 300, name: 259 }), { offset: 0, width: 196 });
  // A symmetric desktop bar keeps the centre and lets the row take the whole room.
  assert.deepEqual(switchPlacement({ left: 260, width: 1020 }, { left: 332, width: 876 }, { width: 900, name: 800 }), {
    offset: 0,
    width: 876,
  });
});

test("with the group settings button its gap is a fixed part of the row and both ends keep 8 px from the buttons", () => {
  const phone = { left: 0, width: 375 };
  const room = { left: 16, width: 251 };
  const button = 44 + 8;
  assert.deepEqual(switchPlacement(phone, room, { width: 148, name: 60 }), { offset: 46, width: 159 });
  assert.deepEqual(switchPlacement(phone, room, { width: 148 + button, name: 60 }), { offset: 0, width: 251 });
  assert.deepEqual(switchPlacement(phone, room, { width: 148 + button, name: 60 }, true), { offset: 0, width: 235 });
  assert.deepEqual(switchPlacement({ left: 0, width: 430 }, { left: 16, width: 306 }, { width: 288 + button, name: 200 }, true), {
    offset: 0,
    width: 290,
  });
  const bar = { left: 0, width: 436 };
  const wider = { left: 16, width: 312 };
  assert.deepEqual(switchPlacement(bar, wider, { width: 288 + button, name: 200 }, true), { offset: 46, width: 204 });
  assert.deepEqual(switchPlacement(bar, wider, { width: 289 + button, name: 200 }, true), { offset: 0, width: 296 });
  const wide = { left: 360, width: 1080 };
  const wideRoom = { left: 432, width: 944 };
  assert.deepEqual(switchPlacement(wide, wideRoom, { width: 1500, name: 1360 }, true), { offset: -4, width: 920 });
  assert.deepEqual(switchPlacement(wide, wideRoom, { width: 400, name: 260 }, true), { offset: -4, width: 920 });
});

// --- The account keeps the spaces across a switch ---------------------------------------------------------------

const dom = new JSDOM("<!doctype html><html><body></body></html>", {
  url: "https://example.test/app/",
  pretendToBeVisual: true,
});
Object.assign(globalThis, {
  window: dom.window,
  document: dom.window.document,
  HTMLElement: dom.window.HTMLElement,
  Element: dom.window.Element,
  IS_REACT_ACT_ENVIRONMENT: true,
});
const { createRoot } = await import("react-dom/client");
const { AccountUnreadProvider, useAccountUnread, useAccountUnreadStore, useMarkTodayRead, useReadState } = await import(
  "../src/read-state.tsx"
);
const settle = () => act(() => new Promise<void>((resolve) => setTimeout(resolve, 0)));

type Answer = Record<string, unknown>;
interface FakeApi {
  owner?: string;
  get: (path: string) => Promise<unknown>;
  mutate: (path: string, body: unknown, method: string) => Promise<unknown>;
}

test("the account keeps the last lists across a switch until the new space's read answers; a failed read keeps them", async () => {
  const answers: Answer[] = [];
  let pending: { resolve: (value: Answer) => void; reject: (error: Error) => void } | undefined;
  const read = () =>
    new Promise<Answer>((resolve, reject) => {
      pending = { resolve, reject };
    });
  const apiFor = (owner: string | undefined): FakeApi => ({
    owner,
    get: () => read(),
    mutate: async () => answers.shift(),
  });
  let seen: AccountUnread | undefined;
  // Read through a function: an assertion on `seen` would narrow it for good.
  const shown = () => seen;
  let switchTo!: (owner: string | undefined) => void;
  let refetch!: () => Promise<unknown>;
  let markRead!: (brief: { id: string; scheduledAt: string }) => Promise<void>;
  function Reader() {
    const state = useReadState();
    refetch = state.refetch;
    markRead = useMarkTodayRead(state.data?.today);
    return null;
  }
  function Owned({ owner }: { owner: string | undefined }) {
    const [cache] = useState(() => new QueryClient({ defaultOptions: { queries: { retry: false } } }));
    const session = { api: apiFor(owner) } as unknown as Session;
    return (
      <SessionContext.Provider value={session}>
        <QueryClientProvider client={cache}>
          <Reader />
        </QueryClientProvider>
      </SessionContext.Provider>
    );
  }
  function Shown() {
    seen = useAccountUnread();
    return null;
  }
  function Account() {
    const store = useAccountUnreadStore();
    const [owner, setOwner] = useState<string | undefined>();
    useEffect(() => void (switchTo = setOwner), []);
    return (
      <AccountUnreadProvider value={store}>
        <Shown />
        <Owned key={owner ?? "personal"} owner={owner} />
      </AccountUnreadProvider>
    );
  }
  const root = createRoot(document.createElement("div"));
  await act(async () => root.render(<Account />));
  assert.equal(shown(), undefined);
  const personalAnswer = {
    mainChat: mainChat(false, "main-p"),
    today: today(false),
    spaces: [space(personal), space(smiths, 3, true)],
    sessions: [{ sessionId: "main-s", ownerId: smiths, taskId: null, lastReadSeq: 4, unread: true, unreadCount: 3 }],
    appBadge: 3,
  };
  await act(async () => pending!.resolve(personalAnswer));
  await settle();
  assert.deepEqual(shown()?.spaces, personalAnswer.spaces);
  assert.equal(shown()?.appBadge, 3);
  assert.deepEqual(shown()?.mainChats, { personal: "main-p" });

  // Switch to The Smiths: until its read answers, the last lists stay.
  await act(async () => switchTo(smiths));
  await settle();
  assert.deepEqual(shown()?.spaces, personalAnswer.spaces);
  assert.equal(shown()?.sessions.length, 1);
  const familyAnswer = {
    mainChat: mainChat(true, "main-s"),
    today: today(true),
    spaces: [space(personal, 0, true), space(smiths, 3, true)],
    sessions: personalAnswer.sessions,
    appBadge: 3,
  };
  await act(async () => pending!.resolve(familyAnswer));
  await settle();
  assert.deepEqual(shown()?.spaces, familyAnswer.spaces);
  assert.deepEqual(shown()?.mainChats, { personal: "main-p", [smiths]: "main-s" });

  // A failed read keeps the last lists.
  let failed: Promise<unknown> | undefined;
  await act(async () => {
    failed = refetch();
  });
  await act(async () => pending!.reject(new Error("offline")));
  await failed;
  await settle();
  assert.deepEqual(shown()?.spaces, familyAnswer.spaces);
  assert.equal(shown()?.appBadge, 3);

  // Reading the Family's Today clears its dot; the badge is the answer's (Today never counts in it).
  answers.push({ today: { ...today(false), lastReadAt: "2026-11-19T08:00:00Z", lastReadBriefId: "b9" }, appBadge: 3 });
  await act(async () => {
    void markRead({ id: "b9", scheduledAt: "2026-11-19T08:00:00Z" });
  });
  await settle();
  // The write's own refresh is still waiting; the answer alone moved the entry.
  assert.deepEqual(shown()?.spaces, [space(personal, 0, true), space(smiths, 3, false)]);
  assert.equal(shown()?.appBadge, 3);
  await act(async () => root.unmount());
});
