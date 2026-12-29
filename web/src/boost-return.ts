import type { OwnerContext } from "./family";

export interface BoostReturn {
  account: string;
  group: string;
  at: number;
}

const key = "impo:boost-return";
export const boostReturnLasts = 30 * 60_000;

type Store = Pick<Storage, "getItem" | "setItem" | "removeItem">;
function tabStore(): Store | undefined {
  try {
    return window.sessionStorage;
  } catch {
    return undefined;
  }
}

export function keepBoostReturn({ account, group, at }: BoostReturn, store = tabStore()) {
  try { store?.setItem(key, JSON.stringify({ account, group, at })); } catch {}
}

export function takeBoostReturn(search: string, store = tabStore()): BoostReturn | undefined {
  try {
    const text = store?.getItem(key);
    if (!text) return undefined;
    store?.removeItem(key);
    if (new URLSearchParams(search).get("billing") !== "success") return undefined;
    const { account, group, at } = JSON.parse(text) as Partial<BoostReturn>;
    return typeof account === "string" && account && typeof group === "string" && group && typeof at === "number"
      ? { account, group, at } : undefined;
  } catch {
    return undefined;
  }
}

export function boostReturnGroup(
  kept: BoostReturn | undefined,
  { account, contexts, now }: { account: string; contexts: OwnerContext[]; now: number },
): string | undefined {
  if (!kept || kept.account !== account || now < kept.at || now - kept.at > boostReturnLasts) return undefined;
  const group = kept.group.toLowerCase();
  return contexts.find((context) => context.kind === "family" && context.ownerId.toLowerCase() === group)?.ownerId;
}

let waiting: BoostReturn | undefined;
export const boostReturn = {
  start: (search: string) => { waiting = takeBoostReturn(search); },
  waiting: () => waiting,
  forget: () => {
    waiting = undefined;
    try { tabStore()?.removeItem(key); } catch {}
  },
};
