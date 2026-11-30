export function dockBadgeCount(value: unknown): number {
  if (typeof value !== 'number' || !Number.isInteger(value) || value < 0 || value > 100_000) throw new Error('Invalid badge count');
  return value;
}
