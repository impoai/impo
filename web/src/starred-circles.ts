import { useCallback, useMemo, useSyncExternalStore } from "react";
import { useSession } from "./session";

export const STAR_CELL = 60;
const NARROWEST_CELL = 54;
const UNDO_MS = 5000;

export interface RemovedStar { owner: string; index: number }

export function toggledStars(owners: readonly string[], owner: string): string[] {
  const id = owner.toLowerCase();
  return owners.includes(id) ? owners.filter((value) => value !== id) : [...owners, id];
}

export function restoredStars(owners: readonly string[], { owner, index }: RemovedStar): string[] {
  if (owners.includes(owner)) return [...owners];
  const next = [...owners];
  next.splice(Math.min(Math.max(0, index), next.length), 0, owner);
  return next;
}

export function starredFirst<T extends { owner?: string }>(owners: readonly string[], choices: readonly T[]): T[] {
  const starred = starredChoices(owners, choices);
  return [...starred, ...choices.filter((choice) => !starred.includes(choice))];
}

export function starredChoices<T extends { owner?: string }>(owners: readonly string[], choices: readonly T[]): T[] {
  return owners.flatMap((owner) => choices.find((choice) => choice.owner?.toLowerCase() === owner) ?? []);
}

export function starCellWidth(available: number, count: number): number {
  if (available <= 0 || count * STAR_CELL <= available) return STAR_CELL;
  const whole = Math.max(1, Math.floor(available / NARROWEST_CELL - 0.5));
  return available / (whole + 0.5);
}

const prefix = "impo.starredCircles.";
const kept = new Map<string, string[]>();
const listeners = new Set<() => void>();
let removed: (RemovedStar & { account: string }) | undefined;
let forgetting: ReturnType<typeof setTimeout> | undefined;
const changed = () => listeners.forEach((listener) => listener());

function read(account: string): string[] {
  const known = kept.get(account);
  if (known) return known;
  let owners: string[] = [];
  try {
    const saved: unknown = JSON.parse(localStorage.getItem(prefix + account) ?? "[]");
    if (Array.isArray(saved)) owners = saved.filter((value) => typeof value === "string");
  } catch {}
  kept.set(account, owners);
  return owners;
}

function save(account: string, owners: string[]) {
  kept.set(account, owners);
  try { localStorage.setItem(prefix + account, JSON.stringify(owners)); } catch {}
  changed();
}

function fromOtherWindow({ key }: StorageEvent) {
  if (key !== null && !key.startsWith(prefix)) return;
  kept.clear();
  changed();
}

function subscribe(listener: () => void) {
  if (!listeners.size) window.addEventListener("storage", fromOtherWindow);
  listeners.add(listener);
  return () => {
    listeners.delete(listener);
    if (!listeners.size) window.removeEventListener("storage", fromOtherWindow);
  };
}

function toggle(account: string, owner: string) {
  const before = read(account);
  const index = before.indexOf(owner.toLowerCase());
  clearTimeout(forgetting);
  removed = index < 0 ? undefined : { account, owner: owner.toLowerCase(), index };
  if (removed) forgetting = setTimeout(() => { removed = undefined; changed(); }, UNDO_MS);
  save(account, toggledStars(before, owner));
}

function putBack() {
  if (!removed) return;
  const star = removed;
  clearTimeout(forgetting);
  removed = undefined;
  save(star.account, restoredStars(read(star.account), star));
}

export function useStarredCircles() {
  const { account } = useSession().api;
  const owners = useSyncExternalStore(subscribe, () => read(account), () => read(account));
  const last = useSyncExternalStore(subscribe, () => removed, () => removed);
  const toggleStar = useCallback((owner: string) => toggle(account, owner), [account]);
  return useMemo(() => ({
    owners,
    removed: last?.account === account ? last : undefined,
    isStarred: (owner: string) => owners.includes(owner.toLowerCase()),
    toggle: toggleStar,
    undo: putBack,
  }), [owners, last, account, toggleStar]);
}
