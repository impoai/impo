export function dockBadgeCount(value: unknown): number {
  if (typeof value !== 'number' || !Number.isInteger(value) || value < 0 || value > 100_000) throw new Error('Invalid badge count');
  return value;
}

export function trayIconKind(updateReady: boolean, unread: number): 'normal' | 'update' | 'unread' {
  return updateReady ? 'update' : unread > 0 ? 'unread' : 'normal';
}
