import assert from "node:assert/strict";
import test from "node:test";
import { JSDOM } from "jsdom";
import { act, useEffect, useState } from "react";

const dom = new JSDOM("<!doctype html><html><body></body></html>", { url: "https://example.test/app/", pretendToBeVisual: true });
Object.assign(globalThis, {
  window: dom.window,
  document: dom.window.document,
  HTMLElement: dom.window.HTMLElement,
  Element: dom.window.Element,
  requestAnimationFrame: dom.window.requestAnimationFrame.bind(dom.window),
  cancelAnimationFrame: dom.window.cancelAnimationFrame.bind(dom.window),
  IS_REACT_ACT_ENVIRONMENT: true,
});
const { createRoot } = await import("react-dom/client");
const { AccountColumn, AccountColumnSlot } = await import("../src/AccountColumn");
const { MainChatWindow } = await import("../src/api/main-chat-window");
const { MessageSync } = await import("../src/api/message-sync");
const { syncPageSize } = await import("../src/api/message-sync-types");
import type { StoredSpace, SyncMessage } from "../src/api/message-sync-types";
import type { SyncWindow } from "../src/api/message-sync-db";
import type { MainChatWindowState } from "../src/api/main-chat-window";

test("the group list mounts once, moves into each opened space, and keeps its state while no space shows it", async (t) => {
  const container = document.createElement("main");
  document.body.append(container);
  const root = createRoot(container);
  t.after(() => act(() => root.unmount()));
  let mounts = 0;
  function Column() {
    useEffect(() => { mounts++; }, []);
    return <section className="probe-column" />;
  }
  function Space({ name, slot }: { name: string; slot: boolean }) {
    return <div className="space" data-space={name}>{slot && <AccountColumnSlot />}<p>{name}</p></div>;
  }
  let open!: (space: string) => void;
  let showSlot!: (shown: boolean) => void;
  function Account() {
    const [space, setSpace] = useState("a");
    const [slot, setSlot] = useState(false);
    open = setSpace;
    showSlot = setSlot;
    return <AccountColumn column={<Column />}><Space key={space} name={space} slot={slot} /></AccountColumn>;
  }
  await act(async () => root.render(<Account />));
  assert.equal(container.querySelector(".probe-column"), null);
  assert.equal(mounts, 0);

  await act(async () => showSlot(true));
  const column = container.querySelector(".probe-column");
  assert.ok(column?.closest('[data-space="a"]'));
  assert.equal(mounts, 1);

  for (const space of ["b", "c", "a"]) {
    await act(async () => open(space));
    assert.equal(container.querySelector(".probe-column"), column);
    assert.ok(column?.closest(`[data-space="${space}"]`));
  }
  assert.equal(mounts, 1);

  await act(async () => showSlot(false));
  assert.equal(container.querySelector(".probe-column"), null);
  await act(async () => open("b"));
  await act(async () => showSlot(true));
  assert.equal(container.querySelector(".probe-column"), column);
  assert.ok(column?.closest('[data-space="b"]'));
  assert.equal(mounts, 1);
});

const space: StoredSpace = {
  ownerId: "group-a", kind: "family", role: "member", membershipId: "m1", conversationId: "c1",
  ready: true, gaps: [], active: [],
} as unknown as StoredSpace;
const message = (sequence: number) => ({ id: `m${sequence}`, sequence, role: "user", status: "completed", text: String(sequence), createdAt: "2026-12-14T00:00:00Z" }) as SyncMessage;

test("a chat opened again shows the window this launch last read, before any read", () => {
  const window: SyncWindow = { space, messages: [message(1), message(2)], deleted: [], hasOlder: false };
  const shown: MainChatWindowState[] = [];
  const sync = {
    space: () => space,
    kept: (asked: StoredSpace) => asked === space ? window : undefined,
    getSnapshot: () => ({ phase: "current", spaces: [space], complete: true, confirmed: true, revision: 3 }),
  };
  const chat = new MainChatWindow(sync as never, "group-a", (state) => shown.push(state));
  chat.prime();
  assert.equal(shown.length, 1);
  assert.equal(shown[0].window, window);
  assert.equal(chat.local, true);
  chat.prime();
  assert.equal(shown.length, 1);

  const empty: MainChatWindowState[] = [];
  new MainChatWindow({ ...sync, kept: () => undefined } as never, "group-a", (state) => empty.push(state)).prime();
  assert.equal(empty.length, 0);
});

test("the engine keeps each space's newest page and drops it when the grant changes", async () => {
  const sync = new MessageSync({} as never, async () => undefined);
  const messages = Array.from({ length: syncPageSize + 10 }, (_, index) => message(index + 1));
  const read = { space, messages, deleted: [], hasOlder: false };
  Object.assign(sync, {
    db: { readWindow: async () => read },
    snapshot: { phase: "current", spaces: [space], complete: true, confirmed: true, revision: 1 },
  });
  assert.equal(sync.kept(space), undefined);
  assert.equal(await sync.read("group-a"), read);
  const kept = sync.kept(space)!;
  assert.equal(kept.messages.length, syncPageSize);
  assert.equal(kept.messages[0].sequence, 11);
  assert.equal(kept.hasOlder, true);
  assert.equal(sync.kept({ ...space, membershipId: "m2" }), undefined);
});
