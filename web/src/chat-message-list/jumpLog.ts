export interface RowPositions {
  following: boolean;
  tops: ReadonlyMap<string, number>;
}
export interface JumpRecord {
  at: number;
  reason: string;
  kind: "down" | "returned";
  key: string;
  by?: number;
}

const RETURN_WINDOW_MS = 2000;
const KEPT = 50;

export class JumpLog {
  readonly records: JumpRecord[] = [];
  private keys = new Set<string>();
  private left = new Map<string, number>();

  changed(keys: readonly string[], reason: string, now: number): JumpRecord[] {
    const found: JumpRecord[] = [];
    for (const [key, at] of this.left) if (now - at > RETURN_WINDOW_MS) this.left.delete(key);
    const next = new Set(keys);
    for (const key of next)
      if (!this.keys.has(key) && this.left.delete(key)) found.push({ at: now, reason, kind: "returned", key });
    for (const key of this.keys) if (!next.has(key)) this.left.set(key, now);
    this.keys = next;
    return this.keep(found);
  }

  moved(before: RowPositions, after: RowPositions, reason: string, now: number): JumpRecord[] {
    const found: JumpRecord[] = [];
    if (before.following && after.following)
      for (const [key, top] of after.tops) {
        const old = before.tops.get(key);
        if (old !== undefined && top - old > 1) found.push({ at: now, reason, kind: "down", key, by: Math.round(top - old) });
      }
    return this.keep(found);
  }

  private keep(found: JumpRecord[]) {
    this.records.push(...found);
    if (this.records.length > KEPT) this.records.splice(0, this.records.length - KEPT);
    return found;
  }
}

export function rowPositions(scroller: HTMLElement, following: boolean): RowPositions {
  const box = scroller.getBoundingClientRect();
  const tops = new Map<string, number>();
  for (const row of scroller.querySelectorAll<HTMLElement>("[data-row-key]")) {
    const rect = row.getBoundingClientRect();
    if (rect.bottom > box.top && rect.top < box.bottom) tops.set(row.dataset.rowKey!, rect.top - box.top);
  }
  return { following, tops };
}

export function publishJumps(log: JumpLog, found: readonly JumpRecord[]) {
  for (const record of found) console.info("chat.jump", record);
  (globalThis as { impoChatJumps?: readonly JumpRecord[] }).impoChatJumps = log.records;
}
