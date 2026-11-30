const STORE = "impo-push";
const STATE_URL = "/app/push-state.json";
const APP_PATH = "/app/";
const SESSION_CATEGORIES = ["chat", "tasks", "scheduledTasks"];

const text = (value) => (typeof value === "string" ? value : "");
const same = (a, b) => !!a && !!b && a.toLowerCase() === b.toLowerCase();

async function readState() {
  try {
    const cache = await caches.open(STORE);
    const response = await cache.match(STATE_URL);
    const state = response ? await response.json() : null;
    return state && typeof state.registrationId === "string" ? state : null;
  } catch {
    return null;
  }
}

function pushData(event) {
  try {
    const message = event.data ? event.data.json() : null;
    const data = message && message.data;
    return data && typeof data === "object" ? data : null;
  } catch {
    return null;
  }
}

async function appWindows() {
  const windows = await self.clients.matchAll({
    type: "window",
    includeUncontrolled: true,
  });
  return windows.filter((client) => {
    try {
      const url = new URL(client.url);
      return (
        url.origin === self.location.origin && url.pathname.startsWith(APP_PATH)
      );
    } catch {
      return false;
    }
  });
}

async function tell(message) {
  for (const client of await appWindows()) client.postMessage(message);
}

function alertOf(data, registrationId) {
  const category = text(data.category);
  const eventId = text(data.eventId);
  const ownerId = text(data.ownerId);
  const targetId = text(data.targetId);
  const title = text(data.title).trim();
  if (!category || !eventId || !ownerId || !targetId) return null;
  if (!title || typeof data.body !== "string") return null;
  const sessionId = SESSION_CATEGORIES.includes(category)
    ? text(data.sessionId)
    : "";
  return {
    title,
    body: data.body,
    tag: sessionId || eventId,
    target: {
      eventId,
      ownerId,
      category,
      targetId,
      registrationId,
      ...(sessionId ? { sessionId } : {}),
    },
  };
}

async function received(event) {
  const data = pushData(event);
  if (!data || data.version !== "1") return;
  const state = await readState();
  if (!state || !same(state.registrationId, text(data.registrationId))) return;
  const alert = alertOf(data, state.registrationId);
  if (!alert) return;
  await self.registration.showNotification(alert.title, {
    body: alert.body,
    tag: alert.tag,
    renotify: true,
    data: alert.target,
  });
  await tell({ type: "impo:push", appBadge: data.appBadge });
}

async function opened(target) {
  const windows = await appWindows();
  const client =
    windows.find((candidate) => candidate.focused) ||
    windows.find((candidate) => candidate.visibilityState === "visible") ||
    windows[0];
  if (client) {
    try {
      await client.focus();
    } catch {
      await Promise.resolve();
    }
    client.postMessage({ type: "impo:open-notification", target });
    return;
  }
  await self.clients.openWindow(
    `${APP_PATH}?push=${encodeURIComponent(JSON.stringify(target))}`,
  );
}

self.addEventListener("install", (event) => {
  event.waitUntil(self.skipWaiting());
});

self.addEventListener("activate", (event) => {
  event.waitUntil(self.clients.claim());
});

self.addEventListener("push", (event) => {
  event.waitUntil(received(event));
});

self.addEventListener("notificationclick", (event) => {
  const target = event.notification.data;
  event.notification.close();
  if (target && typeof target === "object") event.waitUntil(opened(target));
});
