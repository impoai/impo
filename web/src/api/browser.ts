import type { ImpoClient } from "./client";
import { record, type Part } from "./types";

/** An owned browser reference from `impo_browser`; never carries a viewer capability. */
export interface BrowserCard {
  browserId: string;
  title: string;
  /** The agent asked for a login to this website host; the card shows a sign-in form. */
  signIn?: { website: string };
}
export interface BrowserStatus {
  enabled: boolean;
  status: "idle" | "starting" | "ready" | "closing" | "failed";
  generation?: string;
  controllerId?: string;
  controlMode?: "human" | "agent";
  title?: string;
  submissionId?: string;
  conversationId?: string;
  expiresAt?: string;
  error?: string;
}
export interface BrowserViewer {
  url: string;
  generation: string;
  pageId?: string;
  pages?: { id: string; title: string; url: string }[];
  refreshAfterSeconds?: number;
}
export interface BrowserPreview {
  available: boolean;
  image?: string;
  url?: string;
  title?: string;
}
export type BrowserCommand =
  | { type: "navigate"; url: string }
  | { type: "text"; text: string }
  | { type: "key"; key: "Enter" | "Backspace" | "Tab" | "Escape" }
  | { type: "back" | "forward" | "reload" };
export type BrowserAction =
  | "open"
  | "heartbeat"
  | "take"
  | "resume"
  | "stop"
  | "detach"
  | "close"
  | "reset";

const uuid =
  /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

export function browserCard(value: unknown): BrowserCard | undefined {
  const v = record(value);
  if (
    v?.kind !== "browser" ||
    typeof v.browserId !== "string" ||
    !uuid.test(v.browserId) ||
    typeof v.title !== "string"
  )
    return;
  const website = record(v.signIn)?.website;
  return {
    browserId: v.browserId,
    title: v.title,
    ...(typeof website === "string" && website ? { signIn: { website } } : {}),
  };
}
/** Browser cards in tool order, deduplicated by ID with the latest title and sign-in request. */
export function browserCards(parts: Part[] | undefined): BrowserCard[] {
  const cards: BrowserCard[] = [];
  for (const part of parts ?? []) {
    if (
      part.type !== "dynamic-tool" ||
      part.toolName !== "impo_browser" ||
      part.state !== "output-available"
    )
      continue;
    const card = browserCard(part.output);
    if (!card) continue;
    const index = cards.findIndex((c) => c.browserId === card.browserId);
    if (index < 0) cards.push(card);
    else {
      // A later observe in the same reply keeps the sign-in request it follows.
      const signIn = card.signIn ?? cards[index].signIn;
      cards[index] = signIn ? { ...card, signIn } : card;
    }
  }
  return cards;
}
/** Only the provider's HTTPS Live View may be embedded. */
export function liveViewURL(value: string, allowLoopback = false) {
  try {
    const url = new URL(value);
    if (url.username || url.password) return;
    if (
      url.protocol === "https:" &&
      (url.hostname === "browserbase.com" ||
        url.hostname.endsWith(".browserbase.com"))
    )
      return url.href;
    // Local fixtures serve a synthetic viewer; production clients never enable this.
    if (
      allowLoopback &&
      url.protocol === "http:" &&
      ["127.0.0.1", "localhost"].includes(url.hostname)
    )
      return url.href;
  } catch {}
}
export const browserHumanControl = (s?: BrowserStatus) =>
  s?.status === "ready" && s.controlMode === "human";
export function hostLabel(value?: string) {
  try {
    return value ? new URL(value).host : "";
  } catch {
    return "";
  }
}
/** Adds `https://` when the user types a bare host, as the iOS sheet does. */
export const addressURL = (value: string) => {
  const trimmed = value.trim();
  return trimmed.includes("://") ? trimmed : `https://${trimmed}`;
};

export const browserApi = (api: ImpoClient) => ({
  status: (signal?: AbortSignal) => api.get<BrowserStatus>("/browser", signal),
  preview: (signal?: AbortSignal) =>
    api.get<BrowserPreview>("/browser/preview", signal),
  control: (
    action: BrowserAction,
    controllerId: string,
    clientMessageId?: string,
  ) =>
    api.mutate<BrowserStatus>(`/browser/${action}`, {
      controllerId,
      ...(clientMessageId ? { clientMessageId } : {}),
    }),
  viewer: (controllerId: string, generation: string, pageId?: string) =>
    api.mutate<BrowserViewer>("/browser/viewer", {
      controllerId,
      generation,
      ...(pageId ? { pageId } : {}),
    }),
  input: (
    controllerId: string,
    generation: string,
    pageId: string,
    command: BrowserCommand,
  ) =>
    api.mutate<{ ok: true }>("/browser/input", {
      controllerId,
      generation,
      pageId,
      command,
    }),
});
