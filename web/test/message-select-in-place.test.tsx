import assert from "node:assert/strict";
import { registerHooks } from "node:module";
import test from "node:test";
import { JSDOM } from "jsdom";
import { act, type ReactNode } from "react";
import type { NavigateFunction } from "react-router";
import { ImpoClient } from "../src/api/client";
import type { Message } from "../src/api/types";

const dom = new JSDOM("<!doctype html><body></body>", {
  url: "https://example.test/app/",
  pretendToBeVisual: true,
});
const view = dom.window;
Object.assign(view, {
  matchMedia: (media: string) => ({
    matches: false,
    media,
    onchange: null,
    addEventListener() {},
    removeEventListener() {},
    addListener() {},
    removeListener() {},
    dispatchEvent: () => false,
  }),
});
Object.assign(globalThis, {
  window: view,
  document: view.document,
  HTMLElement: view.HTMLElement,
  Element: view.Element,
  Node: view.Node,
  MouseEvent: view.MouseEvent,
  requestAnimationFrame: view.requestAnimationFrame.bind(view),
  cancelAnimationFrame: view.cancelAnimationFrame.bind(view),
  IS_REACT_ACT_ENVIRONMENT: true,
});
const { createRoot } = await import("react-dom/client");
const wasmAsset = registerHooks({
  resolve(specifier, context, nextResolve) {
    if (specifier === "@impoai/agenui-web/agenui.wasm?url") {
      return {
        url: 'data:text/javascript,export default "about:blank"',
        format: "module",
        shortCircuit: true,
      };
    }
    return nextResolve(specifier, context);
  },
});
const { MessageActionSurface, messageWords } = await import("../src/MessageActionSurface")
  .finally(() => wasmAsset.deregister());
const { SessionContext } = await import("../src/session");

const photo = {
  type: "data-instant-file",
  data: { schemaVersion: 1, fileId: "file_photo", name: "photo.jpg" },
};
const message = (role: string, text: string, parts?: Message["parts"]): Message => ({
  id: `m-${role}`,
  sequence: 1,
  role,
  text,
  status: "completed",
  createdAt: "2026-12-02T00:00:00Z",
  parts,
});
const frame = () =>
  new Promise<void>((resolve) => view.requestAnimationFrame(() => resolve()));

async function withSurface(
  row: Message,
  body: ReactNode,
  run: (surface: HTMLElement) => Promise<void>,
  askGroupAgent?: boolean,
  files?: { api: ImpoClient; navigate: NavigateFunction },
) {
  const host = document.createElement("main");
  const composer = document.createElement("textarea");
  document.body.append(host, composer);
  const root = createRoot(host);
  let replies = 0;
  await act(async () => {
    const content = (
      <MessageActionSurface message={row} onReply={() => { replies++; composer.focus(); }} askGroupAgent={askGroupAgent}
        onShowInFiles={files?.navigate}>
        {body}
      </MessageActionSurface>
    );
    root.render(files
      ? <SessionContext.Provider value={{ api: files.api, account: files.api.account, email: "", phone: "", firstName: "",
        signOut: async () => {}, manageAccount: () => {}, fixture: false }}>{content}</SessionContext.Provider>
      : content);
  });
  composer.focus();
  const surface = host.querySelector<HTMLElement>("[data-message-context-menu]")!;
  try {
    await run(surface);
    assert.equal(replies, 0);
  } finally {
    await act(async () => root.unmount());
    host.remove();
    composer.remove();
    window.getSelection()?.removeAllRanges();
  }
}

async function openMenu(surface: HTMLElement) {
  await act(async () => {
    surface.dispatchEvent(
      new view.MouseEvent("contextmenu", { bubbles: true, cancelable: true, clientX: 12, clientY: 12, button: 2 }),
    );
  });
  await act(async () => { await frame(); });
  return [...document.querySelectorAll<HTMLElement>('[role="menuitem"]')];
}

const labels = (items: HTMLElement[]) => items.map((item) => item.textContent?.trim());

for (const [kind, row, text] of [
  ["your own message", message("user", "Pick up milk at 6", [photo]), "Pick up milk at 6"],
  ["an Agent reply", message("assistant", "Milk is on the list."), "Milk is on the list."],
] as const) {
  test(`Select text on ${kind} selects its text in place without a dialog`, async () => {
    const words = row.role === "user"
      ? <p className="user-text">{text}</p>
      : <section className="markdown"><p>{text}</p></section>;
    await withSurface(
      row,
      <section className="message-body">{words}<p className="file-card">photo.jpg</p></section>,
      async (surface) => {
        const items = await openMenu(surface);
        assert.deepEqual(labels(items), ["Reply", "Copy", "Select text", "Share"]);
        await act(async () => { items[2].click(); });
        await act(async () => { await frame(); await frame(); });
        assert.equal(document.querySelector('dialog, [role="dialog"]'), null, "no dialog, sheet or panel opens");
        const selection = window.getSelection()!;
        assert.equal(selection.toString(), text, "the message's own text is selected, not its file names");
        const range = selection.getRangeAt(0);
        assert.ok(surface.contains(range.commonAncestorContainer), "the selection is in the message, where it is");
        assert.equal(document.activeElement, surface, "the composer does not take focus back");
        assert.ok(surface.hasAttribute("data-selecting"));
      },
    );
  });
}

