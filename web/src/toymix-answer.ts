import type { ImpoClient } from "./api/client";
import { record } from "./api/types";
import { toymixId } from "./toymix-shares";

export interface ToymixCard {
  game: string;
  title: string;
  cover?: string;
  here: boolean;
  url: string;
}

const invalid = () => new Error("Invalid Toymix answer");
const seconds = (value: unknown, limit: number) => typeof value === "number" && Number.isSafeInteger(value) && value >= 0 && value <= limit;

export function toymixAnswer(payload: unknown, id: string) {
  const answer = record(payload);
  const cache = record(answer?.cache);
  if (answer?.version !== 1 || answer.id !== id || !seconds(cache?.fresh, 86_400) || !seconds(cache?.keep, 2_592_000)) throw invalid();
  const fresh = cache!.fresh as number, keep = cache!.keep as number;
  if (answer.status === "unavailable") return { fresh, keep: 0 };
  const card = record(answer.card), open = record(answer.open);
  const title = card?.title, icon = card?.icon, url = open?.url;
  if (answer.status !== "available" || typeof title !== "string" || !title.trim() || [...title].length > 60 || /\p{Cc}/u.test(title) ||
      typeof url !== "string" || (url !== "https://toymix.app/play/" + id && url !== "https://toymix.app/agents/" + id)) throw invalid();
  const cover = typeof icon === "string" && icon.length <= 88_000 && /^iVBORw0KGgo[A-Za-z0-9+/]+={0,2}$/.test(icon)
    ? "data:image/png;base64," + icon : undefined;
  const here = open?.app === "impo" && !id.startsWith("u-") && id !== "five" && id !== "sketch";
  return { fresh, keep, card: { game: id, title, cover, here, url }, open };
}

export async function resolveToymix(api: ImpoClient, id: string, signal?: AbortSignal) {
  if (!toymixId(id)) throw invalid();
  return toymixAnswer(await api.mutate("/mini-games/resolve", { version: 1, id }, "POST", signal), id);
}
