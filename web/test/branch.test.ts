import test from "node:test";
import assert from "node:assert/strict";
import { createElement } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import { ImpoClient } from "../src/api/client.ts";
import { ConversationController } from "../src/api/conversation.ts";
import { branchDetail } from "../src/BranchHeader.tsx";
import { ReplyMoreMenu } from "../src/ReplyMoreMenu.tsx";
import type { Branch } from "../src/api/types.ts";

const branch = (patch: Partial<Branch> = {}): Branch => ({
  sourceMessageId: "m1",
  status: "summarizing",
  summary: null,
  excerpt: "Here is a three-day plan for Kyoto…",
  ...patch,
});

test("the header shows Summarizing…, then the summary, and the excerpt when it failed", () => {
  assert.equal(branchDetail(branch()), "Summarizing…");
  assert.equal(
    branchDetail(branch({ status: "ready", summary: "You asked for a Kyoto plan." })),
    "You asked for a Kyoto plan.",
  );
  assert.equal(branchDetail(branch({ status: "failed" })), "Here is a three-day plan for Kyoto…");
});

test("More holds the Feedback ratings; the row has no separate Feedback button", () => {
  const html = renderToStaticMarkup(
    createElement(ReplyMoreMenu, { items: [], rating: "positive", onRate: () => {} }),
  );
  assert.match(html, /aria-label="More"/);
  assert.doesNotMatch(html, /aria-label="Feedback/);
});

function fixture(pages: Array<Record<string, unknown>>) {
  const requests: { path: string; method: string; body?: string }[] = [];
  const api = new ImpoClient("alice", async () => "test", async (path, init) => {
    requests.push({ path: String(path), method: init?.method ?? "GET", body: init?.body as string | undefined });
    if (String(path).includes("/branch")) return Response.json({ taskId: "t1" });
    return Response.json({
      conversationId: "c1", taskId: "t1", title: "Branch", messages: [], activeSubmissions: [],
      hasMore: false, nextAfterSequence: 0, nextBeforeSequence: 0, ...pages.shift(),
    });
  });
  return { api, requests };
}

test("Branch posts the tap's request ID to the reply's branch route", async () => {
  const f = fixture([]);
  try {
    assert.deepEqual(await f.api.branch("m 1", "r1"), { taskId: "t1" });
    const sent = f.requests.at(-1)!;
    assert.equal(sent.method, "POST");
    assert.match(sent.path, /\/conversation\/messages\/m%201\/branch$/);
    assert.deepEqual(JSON.parse(sent.body!), { clientRequestId: "r1" });
  } finally {
    f.api.close();
  }
});

test("an empty branch reads its header, and a later read replaces the summary", async () => {
  const f = fixture([
    { branch: branch() },
    { branch: branch({ status: "ready", summary: "You asked for a Kyoto plan." }) },
  ]);
  const controller = new ConversationController(f.api, "/tasks/t1/conversation", () => {});
  try {
    await controller.refresh();
    assert.equal(controller.state.loading, false);
    assert.equal(controller.state.messages.length, 0);
    const first = controller.state.branch;
    assert.equal(first?.status, "summarizing");
    await controller.refresh();
    assert.equal(controller.state.branch?.summary, "You asked for a Kyoto plan.");
    assert.notEqual(controller.state.branch, first);
  } finally {
    controller.close();
    f.api.close();
  }
});
