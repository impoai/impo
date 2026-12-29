import assert from "node:assert/strict";
import test from "node:test";
import { readFileSync } from "node:fs";
import { JSDOM } from "jsdom";
import { act } from "react";
import { MemoryRouter, Route, Routes, useLocation } from "react-router";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import type { Session } from "../src/session.tsx";
import type { KeptSpaces } from "../src/spaces.ts";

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
  localStorage: view.localStorage,
  matchMedia: view.matchMedia,
  document: view.document,
  HTMLElement: view.HTMLElement,
  Element: view.Element,
  Node: view.Node,
  MouseEvent: view.MouseEvent,
  KeyboardEvent: view.KeyboardEvent,
  requestAnimationFrame: view.requestAnimationFrame.bind(view),
  cancelAnimationFrame: view.cancelAnimationFrame.bind(view),
  IS_REACT_ACT_ENVIRONMENT: true,
  CSS: { supports: () => false, escape: (value: string) => value },
});
const { createRoot } = await import("react-dom/client");
const { ActiveOwnerProvider, OwnerSwitch } = await import("../src/FamilyContext.tsx");
const { AccountUnreadProvider } = await import("../src/read-state.tsx");
const { SessionContext } = await import("../src/session.tsx");
const { FamilyJoinProvider } = await import("../src/FamilyJoin.tsx");
const { FamilySettings } = await import("../src/FamilySettings.tsx");
const { noSpaces } = await import("../src/spaces.ts");
const { AppearanceProvider } = await import("../src/appearance.tsx");
const { default: SpacesPage, SpacesColumn } = await import("../src/SpacesPage.tsx");
const { selectLanguage } = await import("../src/i18n/runtime.ts");

const personal = "11111111-1111-4111-8111-111111111111";
const groups = Array.from({ length: 12 }, (_, index) => ({
  ownerId: `7d1f0e2a-3b4c-4d5e-8f60-${String(index + 1).padStart(12, "0")}`,
  kind: "family",
  name: `Climbing club ${index + 1}`,
  role: "member",
}));
const answers: Record<string, unknown> = {
  "/profile": { assistantName: "Momo", avatarIndex: 1, family: true, onboarded: true },
  "/contexts": { contexts: [{ ownerId: personal, kind: "personal", name: "Personal", role: null }, ...groups] },
  "/family": { family: { id: groups[0].ownerId, name: groups[0].name, role: "member" }, canCreate: true },
  "/family/members": { members: [] },
  "/family/invites": { invites: [] },
};

function Where() {
  return <output data-testid="where">{useLocation().pathname}</output>;
}

const member = (name: string, self = false) => ({
  id: `m_${name}`,
  status: "active",
  role: "member",
  person: { userId: `u_${name}`, name, imageUrl: null, self },
  contact: null,
  invitedAt: null,
  joinedAt: null,
  expiresAt: null,
});

async function withSpaces(
  run: (host: HTMLElement, switched: (string | undefined)[], cache: QueryClient) => Promise<void>,
  open: { owner?: string; spaces?: KeptSpaces; family?: unknown; members?: unknown; location?: string; column?: boolean; restoring?: boolean } = {},
) {
  const cache = new QueryClient({ defaultOptions: { queries: { retry: false, staleTime: Infinity } } });
  cache.setQueryData(["/profile"], answers["/profile"]);
  cache.setQueryData(["family", "contexts"], answers["/contexts"]);
  cache.setQueryData(["family", "family"], open.family ?? answers["/family"]);
  cache.setQueryData(["family", "members"], open.members ?? answers["/family/members"]);
  cache.setQueryData(["family-invites"], answers["/family/invites"]);
  const api = {
    owner: undefined,
    forOwner: () => api,
    get: async (path: string) => {
      if (path in answers) return answers[path];
      throw new Error(`No answer for ${path}`);
    },
  };
  const session = { api, restoring: open.restoring } as unknown as Session;
  const switched: (string | undefined)[] = [];
  const owner = {
    owner: open.owner,
    switchTo: (next: string | undefined) => switched.push(next),
    joinFamily: () => {},
    dropFamily: () => {},
    keepMemberships: () => {},
    setNewCircle: () => {},
    showNotice: () => {},
    dismissNotice: () => {},
    spaces: open.spaces ?? noSpaces,
    keep: () => {},
    settingUp: false,
    setSettingUp: () => {},
  };
  const host = document.createElement("main");
  document.body.append(host);
  const root = createRoot(host);
  await act(async () => {
    root.render(
      <SessionContext.Provider value={session}>
        <QueryClientProvider client={cache}>
          <AccountUnreadProvider value={{ unread: undefined, change: () => {} }}>
            <ActiveOwnerProvider value={owner}>
              <FamilyJoinProvider>
                <MemoryRouter initialEntries={[open.location ?? "/feed"]}>
                  <OwnerSwitch align="start" />
                  <Where />
                  <Routes>
                    <Route path="/feed" element={<p>Moments</p>} />
                    <Route path="/spaces" element={<AppearanceProvider>{open.column ? <SpacesColumn /> : <SpacesPage />}</AppearanceProvider>} />
                    <Route path="/settings" element={<FamilySettings />} />
                  </Routes>
                </MemoryRouter>
              </FamilyJoinProvider>
            </ActiveOwnerProvider>
          </AccountUnreadProvider>
        </QueryClientProvider>
      </SessionContext.Provider>,
    );
  });
  try {
    await run(host, switched, cache);
  } finally {
    await act(async () => root.unmount());
    host.remove();
    cache.clear();
  }
}