test("an attachment-only message has no Select text", async () => {
  await withSurface(
    message("user", "", [photo]),
    <section className="message-body"><p className="file-card">photo.jpg</p></section>,
    async (surface) => {
      const items = await openMenu(surface);
      assert.deepEqual(labels(items), ["Reply", "Copy", "Share"]);
      await act(async () => {
        document.dispatchEvent(new view.KeyboardEvent("keydown", { key: "Escape", bubbles: true }));
      });
    },
  );
});

test("Show in Files resolves a chat upload before navigating and retries a temporary failure in chat", async () => {
  const fileId = "upload_81bf7f87-d11f-445d-b6fa-60930cd431e1";
  const item = { id: "item", parentId: "folder", kind: "file", source: "chat" };
  const path = [{ id: "folder", name: "Chat files" }];
  const navigation: unknown[][] = [];
  let detailStatus = 403;
  let listed = true;
  const api = new ImpoClient("alice", async () => "session", async (url, request) => {
    assert.equal(new Headers(request?.headers).get("Impo-Owner"), "group");
    if (url === `/api/v1/drive/items?fileId=${fileId}`) return Response.json({ items: listed ? [item] : [], nextCursor: null });
    assert.equal(url, "/api/v1/drive/items/item");
    return detailStatus === 200
      ? Response.json({ item, path, versions: [] })
      : Response.json({ error: { message: "Could not read the file" } }, { status: detailStatus });
  }).forOwner("group");
  await withSurface(
    message("user", "", [{ type: "data-instant-file", data: {
      schemaVersion: 1, fileId, name: "notes.txt", mediaType: "text/plain", sizeBytes: 12,
    } }]),
    <section className="message-body"><button data-chat-file={fileId}>notes.txt</button></section>,
    async (surface) => {
      const showInFiles = async () => {
        const menu = await openMenu(surface.querySelector("button")!);
        const show = menu.find((item) => item.textContent?.trim() === "Show in Files");
        assert.ok(show);
        await act(async () => { show.click(); await frame(); });
      };
      const retry = () => [...document.querySelectorAll("button")].find((button) => button.textContent?.trim() === "Try again");
      await showInFiles();
      assert.equal(document.querySelector('.reply-notice[role="alert"]')?.textContent, "This file is no longer in Files");
      assert.equal(retry(), undefined);
      assert.deepEqual(navigation, []);

      listed = false;
      await showInFiles();
      assert.equal(document.querySelector('.reply-notice[role="alert"]')?.textContent, "This file is no longer in Files");
      assert.equal(retry(), undefined);
      assert.deepEqual(navigation, []);

      listed = true;
      detailStatus = 503;
      await showInFiles();
      const button = retry();
      assert.ok(button);
      assert.deepEqual(navigation, []);
      detailStatus = 200;
      await act(async () => { button.click(); await frame(); });
      assert.deepEqual(navigation, [["/files/folder?item=item", { state: { drivePath: path, fromDriveLink: true } }]]);
      assert.equal(document.querySelector('.reply-notice[role="alert"]'), null);
    },
    false,
    { api, navigate: (...args: unknown[]) => { navigation.push(args); } },
  );
});

test("a sticker keeps Copy and Share, offers Add to My stickers, and no text selection", async () => {
  await withSurface(
    { ...message("user", "👋"), sticker: "impo/hello" },
    <section className="message-body"><span aria-hidden="true">👋</span></section>,
    async (surface) => {
      assert.deepEqual(labels(await openMenu(surface)), ["Reply", "Copy", "Share", "Add to My stickers"]);
    },
  );
});

test("Select text on a reply paragraph leaves other paragraphs unselected", async () => {
  await withSurface(
    message("assistant", "First paragraph\n\nSecond paragraph"),
    <section className="message-body">
      <section className="markdown"><p>First paragraph</p><p>Second paragraph</p></section>
    </section>,
    async (surface) => {
      const items = await openMenu(surface.querySelectorAll(".markdown p")[1] as HTMLElement);
      await act(async () => { items[2].click(); });
      await act(async () => { await frame(); await frame(); });
      assert.equal(window.getSelection()?.toString(), "Second paragraph");
    },
  );
});

test("a Group member's menu keeps Ask Impo immediately after Reply", async () => {
  await withSurface(
    message("user", "Pick up milk"),
    <section className="message-body"><p className="user-text">Pick up milk</p></section>,
    async (surface) => {
      assert.deepEqual(labels(await openMenu(surface)), ["Reply", "Ask Impo", "Copy", "Select text", "Share"]);
    },
    true,
  );
});

test("a person's quoted message has the same text for Copy, Reply and Share", () => {
  assert.equal(messageWords(message("user", "> Quote with a link https://example.com\n\n  My reply\n\nNext line")),
    "  My reply\n\nNext line");
  assert.equal(messageWords(message("user", "> Quote alone\n\n")), "> Quote alone\n\n");
});
