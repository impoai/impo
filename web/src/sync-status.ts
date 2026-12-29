const catchUpAfter = 5 * 60_000;
const showAfter = 600;
const minimumShown = 1_000;

export function isCatchUpSync(now: number, lastSuccessAt: number | undefined, afterOffline: boolean) {
  return afterOffline || lastSuccessAt === undefined || now - lastSuccessAt >= catchUpAfter;
}

export function catchUpNoticeTiming(now: number, startedAt?: number, shownAt?: number): { visible: boolean; delay?: number } {
  if (startedAt !== undefined) {
    const delay = startedAt + showAfter - now;
    return shownAt !== undefined || delay <= 0 ? { visible: true } : { visible: false, delay };
  }
  if (shownAt !== undefined) {
    const delay = shownAt + minimumShown - now;
    if (delay > 0) return { visible: true, delay };
  }
  return { visible: false };
}
