import { t } from "./i18n/runtime";
import { useSyncExternalStore } from "react";

// Auto read (contracts/message-actions.md, Auto read): Main Chat's speaker switch. It belongs to this
// browser or desktop app, not the account, so it survives sign-out and switching between Personal and a
// Family (clearAccountStorage only removes account-scoped keys). Default off.
export const AUTO_READ_KEY = "chat.autoRead";
const changeEvent = "impo:auto-read-change";

function subscribe(listener: () => void) {
  window.addEventListener(changeEvent, listener);
  window.addEventListener("storage", listener);
  return () => {
    window.removeEventListener(changeEvent, listener);
    window.removeEventListener("storage", listener);
  };
}

// Set while storage refuses writes (private windows, blocked storage): the switch lasts for this page only.
let unsaved: boolean | undefined;
export const autoRead = {
  enabled(): boolean {
    if (unsaved !== undefined) return unsaved;
    try {
      return localStorage.getItem(AUTO_READ_KEY) === "true";
    } catch {
      return false;
    }
  },
  setEnabled(value: boolean) {
    try {
      localStorage.setItem(AUTO_READ_KEY, String(value));
      unsaved = undefined;
    } catch {
      unsaved = value;
    }
    window.dispatchEvent(new Event(changeEvent));
  },
};

export function useAutoRead() {
  return useSyncExternalStore(subscribe, autoRead.enabled, () => false);
}

/** The brief notice after a tap on the switch. */
export const autoReadNotice = (on: boolean) =>
  on ? t("autoRead.enabled") : t("autoRead.disabled");

/**
 * Whether a reply whose live stream just ended reads aloud on its own. Only a reply to a message this
 * device sent in this Main Chat while it was on screen (`own`), completed with text, while the switch is
 * on, Main Chat is in front and the app is in the foreground.
 */
export function readsOnItsOwn(input: {
  switchOn: boolean;
  mainChat: boolean;
  own: boolean;
  status: string;
  text: string;
  foreground: boolean;
}) {
  return (
    input.switchOn &&
    input.mainChat &&
    input.own &&
    input.foreground &&
    input.status === "completed" &&
    !!input.text.trim()
  );
}
