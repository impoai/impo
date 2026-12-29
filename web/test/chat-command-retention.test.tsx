import assert from "node:assert/strict";
import test from "node:test";
import { JSDOM } from "jsdom";
import { act, useEffect, useState } from "react";
import { MemoryRouter, useNavigate } from "react-router";
import { RetainedTabRoutes } from "../src/RetainedTabRoutes";
import { usePageWork } from "../src/page-activity";
import {
  clearAcceptedDraft,
  settleChatWork,
  useChatCommandWork,
} from "../src/chat-command-work";
import { Outbox, type PendingCommand } from "../src/api/outbox";
import { readChatDraft, writeChatDraft } from "../src/chat-draft";

const dom = new JSDOM("<!doctype html><body></body>", {
  url: "https://example.test/",
});
Object.assign(globalThis, {
  window: dom.window,
  document: dom.window.document,
  HTMLElement: dom.window.HTMLElement,
  IS_REACT_ACT_ENVIRONMENT: true,
});
const { createRoot } = await import("react-dom/client");
function deferred<T>() {
  let resolve!: (value: T) => void, reject!: (error: unknown) => void;
  const promise = new Promise<T>((yes, no) => {
    resolve = yes;
    reject = no;
  });
  return { promise, resolve, reject };
}
const command = (id: string): PendingCommand => ({
  path: "/conversation/messages",
  body: { clientMessageId: id, text: "Draft" },
  createdAt: "2026-11-05T20:00:00Z",
});

test("hidden command settlement clears only its own persisted outbox and draft", () => {
  const values = new Map<string, string>();
  const storage = {
    getItem: (key: string) => values.get(key) ?? null,
    setItem: (key: string, value: string) => {
      values.set(key, value);
    },
    removeItem: (key: string) => {
      values.delete(key);
    },
  };
  const box = new Outbox("alice", "main", storage),
    first = command("old"),
    next = command("new");
  box.save(first);
  storage.setItem("alice-draft", "Draft");
  box.acknowledge(first);
  clearAcceptedDraft(storage, "alice-draft", "Draft");
  assert.equal(box.read(), null);
  assert.equal(storage.getItem("alice-draft"), null);
  box.save(next);
  storage.setItem("alice-draft", "New draft");
  box.acknowledge(first);
  clearAcceptedDraft(storage, "alice-draft", "Draft");
  assert.deepEqual(box.read(), next);
  assert.equal(storage.getItem("alice-draft"), "New draft");
  storage.setItem("alice-draft", "Draft");
  const acknowledged = box.acknowledge(first);
  if (acknowledged) clearAcceptedDraft(storage, "alice-draft", "Draft");
  assert.equal(acknowledged, false);
  assert.equal(
    storage.getItem("alice-draft"),
    "Draft",
    "a newer command's identical text is still a separate draft",
  );
  const firstDraft = writeChatDraft({ text: "Draft" }, "first");
  const rewrittenDraft = writeChatDraft({ text: "Draft" }, "rewritten");
  storage.setItem("alice-draft", rewrittenDraft);
  clearAcceptedDraft(storage, "alice-draft", firstDraft);
  assert.equal(storage.getItem("alice-draft"), rewrittenDraft);
  assert.deepEqual(readChatDraft(rewrittenDraft), { text: "Draft" });
});

