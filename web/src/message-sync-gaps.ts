import type { SyncGap } from "./api/message-sync-types";

export const gapKey = (gap: SyncGap) => `gap:${gap.afterSequence}:${gap.beforeSequence}`;

export function interleaveGaps<Row>(
  rows: readonly Row[],
  gaps: readonly SyncGap[],
  position: (row: Row) => number | undefined,
  marker: (gap: SyncGap) => Row,
): Row[] {
  const result: Row[] = [];
  let next = 0;
  for (const row of rows) {
    const sequence = position(row);
    while (next < gaps.length && (sequence === undefined || gaps[next].beforeSequence <= sequence))
      result.push(marker(gaps[next++]));
    result.push(row);
  }
  while (next < gaps.length) result.push(marker(gaps[next++]));
  return result;
}

export function gapNearWindow(
  gaps: readonly SyncGap[],
  oldestVisible: number | undefined,
  olderLocal: boolean,
) {
  let nearest: SyncGap | undefined;
  for (const gap of gaps) {
    if (oldestVisible !== undefined && gap.beforeSequence > oldestVisible) break;
    nearest = gap;
  }
  if (olderLocal && nearest?.beforeSequence !== oldestVisible) return;
  return nearest;
}