const where = (host: HTMLElement) => host.querySelector('[data-testid="where"]')?.textContent;
const spaceRows = (host: HTMLElement) =>
  [...host.querySelectorAll<HTMLElement>('[data-testid="owner-personal"], [data-testid="owner-family"]')];

async function openSpaces(host: HTMLElement) {
  const control = host.querySelector<HTMLElement>('[data-testid="sidebar-switch"]')!;
  assert.equal(control.getAttribute("aria-haspopup"), null, "the switch opens a page, not a menu");
  await act(async () => control.click());
  assert.equal(where(host), "/spaces");
  assert.ok(host.querySelector('[data-testid="spaces.page"]'));
  assert.deepEqual([...host.querySelectorAll('[role="menu"], [role="menuitemradio"], dialog')]
    .filter((element) => !element.closest("[popover]")), [], "no menu or dialog");
}

test("the switch opens the Spaces page; with 12 groups every row is on it and the last one switches", async () => {
  await withSpaces(async (host, switched) => {
    await openSpaces(host);
    assert.equal(host.querySelector("h1")?.textContent, "Impo");
    const rows = spaceRows(host);
    assert.equal(rows.length, 13, "Personal and all 12 groups, no height limit or cut-off");
    assert.equal(rows[0].dataset.testid, "owner-personal");
    assert.equal(rows[0].querySelector("img.personal-mark")?.getAttribute("src"), "/app/assets/impo-home-light.png");
    assert.equal(rows[0].getAttribute("aria-current"), "true", "the open space is marked current");
    assert.equal(host.querySelector("svg.spaces-check"), null, "no row draws a check mark");
    assert.deepEqual(
      rows.slice(1).map((row) => row.dataset.owner),
      groups.map((group) => group.ownerId),
      "the groups in GET /contexts order",
    );
    for (let element: HTMLElement | null = rows[12]; element && element !== host; element = element.parentElement)
      assert.equal(element.style.maxHeight, "", "nothing above the rows caps the list's height");
    const last = rows[12];
    assert.equal(last.getAttribute("aria-label"), "Climbing club 12");
    assert.equal(last.querySelector(".space-row-preview"), null);
    assert.equal(last.getAttribute("role"), "button");
    await act(async () => {
      last.focus();
      last.dispatchEvent(new view.KeyboardEvent("keydown", { key: "Enter", bubbles: true, cancelable: true }));
    });
    assert.equal(where(host), "/feed", "the page closes back to where the person was");
    assert.deepEqual(switched, [groups[11].ownerId], "and switches to the chosen group");
  });
});

test("choosing the open space only closes the page", async () => {
  await withSpaces(async (host, switched) => {
    await openSpaces(host);
    await act(async () => spaceRows(host)[0].click());
    assert.equal(where(host), "/feed");
    assert.deepEqual(switched, []);
  });
});