async function harness() {
  const container = document.createElement("main");
  document.body.append(container);
  const root = createRoot(container);
  const storage = new Map<string, string>();
  const owners = new Map<string, AbortController>();
  const outbox = (account: string) =>
    new Outbox(account, "main", {
      getItem: (key) => storage.get(key) ?? null,
      setItem: (key, value) => {
        storage.set(key, value);
      },
      removeItem: (key) => {
        storage.delete(key);
      },
    });
  let changeAccount!: (account: string) => void,
    navigate!: ReturnType<typeof useNavigate>;
  let send!: (
    value: PendingCommand,
    response: Promise<string>,
    prepare?: Promise<void>,
    retry?: boolean,
  ) => boolean;
  let upload!: (id: string, response: Promise<string>) => void;
  let view!: {
    busy: boolean;
    pending: string | null;
    draft: string;
    error: string | null;
    uploads: Record<string, string>;
  };
  let requests = 0,
    navigations = 0,
    receipts = 0;
  function Page({ account, signal }: { account: string; signal: AbortSignal }) {
    const work = useChatCommandWork(signal),
      visibleWork = usePageWork();
    const [pending, setPending] = useState<PendingCommand | null>(
      outbox(account).read(),
    );
    const [draft, setDraft] = useState("Draft");
    const [error, setError] = useState<string | null>(null);
    const [uploads, setUploads] = useState<Record<string, string>>({});
    view = {
      busy: work.busy,
      pending: (pending?.body.clientMessageId as string) ?? null,
      draft,
      error,
      uploads,
    };
    send = (value, response, prepare, retry = false) => {
      if (!work.canStart()) return false;
      const currentPage = visibleWork();
      if (!retry && !prepare) outbox(account).save(value);
      if (!prepare) setPending(value);
      setError(null);
      return work.start(
        async () => {
          if (prepare) await prepare;
          signal.throwIfAborted();
          setPending(value);
          requests++;
          return response;
        },
        () => {
          receipts++;
          outbox(account).acknowledge(value);
          setPending(null);
          if (!value.preserveComposer) setDraft("");
          if (currentPage()) navigations++;
        },
        (cause) => setError((cause as Error).message),
      );
    };
    upload = (id, response) => {
      if (!visibleWork()() || signal.aborted) return;
      setUploads((current) => ({ ...current, [id]: "uploading" }));
      void settleChatWork(
        signal,
        () => response,
        () => setUploads((current) => ({ ...current, [id]: "ready" })),
        () => setUploads((current) => ({ ...current, [id]: "failed" })),
      );
    };
    return <output>{JSON.stringify(view)}</output>;
  }
  function Account({ account }: { account: string }) {
    const [owner] = useState(() => {
      const value = new AbortController();
      owners.set(account, value);
      return value;
    });
    useEffect(() => () => owner.abort(), [owner]);
    return (
      <RetainedTabRoutes
        tabs={[
          {
            path: "/",
            element: <Page account={account} signal={owner.signal} />,
          },
          { path: "/feed", element: <p>Today</p> },
        ]}
      />
    );
  }
  function Host() {
    navigate = useNavigate();
    const [account, set] = useState("alice");
    changeAccount = set;
    return <Account key={account} account={account} />;
  }
  await act(async () =>
    root.render(
      <MemoryRouter>
        <Host />
      </MemoryRouter>,
    ),
  );
  return {
    get view() {
      return view;
    },
    get requests() {
      return requests;
    },
    get navigations() {
      return navigations;
    },
    get receipts() {
      return receipts;
    },
    send: (...args: Parameters<typeof send>) => send(...args),
    upload: (...args: Parameters<typeof upload>) => upload(...args),
    go: (path: string) =>
      act(async () => {
        navigate(path);
      }),
    account: (account: string) =>
      act(async () => {
        changeAccount(account);
      }),
    outbox,
    close: async () => {
      await act(async () => root.unmount());
      container.remove();
    },
  };
}

test("a receipt arriving while Chat is hidden settles busy, outbox and draft without navigation or another request", async () => {
  const h = await harness(),
    receipt = deferred<string>();
  try {
    await act(async () => {
      assert.equal(h.send(command("one"), receipt.promise), true);
    });
    assert.equal(h.view.busy, true);
    await h.go("/feed");
    assert.equal(h.send(command("hidden"), Promise.resolve("no")), false);
    await act(async () => receipt.resolve("accepted"));
    await h.go("/");
    assert.deepEqual(
      {
        busy: h.view.busy,
        pending: h.view.pending,
        draft: h.view.draft,
        outbox: h.outbox("alice").read(),
      },
      { busy: false, pending: null, draft: "", outbox: null },
    );
    assert.equal(h.receipts, 1);
    assert.equal(h.requests, 1);
    assert.equal(h.navigations, 0);
    await act(async () => {
      assert.equal(h.send(command("two"), Promise.resolve("accepted")), true);
    });
    assert.equal(h.requests, 2);
  } finally {
    await h.close();
  }
});

