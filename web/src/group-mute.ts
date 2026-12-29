import { useSyncExternalStore } from "react";
import type { ImpoClient } from "./api/client";
import { t } from "./i18n/runtime";
import type { SpaceUnread } from "./read-state-logic";

export interface GroupMutes {
  overrides: ReadonlyMap<string, boolean>;
  failed?: number;
}

let state: GroupMutes = { overrides: new Map() };
const listeners = new Set<() => void>();
const publish = (next: GroupMutes) => {
  state = next;
  for (const listener of listeners) listener();
};
const subscribe = (listener: () => void) => {
  listeners.add(listener);
  return () => { listeners.delete(listener); };
};
const keyOf = (owner: string) => owner.toLowerCase();

export const useGroupMutes = () => useSyncExternalStore(subscribe, () => state, () => state);

export function showGroupMuted(owner: string, muted: boolean | undefined) {
  const overrides = new Map(state.overrides);
  if (muted === undefined) overrides.delete(keyOf(owner));
  else overrides.set(keyOf(owner), muted);
  publish({ ...state, overrides });
}

export function groupMuted(space: Pick<SpaceUnread, "ownerId" | "muted"> | undefined, mutes: GroupMutes = state) {
  if (!space) return false;
  return mutes.overrides.get(keyOf(space.ownerId)) ?? space.muted === true;
}

export function withGroupMutes<T extends Pick<SpaceUnread, "ownerId" | "muted">>(spaces: readonly T[], mutes: GroupMutes): T[] {
  if (!mutes.overrides.size) return spaces as T[];
  return spaces.map((space) => {
    const muted = mutes.overrides.get(keyOf(space.ownerId));
    return muted === undefined || muted === (space.muted === true) ? space : { ...space, muted };
  });
}

export function settleGroupMutes(listed: readonly Pick<SpaceUnread, "ownerId" | "muted">[]) {
  const settled = [...state.overrides].filter(([owner, muted]) =>
    listed.some((space) => keyOf(space.ownerId) === owner && (space.muted === true) === muted));
  if (!settled.length) return;
  const overrides = new Map(state.overrides);
  for (const [owner] of settled) overrides.delete(owner);
  publish({ ...state, overrides });
}

export function dismissGroupMuteNotice() {
  if (state.failed) publish({ overrides: state.overrides });
}

export const groupMuteNotice = () => t("groupMute.failed");

export async function changeGroupMute(api: ImpoClient, owner: string, muted: boolean, saved: () => void) {
  showGroupMuted(owner, muted);
  const groupApi = api.owner?.toLowerCase() === owner.toLowerCase() ? api : api.forOwner(owner);
  try {
    await groupApi.mutate<{ muted: boolean }>("/family/mute", { muted }, "PUT", api.controller.signal);
    saved();
  } catch {
    if (api.controller.signal.aborted || state.overrides.get(keyOf(owner)) !== muted) return;
    const overrides = new Map(state.overrides);
    overrides.delete(keyOf(owner));
    publish({ overrides, failed: Date.now() });
  }
}
