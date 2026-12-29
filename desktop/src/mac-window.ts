import type { BrowserWindowConstructorOptions, MenuItemConstructorOptions } from 'electron';
import type { DesktopAlert, DesktopAppearance, DesktopCommand, DesktopConfirm } from '../../contracts/desktop';

export const macMinimumWidth = 800;

export const macWindowOptions = (): BrowserWindowConstructorOptions => ({
  titleBarStyle: 'hidden',
  trafficLightPosition: { x: 20, y: 18 },
  vibrancy: 'sidebar',
  visualEffectState: 'followWindow',
  backgroundColor: '#00000000',
});

const record = (value: unknown) =>
  value && typeof value === 'object' && !Array.isArray(value) ? value as Record<string, unknown> : {};
const text = (value: unknown, maximum: number): value is string =>
  typeof value === 'string' && !!value.trim() && value.length <= maximum && !value.includes('\0');
const detail = (value: unknown) => {
  if (value === undefined || (typeof value === 'string' && !value.trim())) return {};
  if (!text(value, 4000)) throw new Error('Invalid dialog text');
  return { detail: value };
};

export function desktopConfirm(value: unknown): DesktopConfirm {
  const input = record(value);
  if (!text(input.title, 500) || !text(input.confirm, 100)) throw new Error('Invalid dialog text');
  return { title: input.title, confirm: input.confirm, ...detail(input.detail) };
}

export function desktopAlert(value: unknown): DesktopAlert {
  const input = record(value);
  if (!text(input.title, 500)) throw new Error('Invalid dialog text');
  return { title: input.title, ...detail(input.detail) };
}

export function desktopAppearance(value: unknown): DesktopAppearance {
  if (value === 'system' || value === 'light' || value === 'dark') return value;
  throw new Error('Invalid appearance');
}

export function spaceMenuNames(value: unknown): string[] {
  if (!Array.isArray(value) || value.length > 100 || value.some(name => !text(name, 200))) throw new Error('Invalid space list');
  return value.slice(0, 9) as string[];
}

export function spaceMenuItems(names: readonly string[], send: (command: DesktopCommand) => void): MenuItemConstructorOptions[] {
  return names.map((label, index) => ({ label, accelerator: `Command+${index + 1}`, click: () => send({ kind: 'space', index }) }));
}