test("a hidden failure releases busy and preserves the exact command for a visible retry", async () => {
  const h = await harness(),
    receipt = deferred<string>(),
    value = command("same-command");
  try {
    await act(async () => {
      h.send(value, receipt.promise);
    });
    await h.go("/feed");
    await act(async () => receipt.reject(new Error("Offline")));
    await h.go("/");
    assert.equal(h.view.busy, false);
    assert.equal(h.view.error, "Offline");
    assert.deepEqual(h.outbox("alice").read(), value);
    await act(async () => {
      assert.equal(
        h.send(value, Promise.resolve("accepted"), undefined, true),
        true,
      );
    });
    assert.equal(h.requests, 2);
    assert.equal(h.outbox("alice").read(), null);
  } finally {
    await h.close();
  }
});

test("an admitted clip finishes preparation while hidden and a late receipt after return cannot steal navigation", async () => {
  const h = await harness(),
    preparation = deferred<void>(),
    receipt = deferred<string>();
  try {
    await act(async () => {
      assert.equal(
        h.send(
          {
            ...command("voice"),
            path: "/conversation/voice-messages",
            preserveComposer: true,
          },
          receipt.promise,
          preparation.promise,
        ),
        true,
      );
    });
    assert.equal(h.requests, 0);
    assert.equal(
      h.outbox("alice").read(),
      null,
      "voice preparation stays in memory",
    );
    assert.equal(h.view.busy, true);
    await h.go("/feed");
    await act(async () => preparation.resolve());
    assert.equal(h.requests, 1);
    await h.go("/");
    assert.equal(h.view.busy, true);
    assert.equal(h.send(command("duplicate"), Promise.resolve("no")), false);
    await act(async () => receipt.resolve("accepted"));
    assert.equal(h.view.busy, false);
    assert.equal(h.view.pending, null);
    assert.equal(h.navigations, 0);
    assert.equal(
      h.view.draft,
      "Draft",
      "voice completion preserves the unrelated text draft",
    );
  } finally {
    await h.close();
  }
});

test("already-started uploads settle while hidden; hidden callbacks cannot admit another upload", async () => {
  const h = await harness(),
    success = deferred<string>(),
    failed = deferred<string>();
  try {
    await act(async () => {
      h.upload("ready", success.promise);
      h.upload("failed", failed.promise);
    });
    await h.go("/feed");
    h.upload("hidden", Promise.resolve("no"));
    await act(async () => {
      success.resolve("ok");
      failed.reject(new Error("Network"));
    });
    await h.go("/");
    assert.deepEqual(h.view.uploads, { ready: "ready", failed: "failed" });
  } finally {
    await h.close();
  }
});

test("account disposal isolates command and upload completion from the new account's pending work", async () => {
  const h = await harness(),
    old = deferred<string>(),
    oldUpload = deferred<string>(),
    fresh = deferred<string>();
  try {
    await act(async () => {
      h.send(command("old"), old.promise);
      h.upload("old", oldUpload.promise);
    });
    await h.go("/feed");
    await h.account("bob");
    await h.go("/");
    await act(async () => {
      h.send(command("new"), fresh.promise);
    });
    await act(async () => {
      old.resolve("old receipt");
      oldUpload.resolve("old file");
    });
    assert.equal(h.view.busy, true);
    assert.equal(h.view.pending, "new");
    assert.deepEqual(h.view.uploads, {});
    assert.equal(h.receipts, 0);
    assert.equal(h.outbox("bob").read()?.body.clientMessageId, "new");
    await act(async () => fresh.resolve("new receipt"));
    assert.equal(h.view.busy, false);
    assert.equal(h.receipts, 1);
  } finally {
    await h.close();
  }
});
