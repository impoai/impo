// Squirrel.Mac downloads the newer signed archive in the background; the user chooses when to restart.
// Squirrel rejects an archive whose code signature does not match this app's designated requirement.
import { app, autoUpdater } from 'electron';
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import type { DesktopUpdate } from '../../contracts/desktop';

const CHECK_INTERVAL = 6 * 60 * 60 * 1000;
let update: DesktopUpdate = { status: 'unavailable' };
let changed = () => {};

export const updateState = (): DesktopUpdate => ({ ...update });
function set(next: DesktopUpdate) { update = next; changed(); }

/** CFBundleVersion is the monotonic release build; the feed compares builds, not version names. */
export function bundleBuild(plist: string) {
  const build = /<key>CFBundleVersion<\/key>\s*<string>([1-9][0-9]{0,8})<\/string>/.exec(plist)?.[1];
  return build ? Number(build) : undefined;
}

export function startUpdates(onChange: () => void) {
  if (!app.isPackaged || process.platform !== 'darwin') return;
  const build = bundleBuild(readFileSync(join(process.resourcesPath, '..', 'Info.plist'), 'utf8'));
  if (!build) return;
  changed = onChange;
  autoUpdater.setFeedURL({ url: `https://impo.ai/mac/update?build=${build}` });
  autoUpdater.on('checking-for-update', () => { if (update.status !== 'ready') set({ status: 'checking' }); });
  autoUpdater.on('update-available', () => set({ status: 'downloading' }));
  autoUpdater.on('update-not-available', () => set({ status: 'idle' }));
  autoUpdater.on('update-downloaded', (_event, _notes, name) => set({ status: 'ready', version: name || undefined }));
  // A failed check stays quiet in the interface; the next scheduled check tries again.
  autoUpdater.on('error', error => { console.error('Update check failed:', error.message); if (update.status !== 'ready') set({ status: 'error' }); });
  const check = () => { if (!['ready', 'checking', 'downloading'].includes(update.status)) autoUpdater.checkForUpdates(); };
  set({ status: 'idle' });
  setTimeout(check, 10_000);
  setInterval(check, CHECK_INTERVAL);
}

/** Restarts into the downloaded version. The caller must allow windows to close first. */
export function installUpdate() {
  if (update.status !== 'ready') throw new Error('No downloaded update is ready');
  set({ ...update, status: 'installing' });
  autoUpdater.quitAndInstall();
}