test("Group info keeps one working member rename as the kept name refreshes", async (context) => {
  const group = groups[0];
  const keptName = "Kept Group";
  const errors = context.mock.method(console, "error");
  await withSpaces(
    async (host, _switched, cache) => {
      const names = () => [...host.querySelectorAll('[data-testid="family-name"]')].map((name) => name.textContent);
      const rename = () => host.querySelectorAll<HTMLButtonElement>('button[aria-label="Rename group"]');
      assert.deepEqual(names(), [keptName]);
      assert.equal(rename().length, 1);
      const pencil = rename()[0];
      await act(async () => {
        cache.setQueryData(["family", "family"], {
          canCreate: true,
          family: { id: group.ownerId, name: group.name, role: "member", members: 2 },
        });
        await new Promise((resolve) => setTimeout(resolve, 0));
      });
      assert.deepEqual(names(), [group.name]);
      assert.equal(rename().length, 1);
      assert.equal(rename()[0], pencil);
      await act(async () => pencil.click());
      assert.equal(host.querySelector<HTMLInputElement>('section[aria-label="Rename group"] input')?.value, group.name);
    },
    {
      location: "/settings#family",
      owner: group.ownerId,
      family: { family: null, canCreate: true },
      spaces: {
        ...noSpaces,
        families: { [group.ownerId]: { name: keptName, people: [], role: "member" } },
      },
    },
  );
  assert.ok(!errors.mock.calls.some(({ arguments: [message, ...values] }) =>
    String(message).includes("same key") && values.includes(group.ownerId)));
});

test("Esc closes the page back to where the person was", async () => {
  await withSpaces(async (host, switched) => {
    await openSpaces(host);
    await act(async () => {
      view.dispatchEvent(new view.KeyboardEvent("keydown", { key: "Escape", bubbles: true, cancelable: true }));
    });
    assert.equal(where(host), "/feed");
    assert.equal(host.querySelector('[data-testid="spaces.page"]'), null);
    assert.deepEqual(switched, []);
  });
});

test("the action rows follow the spaces in their own group", async () => {
  await withSpaces(async (host) => {
    await openSpaces(host);
    const groupsOnPage = [...host.querySelectorAll<HTMLElement>(".spaces-group")];
    assert.equal(groupsOnPage.length, 2);
    assert.ok(groupsOnPage.every((group) => group.classList.contains("astryx-card")), "each group is one card");
    assert.equal(spaceRows(host).filter((row) => !groupsOnPage[0].contains(row)).length, 0);
    assert.equal(groupsOnPage[0].querySelectorAll(".spaces-action").length, 0);
    const actions = [...groupsOnPage[1].querySelectorAll<HTMLElement>(".spaces-action")].map((row) => row.dataset.testid);
    assert.deepEqual(actions, ["owner-create", "owner-join-code"]);
  });
});

test("a group that is not open keeps its kept faces and people count; the mark and Group only when never known", async () => {
  const [kept, open, never] = groups;
  const spaces: KeptSpaces = {
    ...noSpaces,
    owner: open.ownerId,
    switch: true,
    ready: true,
    families: {
      [kept.ownerId]: {
        name: kept.name,
        people: ["Me", "Ann", "Bo", "Cy"].map((name) => ({ name, imageUrl: null })),
        count: 4,
      },
    },
  };
  await withSpaces(
    async (host) => {
      await openSpaces(host);
      const row = (group: { ownerId: string }) => spaceRows(host).find((element) => element.dataset.owner === group.ownerId)!;
      assert.match(row(kept).getAttribute("aria-label") ?? "", /^Climbing club 1, 4 people/);
      assert.equal(row(kept).querySelectorAll(".spaces-picture .person-face").length, 3);
      assert.equal(row(kept).querySelector(".spaces-picture .family-mark"), null);
      assert.match(row(open).getAttribute("aria-label") ?? "", /^Climbing club 2, 2 people/);
      assert.equal(row(open).getAttribute("aria-current"), "true");
      assert.equal(row(open).querySelectorAll(".spaces-picture .person-face").length, 2);
      assert.match(row(never).getAttribute("aria-label") ?? "", /^Climbing club 3, Group/);
      assert.equal(row(never).querySelector(".spaces-picture .person-face"), null);
      assert.ok(row(never).querySelector(".spaces-picture .family-mark"));
    },
    {
      owner: open.ownerId,
      spaces,
      family: { family: { id: open.ownerId, name: open.name, role: "member" }, canCreate: true },
      members: { members: [member("Me", true), member("Lin")] },
    },
  );
});

test("the Personal row follows app appearance even when the custom photo is selected", async () => {
  const owner = groups[0].ownerId;
  const spaces = { ...noSpaces, owner, switch: true, ready: true, personal: { avatarIndex: 6, name: "Old", browserEnabled: true } };
  const key = "impo:appearance";
  for (const column of [false, true]) {
    await withSpaces(async (host) => {
      const rows = spaceRows(host);
      const avatar = rows[0].querySelector("img.spaces-picture.personal-mark");
      assert.equal(avatar?.getAttribute("src"), "/app/assets/impo-home-light.png");
      await act(async () => {
        view.localStorage.setItem(key, "dark");
        view.dispatchEvent(new view.StorageEvent("storage", { key, newValue: "dark" }));
      });
      view.localStorage.removeItem(key);
      assert.equal(avatar?.getAttribute("src"), "/app/assets/impo-home-dark.png");
      assert.equal(rows.slice(1).some(row => row.querySelector("img.personal-mark")), false);
    }, { location: "/spaces", owner, spaces, column });
  }
});

