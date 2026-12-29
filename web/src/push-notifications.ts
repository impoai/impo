import { parseAlertTarget, readNotifications, type AlertCategory } from "./push-logic";

export const PUSH_WORKER_URL = "/app/push-sw.js";
export const PUSH_SCOPE = "/app/";

export async function pushRegistration(): Promise<
  ServiceWorkerRegistration | undefined
> {
  try {
    if (typeof navigator === "undefined" || !("serviceWorker" in navigator))
      return undefined;
    return await navigator.serviceWorker.getRegistration(PUSH_SCOPE);
  } catch {
    return undefined;
  }
}

export async function closePushNotifications(tag?: string): Promise<void> {
  const registration = await pushRegistration();
  if (!registration || typeof registration.getNotifications !== "function")
    return;
  try {
    const shown = await registration.getNotifications(tag ? { tag } : undefined);
    for (const notification of shown) notification.close();
  } catch {
    return;
  }
}

export async function closeReadPushNotifications(
  unread: readonly { sessionId: string }[],
): Promise<void> {
  const registration = await pushRegistration();
  if (!registration || typeof registration.getNotifications !== "function")
    return;
  try {
    const shown = await registration.getNotifications();
    for (const notification of readNotifications(shown, unread))
      notification.close();
  } catch {
    return;
  }
}

export async function closePushCategory(category: AlertCategory): Promise<void> {
  const registration = await pushRegistration();
  if (!registration || typeof registration.getNotifications !== "function") return;
  try {
    for (const notification of await registration.getNotifications())
      if (parseAlertTarget(notification.data)?.category === category) notification.close();
  } catch {}
}
