import test from "node:test";
import assert from "node:assert/strict";
import { renderToStaticMarkup } from "react-dom/server";
import { MemoryRouter } from "react-router";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { ActiveOwnerProvider, OwnerSwitch } from "../src/FamilyContext.tsx";
import { AccountUnreadProvider } from "../src/read-state.tsx";
import { SessionContext, type Session } from "../src/session.tsx";
import { noSpaces } from "../src/spaces.ts";

// contracts/family-everyday.md, One app, one owner at a time (2026-11-22): the sidebar's header is the same switch as
// the centre of Main Chat's top bar, with the same look and menu, at the header's leading edge.

const personal = "11111111-1111-4111-8111-111111111111";
const smiths = "7d1f0e2a-3b4c-4d5e-8f60-718293a4b5c6";

function render(props: Parameters<typeof OwnerSwitch>[0], open?: string, role: "owner" | "member" = "member") {
  const cache = new QueryClient();
  cache.setQueryData(["/profile"], { assistantName: "Momo", avatarIndex: 1, family: true, onboarded: true });
  cache.setQueryData(["family", "contexts"], {
    contexts: [
      { ownerId: personal, kind: "personal", name: "Personal", role: null },
      { ownerId: smiths, kind: "family", name: "The Smiths", role },
    ],
  });
  cache.setQueryData(["family", "family"], { family: { id: smiths, name: "The Smiths", role }, canCreate: false });
  cache.setQueryData(["family", "members"], { members: [] });
  cache.setQueryData(["family-invites"], { invites: [] });
  const session = { api: { get: async () => ({}) } } as unknown as Session;
  // The Smiths has unread chat and new Today posts; the switch in Personal still carries no mark
  // (contracts/read-state.md, Spaces).
  const unread = {
    unread: {
      spaces: [
        { ownerId: personal, chatUnread: 0, todayNew: false },
        { ownerId: smiths, chatUnread: 3, todayNew: true },
      ],
      sessions: [],
      mainChats: {},
      appBadge: 3,
    },
    change: () => {},
  };
  const owner = {
    owner: open,
    switchTo: () => {},
    joinFamily: () => {},
    dropFamily: () => {},
    keepMemberships: () => {},
    setNewCircle: () => {},
    showNotice: () => {},
    dismissNotice: () => {},
    spaces: noSpaces,
    keep: () => {},
    settingUp: false,
    setSettingUp: () => {},
  };
  return renderToStaticMarkup(
    <SessionContext.Provider value={session}>
      <QueryClientProvider client={cache}>
        <AccountUnreadProvider value={unread}>
          <ActiveOwnerProvider value={owner}>
            <MemoryRouter>
              <OwnerSwitch {...props} />
            </MemoryRouter>
          </ActiveOwnerProvider>
        </AccountUnreadProvider>
      </QueryClientProvider>
    </SessionContext.Provider>,
  );
}

test("Main Chat's switch stays on the bar's centre; the sidebar's is the same row at the leading edge", () => {
  const bar = render({});
  assert.match(bar, /class="switch-region"/);
  assert.match(bar, /data-testid="owner-switch"/);
  const sidebar = render({ align: "start" });
  assert.match(sidebar, /class="switch-start"/);
  assert.doesNotMatch(sidebar, /switch-region/, "never centred in the header");
  assert.match(sidebar, /data-testid="sidebar-switch"/);
  // The same look: the agent's picture, its name and the chevron; no mark for the other space, on the picture or in
  // the label.
  for (const html of [bar, sidebar]) {
    assert.doesNotMatch(html, /aria-haspopup|aria-expanded/, "a button that opens the Spaces page, not a menu");
    assert.match(html, /class="owner-switch-name">Impo</);
    assert.match(html, /owner-switch-chevron/);
    assert.doesNotMatch(html, /owner-switch-dot|space-unread-dot/);
    assert.match(html, /aria-label="Impo"/);
  }
});

test("a sidebar folded to icons draws the picture only, with no mark; the name stays in the label", () => {
  const html = render({ align: "start", collapsed: true });
  assert.doesNotMatch(html, /owner-switch-name/);
  assert.doesNotMatch(html, /owner-switch-chevron/);
  assert.doesNotMatch(html, /owner-switch-dot|space-unread-dot/);
  assert.match(html, /aria-label="Impo"/);
});

test("Other spaces in the sidebar's header is its own button, apart from the switch, and opens the Spaces page", () => {
  const html = render({ align: "start", otherSpaces: 3 });
  assert.match(html, /data-testid="other-spaces"/);
  assert.match(html, /class="other-spaces-region"/);
  assert.match(html, /Other spaces/);
  assert.match(html, /aria-label="3 unread messages in other spaces"/);
  assert.doesNotMatch(html, /owner-switch-picture|owner-switch-name/);
  assert.doesNotMatch(html, /switch-start|switch-region/);
  assert.equal(render({ align: "start", otherSpaces: 0 }), "");
  assert.equal(render({ align: "start", otherSpaces: "none" }), "");
  const dot = render({ align: "start", otherSpaces: "dot" });
  assert.match(dot, /data-testid="other-spaces"/);
  assert.match(dot, /data-testid="other-spaces-dot"/);
  assert.match(dot, /aria-label="New posts in other spaces"/);
  assert.doesNotMatch(dot, /class="unread-count"/);
  assert.match(render({ align: "start" }), /data-testid="sidebar-switch"/);
});

test("every member of an open Family has the Group info button right after the switch, in the bar and the sidebar's header", () => {
  for (const role of ["owner", "member"] as const) {
    for (const props of [{}, { align: "start" as const }]) {
      const html = render(props, smiths, role);
      assert.match(html, /class="switch-unit"/);
      assert.match(html, /data-testid="owner-settings"/);
      assert.match(html, /Group info/);
      const switchAt = html.search(/data-testid="(owner|sidebar)-switch"/);
      assert.ok(switchAt >= 0, "the switch is drawn");
      assert.ok(html.indexOf("</button>", switchAt) < html.indexOf('data-testid="owner-settings"'), "after the switch, not in it");
    }
  }
  assert.doesNotMatch(render({ align: "start", collapsed: true }, smiths, "owner"), /owner-settings/);
  assert.doesNotMatch(render({ align: "start", otherSpaces: 3 }, smiths, "owner"), /owner-settings/);
});

test("Personal has no Group info button", () => {
  for (const props of [{}, { align: "start" as const }]) {
    assert.doesNotMatch(render(props, undefined, "owner"), /owner-settings|Group info/);
  }
});
