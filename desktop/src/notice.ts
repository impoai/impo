import type { DesktopAttention, DesktopNotice } from '../../contracts/desktop';

export const ATTENTION_IDLE_SECONDS = 60;

const categories = ['chat', 'tasks', 'scheduledTasks'] as const;
const identifier = (value: unknown): value is string => typeof value === 'string' && /^[0-9A-Za-z_-]{1,128}$/.test(value);
const copy = (value: unknown, maximum: number): value is string => typeof value === 'string' && value.length <= maximum;

export function desktopNotice(value: unknown): DesktopNotice {
  const v = value && typeof value === 'object' ? value as Record<string, unknown> : {};
  const category = categories.find(name => name === v.category);
  if (!identifier(v.eventId) || !identifier(v.sessionId) || !identifier(v.ownerId) || !category || !identifier(v.targetId)
    || !copy(v.title, 1024) || !v.title.trim() || !copy(v.body, 8192) || typeof v.failed !== 'boolean') throw new Error('Invalid notice');
  return { eventId: v.eventId, sessionId: v.sessionId, ownerId: v.ownerId, category, targetId: v.targetId, title: v.title, body: v.body, failed: v.failed };
}

export function noticeSession(value: unknown): string {
  if (!identifier(value)) throw new Error('Invalid session');
  return value;
}

export function desktopAttention(input: { visible: boolean; minimized: boolean; locked: boolean; idleSeconds: number }): DesktopAttention {
  const visible = input.visible && !input.minimized;
  return { visible, active: visible && !input.locked && input.idleSeconds >= 0 && input.idleSeconds < ATTENTION_IDLE_SECONDS };
}

export const sameAttention = (a: DesktopAttention, b: DesktopAttention) => a.visible === b.visible && a.active === b.active;

export class SessionNotifications<T extends { close(): void }> {
  private shown = new Map<string, { notification: T; category?: DesktopNotice['category'] }>();
  show(sessionId: string, notification: T, category?: DesktopNotice['category']): T {
    const key = sessionId.toLowerCase();
    const older = this.shown.get(key);
    this.shown.set(key, { notification, category });
    older?.notification.close();
    return notification;
  }
  forget(sessionId: string, notification: T) {
    const key = sessionId.toLowerCase();
    if (this.shown.get(key)?.notification === notification) this.shown.delete(key);
  }
  clear(sessionId: string) {
    const key = sessionId.toLowerCase();
    const notification = this.shown.get(key);
    this.shown.delete(key);
    notification?.notification.close();
  }
  clearCategory(category: unknown) {
    for (const [key, entry] of this.shown)
      if (entry.category === category && entry.category !== undefined) this.clear(key);
  }
  clearAll() {
    const shown = [...this.shown.values()];
    this.shown.clear();
    for (const { notification } of shown) notification.close();
  }
  get size() { return this.shown.size; }
}
