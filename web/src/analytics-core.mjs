// Shared by the Web app, bundled Desktop renderer and public website.
export const measurementId = "G-HNVPG0Q23D";
export const consentKey = "impo:analytics-consent";
const screens = {
  "/": "main_chat", "/feed": "today", "/gadgets": "gadgets",
  "/rewind": "rewind", "/rewind/start": "rewind", "/tasks": "conversations", "/triggers": "triggers",
  "/connections": "connections", "/settings": "settings",
  "/browser": "browser", "/agent": "agent",
};
const allowedScreens = new Set([...Object.values(screens), "conversation", "rewind_detail", "trigger", "home", "partners", "privacy", "terms", "support", "documentation"]);

// Never derive event names, titles or URLs from user content or route parameters.
export function appScreen(path) {
  if (screens[path]) return screens[path];
  if (/^\/tasks\/[^/]+$/.test(path)) return "conversation";
  if (/^\/gadgets\/[^/]+$/.test(path)) return "gadgets";
  if (/^\/rewind\/[^/]+$/.test(path)) return "rewind_detail";
  if (/^\/triggers\/[^/]+$/.test(path)) return "trigger";
  if (/^\/connections\/[^/]+$/.test(path)) return "connections";
  return null;
}

export function siteScreen(path) {
  if (/^\/(?:zh-CN|zh-TW|ja|ko|es|fr|de|pt-BR)\/$/.test(path) || path === "/") return "home";
  if (/^\/(?:(?:zh-CN|zh-TW|ja|ko|es|fr|de|pt-BR)\/)?partners\/$/.test(path)) return "partners";
  if (["/privacy/", "/terms/", "/support/"].includes(path)) return path.split("/")[1];
  if (path.startsWith("/docs/")) return "documentation";
  return null;
}

export function createUsageAnalytics(browser, production = true) {
  let current = null;
  let initialized = false;
  let loading = false;
  let loaded = false;
  let last = null;
  const disabledKey = `ga-disable-${measurementId}`;
  const read = () => {
    try { return browser.localStorage.getItem(consentKey) === "granted"; }
    catch { return false; }
  };
  let enabled = read();
  const permitted = () => production && enabled && current !== null;
  browser[disabledKey] = !permitted();
  function tag() { browser.dataLayer.push(arguments); }
  function parameters() {
    return {
      page_location: `https://impo.ai/${current.surface === "site" ? "" : "app/"}${current.name}`,
      page_title: current.name, page_referrer: "", screen_name: current.name,
      client_surface: current.surface, send_to: measurementId,
    };
  }
  function send() {
    if (!permitted() || !loaded) return;
    browser[disabledKey] = false;
    if (!initialized) {
      tag("consent", "default", { analytics_storage: "granted", ad_storage: "denied", ad_user_data: "denied", ad_personalization: "denied" });
      tag("js", new Date());
      initialized = true;
    }
    tag("consent", "update", { analytics_storage: "granted", ad_storage: "denied", ad_user_data: "denied", ad_personalization: "denied" });
    tag("config", measurementId, { ...parameters(), send_page_view: false, allow_google_signals: false, allow_ad_personalization_signals: false, ignore_referrer: true });
    const key = `${current.surface}/${current.name}`;
    if (last !== key) { tag("event", "page_view", parameters()); last = key; }
  }
  function update() {
    browser[disabledKey] = !permitted();
    if (!permitted()) { last = null; return; }
    if (loaded) { send(); return; }
    if (loading) return;
    loading = true;
    browser.dataLayer = browser.dataLayer || [];
    const script = browser.document.createElement("script");
    script.async = true;
    script.src = `https://www.googletagmanager.com/gtag/js?id=${measurementId}`;
    script.onload = () => { loaded = true; loading = false; send(); };
    script.onerror = () => { loading = false; script.remove(); };
    browser.document.head.append(script);
  }
  function clearCookies() {
    for (const cookie of browser.document.cookie.split(";")) {
      const name = cookie.trim().split("=")[0];
      if (!/^_ga(?:_|$)/.test(name)) continue;
      for (const domain of ["", browser.location.hostname, ".impo.ai"]) {
        browser.document.cookie = `${name}=; Max-Age=0; Path=/${domain ? `; Domain=${domain}` : ""}; SameSite=Lax`;
      }
    }
  }
  function applyConsent(value) {
    enabled = value;
    browser[disabledKey] = !permitted();
    if (!value) {
      if (initialized) tag("consent", "update", { analytics_storage: "denied", ad_storage: "denied", ad_user_data: "denied", ad_personalization: "denied" });
      clearCookies();
    }
    update();
    browser.dispatchEvent(new Event("impo:analytics-change"));
  }
  browser.addEventListener("storage", event => { if (event.key === consentKey || event.key === null) applyConsent(read()); });
  return {
    enabled: () => enabled,
    setEnabled(value) {
      try { browser.localStorage.setItem(consentKey, value ? "granted" : "denied"); }
      catch { value = false; }
      applyConsent(value);
    },
    screen(name, surface) {
      current = allowedScreens.has(name) && ["web", "desktop", "site"].includes(surface) ? { name, surface } : null;
      update();
    },
    filmStarted() {
      if (permitted() && loaded && current.surface === "site") tag("event", "film_start", parameters());
    },
  };
}
