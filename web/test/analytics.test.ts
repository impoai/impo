import test from "node:test";
import assert from "node:assert/strict";
import { appScreen, siteScreen, createUsageAnalytics, consentKey, measurementId } from "../src/analytics-core.mjs";

function browserFixture(consent?: string) {
  const values = new Map(consent ? [[consentKey, consent]] : []);
  const scripts: Array<{ onload(): void; onerror(): void }> = [];
  const browser = Object.assign(new EventTarget(), {
    location: { hostname: "impo.ai" },
    localStorage: { getItem: (key: string) => values.get(key) ?? null, setItem: (key: string, value: string) => values.set(key, value) },
    document: { cookie: "", createElement: () => ({ remove() {} }), head: { append: (script: (typeof scripts)[number]) => scripts.push(script) } },
    dataLayer: [] as IArguments[],
  });
  const analytics = createUsageAnalytics(browser as unknown as Window);
  const events = () => browser.dataLayer.map(value => Array.from(value)).filter(value => value[0] === "event");
  return { browser, scripts, analytics, events, values };
}

test("private route parameters, unknown pages and admin paths never become analytics data", () => {
  assert.equal(appScreen("/tasks/private-title-and-user-id"), "conversation");
  assert.equal(appScreen("/gadgets/private-device-id"), "gadgets");
  assert.equal(appScreen("/settings"), "settings");
  for (const route of ["/admin", "/internal", "/unknown", "/tasks/id/private-child", "/settings?email=private"]) assert.equal(appScreen(route), null);
  assert.equal(siteScreen("/docs/gadgets/overview/"), "documentation");
  assert.equal(siteScreen("/zh-CN/"), "home");
  assert.equal(siteScreen("/pt-BR/partners/"), "partners");
  assert.equal(siteScreen("/app/tasks/private-id"), null);
  const f = browserFixture("granted");
  f.analytics.screen("private message", "web");
  assert.equal(f.scripts.length, 0);
});

test("no SDK request before opt-in; revoking while loading drops the pending event", () => {
  const f = browserFixture();
  f.analytics.screen("main_chat", "web");
  assert.equal(f.scripts.length, 0);
  f.analytics.setEnabled(true);
  assert.equal(f.scripts.length, 1);
  f.analytics.setEnabled(false);
  f.scripts[0].onload();
  assert.equal(f.events().length, 0);
  assert.equal(f.values.get(consentKey), "denied");
  assert.equal((f.browser as unknown as Record<string, unknown>)[`ga-disable-${measurementId}`], true);
});

test("consented navigation sends only canonical names and revocation stops later events", () => {
  const f = browserFixture("granted");
  f.analytics.screen(appScreen("/tasks/secret-id"), "desktop");
  f.scripts[0].onload();
  f.analytics.screen(appScreen("/tasks/another-id"), "desktop");
  assert.equal(f.events().length, 1);
  const payload = f.events()[0][2];
  assert.equal(payload.page_location, "https://impo.ai/app/conversation");
  assert.equal(payload.page_title, "conversation");
  assert.equal(payload.page_referrer, "");
  assert.equal(payload.client_surface, "desktop");
  assert.ok(!JSON.stringify(f.browser.dataLayer).includes("secret-id"));
  f.analytics.setEnabled(false);
  f.analytics.screen("settings", "desktop");
  assert.equal(f.events().length, 1);
});

test("failed persistence fails closed and development builds do not load Google", () => {
  const f = browserFixture();
  f.browser.localStorage.setItem = () => { throw new Error("blocked"); };
  f.analytics.screen("home", "site");
  f.analytics.setEnabled(true);
  assert.equal(f.analytics.enabled(), false);
  assert.equal(f.scripts.length, 0);
  const dev = createUsageAnalytics(f.browser as unknown as Window, false);
  dev.screen("main_chat", "web");
  dev.setEnabled(true);
  assert.equal(f.scripts.length, 0);
});