test("Personal keeps the home avatar before its look loads and group initials keep their colors", async () => {
  const [kept, open] = groups;
  const spaces: KeptSpaces = {
    ...noSpaces,
    owner: open.ownerId,
    switch: true,
    ready: true,
    families: { [kept.ownerId]: { name: kept.name, people: [{ name: "Ann Lee", imageUrl: null }], count: 1 } },
  };
  await withSpaces(
    async (host) => {
      await openSpaces(host);
      const personalRow = spaceRows(host).find((row) => row.dataset.testid === "owner-personal")!;
      assert.equal(personalRow.querySelector("img.spaces-picture.personal-mark")?.getAttribute("src"), "/app/assets/impo-home-light.png");
      assert.equal(personalRow.querySelector(".personal-agent-avatar"), null);
      const keptRow = spaceRows(host).find((row) => row.dataset.owner === kept.ownerId)!;
      assert.equal(keptRow.querySelector(".person-face .person-face-initials")?.textContent, "AL");
    },
    {
      owner: open.ownerId,
      spaces,
      family: { family: { id: open.ownerId, name: open.name, role: "member" }, canCreate: true },
      members: { members: [member("Me", true)] },
    },
  );
  const source = (path: string) => readFileSync(new URL(`../src/${path}`, import.meta.url), "utf8");
  const rule = (css: string, selector: string) => {
    const start = css.indexOf(`\n${selector}{`);
    assert.notEqual(start, -1, `${selector} has a rule`);
    return css.slice(start, css.indexOf("}", start));
  };
  const css = source("styles.ts");
  assert.match(rule(css, ".personal-mark.personal-mark"), /border-radius:28%;border:var\(--impo-line\) solid var\(--impo-edge\)/);
  assert.doesNotMatch(rule(css, ".spaces-picture-mark"), /border-radius/);
  assert.match(css, /--impo-initials:light-dark\(#D3E8D5,#2D4B3B\)/);
  assert.match(rule(css, ".person-face-initials"), /background:var\(--impo-initials\);color:var\(--color-accent\)/);
  assert.match(source("generated/impo.css"), /--color-accent: light-dark\(#264D3D, #C3D8C6\)/);
  assert.match(source("CommandPalette.tsx"), /"command-picture-mark personal-mark"/);
});


test("conversation list headers show the localized product name without a separate status row in both layouts", async () => {
  for (const column of [false, true]) {
    for (const [language, name] of [["en-US", "Impo"], ["zh-CN", "应诺"], ["zh-TW", "應諾"], ["ja-JP", "Impo"], ["ko-KR", "Impo"], ["es-ES", "Impo"]] as const) {
      await selectLanguage(language);
      await withSpaces(async (host) => {
        assert.equal(host.querySelector('[data-testid="groups.title"]')?.textContent, name);
        assert.equal(host.querySelector('[data-testid="groups.title"]')?.tagName, "H1");
        assert.equal(host.querySelectorAll("input").length, 0);
        assert.equal(spaceRows(host).length, 13);
        assert.ok(host.querySelector(".spaces-titlebar .spaces-title-slot h1"));
        assert.equal(host.querySelector('[data-testid="groups.syncStatus"]'), null);
        assert.ok(host.querySelector('[data-testid="groups.me"]'));
      }, { location: "/spaces", column });
    }
  }
  await selectLanguage("en-US");
});

test("conversation list header replaces the product name with offline retry and keeps Settings navigation", async () => {
  await withSpaces(async (host) => {
    const header = host.querySelector(".group-list-header")!;
    assert.equal(header.querySelector("h1"), null);
    const retry = header.querySelector<HTMLButtonElement>('.spaces-titlebar .spaces-title-slot [data-testid="groups.syncStatus"] button')!;
    assert.equal(retry.textContent?.trim(), "Not connected");
    assert.equal(host.querySelector(".wide-space-rows .space-sync-status"), null);
    assert.equal(header.querySelector(".spaces-header-tools .space-sync-status"), null);
    await act(async () => retry.click());
    assert.equal(spaceRows(host).length, 13);
    await act(async () => host.querySelector<HTMLButtonElement>('[data-testid="groups.me"]')!.click());
    assert.equal(where(host), "/settings");
  }, { location: "/spaces", restoring: true });
});
