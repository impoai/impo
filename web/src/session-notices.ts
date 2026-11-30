import {
  closePushNotifications,
  closeReadPushNotifications,
} from "./push-notifications";

export function closeSessionNotices(sessionId: string) {
  if (typeof window === "undefined") return;
  void window.impoDesktop?.clearNotice?.(sessionId).catch(() => {});
  void closePushNotifications(sessionId);
}

let sweepDue = true;

export function sweepNoticesOnNextRead() {
  sweepDue = true;
}

export function sweepReadNotices(unread: readonly { sessionId: string }[]) {
  if (!sweepDue || typeof window === "undefined" || window.impoDesktop) return;
  sweepDue = false;
  void closeReadPushNotifications(unread);
}
