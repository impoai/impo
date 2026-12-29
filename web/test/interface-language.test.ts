import assert from "node:assert/strict";
import test from "node:test";
import { JSDOM } from "jsdom";
import { ImpoClient } from "../src/api/client";
import { english, loadCatalog } from "../src/i18n/catalog";
import { languageChoice, matchInterfaceLanguage, resolveInterfaceLanguage } from "../src/i18n/languages";
import { acceptLanguage, initializeLanguage, selectLanguage, t } from "../src/i18n/runtime";
import { pushSyncStep, type PushRegistration } from "../src/push-logic";
import { countMark, spaceMarkLabel } from "../src/read-state-logic";
import { modelChoicePatch, modelSummary, selectedPowerModel } from "../src/models";
import { usageLine } from "../src/reply-text";

test("selects the first supported device language and normalizes its contract tag", () => {
  assert.equal(matchInterfaceLanguage(["it-IT", "ZH_hk", "en"]), "zh-TW");
  assert.equal(matchInterfaceLanguage(["zh-Hant-CN"]), "zh-TW");
  assert.equal(matchInterfaceLanguage(["zh-Hans-TW"]), "zh-CN");
  assert.equal(matchInterfaceLanguage(["zh-MO"]), "zh-TW");
  assert.equal(matchInterfaceLanguage(["zh-SG"]), "zh-CN");
  assert.equal(matchInterfaceLanguage(["pt-PT"]), "pt-BR");
  assert.equal(matchInterfaceLanguage(["en-GB", "zh-HK"]), "en-US");
  assert.equal(matchInterfaceLanguage(["it-IT"]), "en-US");
  assert.equal(resolveInterfaceLanguage("de-DE", ["zh-CN"]), "de-DE");
  assert.equal(languageChoice("zh-HK"), "system");
});

test("loads the requested catalog and uses English for languages without catalogs", async () => {
  assert.equal(await loadCatalog("en-US"), english);
  assert.equal(await loadCatalog("fr-FR"), english);
  for (const language of ["zh-CN", "zh-TW"] as const) {
    const catalog = await loadCatalog(language);
    assert.notEqual(catalog["app.name"], english["app.name"]);
    assert.deepEqual(Object.keys(catalog).sort(), Object.keys(english).sort());
  }
  assert.notEqual((await loadCatalog("zh-CN"))["app.name"], (await loadCatalog("zh-TW"))["app.name"]);
  for (const language of ["ja-JP", "ko-KR", "es-ES"] as const) {
    const catalog = await loadCatalog(language);
    assert.notEqual(catalog["app.letSBegin"], english["app.letSBegin"]);
    assert.deepEqual(Object.keys(catalog).sort(), Object.keys(english).sort());
  }
});

test("sets the selected contract header on the same client, retries, and public media requests", async () => {
  const dom = new JSDOM("<!doctype html><html lang='en'><title>Impo</title></html>", { url: "https://impo.ai/app/" });
  const globals = {
    window: dom.window,
    localStorage: dom.window.localStorage,
    document: dom.window.document,
    location: dom.window.location,
  };
  const descriptors = Object.fromEntries(Object.keys(globals).map((name) => [name, Object.getOwnPropertyDescriptor(globalThis, name)]));
  for (const [name, value] of Object.entries(globals)) {
    Object.defineProperty(globalThis, name, { configurable: true, value, writable: true });
  }
  try {
    const requests: { language: string | null; authorization: string | null; credentials: string | undefined }[] = [];
    const fetcher: typeof fetch = async (_url, init) => {
      const headers = new Headers(init?.headers);
      requests.push({ language: headers.get("Accept-Language"), authorization: headers.get("Authorization"), credentials: init?.credentials });
      return new Response("{}", { status: requests.length === 1 ? 401 : 200 });
    };
    const legacy = { id: "kimi-k3.1-pro", name: "Kimi", maker: "moonshot" };
    const models = { power: [legacy], catalog: [legacy], admin: true };
    const usage = { model: legacy.id, inputTokens: 123, cachedInputTokens: 0, outputTokens: 1, reasoningTokens: 0, credits: 2, costUsd: null };
    function checkAutomaticPro() {
      assert.equal(modelSummary({ mode: "Power", model: null }), "Pro");
      assert.equal(modelSummary({ mode: "Power", model: legacy.id }, models), "Pro");
      assert.equal(modelSummary({ mode: "Balanced", model: legacy.id }, models), "均衡");
      assert.equal(selectedPowerModel({ model: legacy.id }, models), undefined);
      assert.throws(() => modelChoicePatch(legacy.id, models));
      assert.throws(() => modelChoicePatch(legacy.id, models, true));
      assert.doesNotMatch(usageLine(usage), /kimi/i);
      assert.match(usageLine(usage), /123/);
    }
    dom.window.localStorage.setItem("impo:language", "zh-CN");
    await initializeLanguage();
    const api = new ImpoClient("account", async () => "token", fetcher).forOwner("group");
    assert.equal(t("app.name"), "应诺");
    checkAutomaticPro();
    assert.equal(spaceMarkLabel(countMark(1)), "1 条未读消息");
    assert.equal(acceptLanguage()["Accept-Language"], "zh-CN");
    assert.equal(dom.window.document.documentElement.lang, "zh-CN");
    await api.response("/profile", { headers: { "Accept-Language": "unsupported" } });
    await selectLanguage("zh-TW");
    assert.equal(dom.window.localStorage.getItem("impo:language"), "zh-TW");
    assert.equal(dom.window.document.documentElement.lang, "zh-TW");
    assert.equal(t("app.name"), "應諾");
    checkAutomaticPro();
    assert.equal(spaceMarkLabel(countMark(2)), "2 則未讀訊息");
    await api.response("/profile");
    await api.media("/api/v1/speech/ticket", new AbortController().signal);
    await selectLanguage("en-US");
    assert.equal(selectedPowerModel({ model: legacy.id }, models), legacy.id);
    assert.match(usageLine(usage), /kimi/);
    assert.deepEqual(requests, [
      { language: "zh-CN", authorization: "Bearer token", credentials: "omit" },
      { language: "zh-CN", authorization: "Bearer token", credentials: "omit" },
      { language: "zh-TW", authorization: "Bearer token", credentials: "omit" },
      { language: "zh-TW", authorization: null, credentials: "omit" },
    ]);
  } finally {
    await selectLanguage("system");
    dom.window.close();
    for (const [name, descriptor] of Object.entries(descriptors)) {
      if (descriptor) Object.defineProperty(globalThis, name, descriptor);
      else Reflect.deleteProperty(globalThis, name);
    }
  }
});

test("updates push registration when only the interface language changed", () => {
  const registration: PushRegistration = {
    account: "account", registrationId: "id", enabled: true, tokenDigest: "digest", language: "en-US", registeredAt: 1,
  };
  const registrationState = { now: 2, registration, tokenDigest: "digest", permission: "granted" as const };
  assert.deepEqual(pushSyncStep({ ...registrationState, language: "zh-TW" }), { kind: "register", tokenDigest: "digest" });
  assert.deepEqual(pushSyncStep({ ...registrationState, language: "en-US" }), { kind: "none" });
  assert.deepEqual(pushSyncStep({ ...registrationState, registration: { ...registration, language: undefined }, language: "en-US" }), { kind: "register", tokenDigest: "digest" });
});
