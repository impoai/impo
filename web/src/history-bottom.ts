export const KEEP_BOTTOM_TOLERANCE = 2;

export interface HistorySizes {
  viewport: number;
  footer: number;
}

export function keepsBottom(
  scroll: { scrollHeight: number; scrollTop: number },
  before: HistorySizes,
  now: HistorySizes,
): boolean {
  const footerGrowth = Math.max(now.footer - before.footer, 0);
  if (!footerGrowth && now.viewport >= before.viewport) return false;
  const distanceBefore =
    scroll.scrollHeight - footerGrowth - before.viewport - scroll.scrollTop;
  return distanceBefore <= KEEP_BOTTOM_TOLERANCE;
}
