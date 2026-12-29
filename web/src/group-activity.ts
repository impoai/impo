export type GroupActivity = ReadonlyMap<string, number>;

export function decodeActivityAt(value: unknown): string | null | undefined {
  if (value === null) return null;
  return typeof value === "string" && Number.isFinite(Date.parse(value)) ? value : undefined;
}

export function mergeGroupActivity(
  kept: GroupActivity | undefined,
  entries: readonly { ownerId: string; lastActivityAt?: string | null }[],
): GroupActivity | undefined {
  let next: Map<string, number> | undefined;
  for (const entry of entries) {
    const date = decodeActivityAt(entry.lastActivityAt);
    if (date == null) continue;
    const owner = entry.ownerId.toLowerCase();
    const time = Date.parse(date);
    const previous = (next ?? kept)?.get(owner);
    if (previous !== undefined && previous >= time) continue;
    next ??= new Map(kept);
    next.set(owner, time);
  }
  return next ?? kept;
}
