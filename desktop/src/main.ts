import { copyChatImage, shareChatImage } from "./chat-images";
import { desktopNetworkMeter } from "./network-debug";
// Window, tray and permission lifecycle adapted from nanoMuse (see NOTICE).
// The agent runs on Rebyte. This process only executes claimed Impo device functions.
import { app, BrowserWindow, safeStorage, clipboard, nativeTheme, dialog, globalShortcut, ipcMain, Menu, nativeImage, Notification, powerMonitor, screen, session, shell, ShareMenu, Tray, systemPreferences, type MenuItemConstructorOptions } from 'electron';
import { randomUUID } from 'node:crypto';
import { existsSync, readFileSync, rmSync } from 'node:fs';
import { readFile, realpath } from 'node:fs/promises';
import { join, resolve, extname, relative, isAbsolute } from 'node:path';
import { freemem, totalmem } from 'node:os';
import type { DesktopCommand, DesktopDebugMetrics, DesktopMicrophoneStatus, DesktopPreferences, DesktopState, DesktopToolName } from '../../contracts/desktop';
import { desktopAlert, desktopAppearance, desktopConfirm, macMinimumWidth, macWindowOptions, spaceMenuItems, spaceMenuNames } from './mac-window';
import { localizedMenu } from './menu-language';
import { DrivePreview } from './drive-preview';
import { applyDesktopLanguage, desktopLanguage, t } from './language';
import { languageChoice, resolveInterfaceLanguage } from '../../web/src/i18n/languages';
import { DesktopApi } from './api';
import { readJSON, saveJSON, Receipts, storageKey } from './storage';
import { DeviceRunner, type ExecutionContext } from './runner';
import { ChangeStream } from './events';
import { readLocal, scopedPath, writeLocal, runCommand } from './files';
import { Operator, type OperatorAction, type Screenshot } from './native/operator';
import { MacHelper, defaultHelperPath } from './native/mac-helper';
import * as permissions from './native/mac-permissions';
import { createClerkBridge } from '@clerk/electron';
import { authStorage } from './auth-storage';
import { bundleBuild, checkForUpdates, installUpdate, startUpdates, updateState } from './updater';
import { RewindAccount } from './rewind';
import { DeviceRecorder } from './device-recorder';
import { DeviceLibrary } from './device-library';
import { rendererPermissionAllowed } from './media-permissions';
import { installWindowRecovery } from './window-recovery';
import { restoreWindowBounds } from './window-state';
import { dockBadgeCount, trayIconKind } from './badge';
import { SessionNotifications, desktopAttention, desktopNotice, noticeSession, sameAttention } from './notice';
import { reportWindowHangs, setErrorReportingAccount, startErrorReporting } from './sentry';
const background = process.env.IMPO_DESKTOP_BACKGROUND === '1';
import { ComputerUseLifecycle, PermissionSettingsVisit } from './computer-use-lifecycle';

const defaults = (): DesktopPreferences => ({ paused: true, files: false, shell: false, screen: false, input: false, open: false, roots: [] });
const development = !app.isPackaged && !!process.env.IMPO_DESKTOP_DEV_URL;
const startURL = development ? new URL(process.env.IMPO_DESKTOP_DEV_URL!) : new URL('https://impo.ai/app/');
if (development && (startURL.protocol !== 'http:' || !['localhost', '127.0.0.1'].includes(startURL.hostname) || !startURL.pathname.startsWith('/app'))) throw new Error('Desktop development must use a loopback /app URL');
const apiOrigin = development ? (process.env.IMPO_DESKTOP_API_ORIGIN || startURL.origin) : 'https://impo.ai';
if (development && (new URL(apiOrigin).protocol !== 'http:' || !['localhost', '127.0.0.1'].includes(new URL(apiOrigin).hostname))) throw new Error('Development API must use loopback');
app.setName('Impo');
startErrorReporting();
if (development) app.setPath('userData', join(app.getPath('appData'), 'Impo Development'));
let window: BrowserWindow;
const drivePreview = new DrivePreview(app.getPath('temp'), () => window);
let tray: Tray;
let refreshNativeLanguage = () => {};
let rebuildMenu = () => {};
let spaceMenu: string[] = [];
const mac = process.platform === 'darwin';
const languagePath = () => join(app.getPath('userData'), 'language.json');
async function syncSystemLanguage() {
  const state = desktopLanguage();
  const preferred = app.getPreferredSystemLanguages();
  if (resolveInterfaceLanguage(state.choice, preferred) === state.language) return;
  const next = await applyDesktopLanguage(state.choice, preferred);
  refreshNativeLanguage();
  if (trustedURL(window.webContents.getURL())) window.webContents.send('impo:language', next);
}
/** Full-color brand mark; the update variant adds a badge beside it (scripts/icons.swift). */
const trayIcons = {} as Record<'normal' | 'update' | 'unread', Electron.NativeImage>;
let unreadCount = 0;
let quitting = false;
let screenLocked = false, attention = { visible: false, active: false };
const sessionNotifications = new SessionNotifications<Notification>();
let prefs = defaults();
let account = '', token = '', heartbeat = 0, generation = 0;
let controller = new AbortController(), runner: DeviceRunner | undefined;
let activity: (() => string) = () => t("desktop.main.signConnectThisComputer"), error: string | undefined;
let helper: MacHelper | undefined, operator: Operator, rewind: DeviceRecorder;
let rewindAccount: RewindAccount | undefined;
let rewindAccountTransition = 0;
let rewindStoppedForQuit = false;
let computerUse: ComputerUseLifecycle | undefined;
let computerUseAppPath: string | undefined;
let computerUseDragIcon: Electron.NativeImage | undefined;
let permissionVisit: PermissionSettingsVisit | undefined;
let controlUntil = 0;
let captures = new Map<string, { shot: Screenshot; at: number; geometry: string }>();
let installationId: string;
const userPath = () => join(app.getPath('userData'), 'accounts', storageKey(account), 'preferences.json');
const api = () => new DesktopApi(apiOrigin, () => token);
const localPermissions = () => {
  if (process.platform !== 'darwin') return { screen: 'available', accessibility: 'available' };
  if (!helper) return { screen: 'not determined', accessibility: 'not determined' };
  return { screen: permissions.status('screen') || 'not determined', accessibility: permissions.status('accessibility') || 'not determined' };
};
function allowedTools() {
  if (prefs.paused || !account || Date.now() - heartbeat > 90000 || computerUse?.recovering()) return [];
  const p = localPermissions();
  return [
    prefs.files && prefs.roots.length && 'impo_desktop_files',
    prefs.shell && prefs.roots.length && 'impo_desktop_shell',
    prefs.screen && ['available', 'authorized', 'granted'].includes(p.screen) && 'impo_desktop_screen',
    prefs.input && Date.now() < controlUntil && prefs.screen && ['available', 'authorized', 'granted'].includes(p.screen) && ['available', 'authorized', 'granted'].includes(p.accessibility) && 'impo_desktop_input',
    prefs.open && 'impo_desktop_open',
  ].filter((name): name is string => typeof name === 'string');
}
function state(): DesktopState {
  return { connected: !!account && !!runner?.deviceId && Date.now() - heartbeat <= 90000, registeredDeviceId: runner?.deviceId, deviceId: !prefs.paused && allowedTools().length ? runner?.deviceId : undefined, preferences: { ...prefs, roots: [...prefs.roots] }, permissions: localPermissions(), activity: activity(), error,
    ...(process.platform === 'darwin' ? { helper: computerUse?.state() ?? { name: 'Impo Computer Use', status: 'error' as const, error: t("desktop.main.bundledComputerSupportComponentMissing") } } : {}) };
}
function appInfo() {
  let build: number | undefined;
  if (app.isPackaged && process.platform === 'darwin') {
    try { build = bundleBuild(readFileSync(join(process.resourcesPath, '..', 'Info.plist'), 'utf8')); } catch { /* Version remains available if the bundle metadata cannot be read. */ }
  }
  return { version: app.getVersion(), ...(build ? { build } : {}) };
}
/** Debug mode's memory readout; Electron reports working sets in kilobytes. */
function debugMetrics(): DesktopDebugMetrics {
  const metrics = app.getAppMetrics();
  const largest = metrics.reduce((a, b) => (b.memory.workingSetSize > a.memory.workingSetSize ? b : a), metrics[0]);
  return {
    appBytes: metrics.reduce((sum, metric) => sum + metric.memory.workingSetSize, 0) * 1024,
    processes: metrics.length,
    largestBytes: (largest?.memory.workingSetSize ?? 0) * 1024,
    largestType: largest?.type ?? '',
    systemFreeBytes: freemem(),
    systemTotalBytes: totalmem(),
  };
}
/** Runs the device runner when it has something to do; its error stays shown until the next attempt. */
function drive() {
  if (!account || !runner?.due()) return;
  const epoch = generation;
  void runner.tick(controller.signal).then(() => { if (epoch === generation) error = undefined; }).catch(e => { if (epoch === generation) error = String(e.message || e); });
}
/**
 * This process's own change stream (events.ts, contracts/sync.md), open while the account allows a
 * device tool: a `deviceInvocations` notice for this device, or a connection's first event, wakes the runner.
 */
let changes: ChangeStream | undefined, changesAccount = '';
function syncChanges() {
  const wanted = !!account && allowedTools().length > 0;
  if (changes && (!wanted || changesAccount !== account)) { changes.close(); changes = undefined; }
  if (!wanted || changes) return;
  changesAccount = account;
  changes = new ChangeStream({ origin: apiOrigin, token: () => token, deviceId: () => runner?.deviceId, wake: () => { runner?.wake(); drive(); } });
}
function resetExecution() {
  generation++; controller.abort(); controller = new AbortController(); captures.clear(); runner?.invalidate();
}
function pause() {
  prefs.paused = true; prefs.input = false; controlUntil = 0; resetExecution();
  if (account) saveJSON(userPath(), prefs);
  activity = () => t("desktop.main.computerAccessPaused"); updateTray();
}
function openSettings() {
  if (!window || window.isDestroyed()) return;
  window.show(); window.focus();
  if (trustedURL(window.webContents.getURL())) window.webContents.send('impo:open-settings');
}
function sendCommand(command: DesktopCommand) {
  if (!window || window.isDestroyed()) return;
  window.show(); window.focus();
  if (trustedURL(window.webContents.getURL())) window.webContents.send('impo:command', command);
}
function navigateHistory(direction: 'back' | 'forward') {
  if (!window || window.isDestroyed()) return;
  const history = window.webContents.navigationHistory;
  if (direction === 'back' && history.canGoBack()) history.goBack();
  if (direction === 'forward' && history.canGoForward()) history.goForward();
}
function updateTray() {
  if (!tray) return;
  const ready = updateState().status === 'ready';
  // The icon, this menu and the sidebar button change together when an update is ready.
  tray.setImage(trayIcons[trayIconKind(ready, unreadCount)]);
  tray.setToolTip(ready ? t("desktop.main.impoUpdateReadyRestartUpdate") : prefs.paused ? t("desktop.main.impoComputerAccessPaused") : t("desktop.main.impoActivity", { activity: activity() }));
  tray.setContextMenu(Menu.buildFromTemplate([
    { label: t("desktop.main.openImpo"), click: () => { window.show(); window.focus(); } },
    { label: prefs.paused ? t("desktop.main.computerAccessPaused") : t("desktop.main.stopComputerAccess"), enabled: !prefs.paused, click: pause },
    { label: t("desktop.main.settings"), click: openSettings },
    ...(updateState().status === 'ready' ? [{ label: t("desktop.main.restartUpdate"), click: restartToUpdate }] : []),
    { type: 'separator' }, { label: t("desktop.main.quitImpo"), click: () => app.quit() },
  ]));
}
function restartToUpdate() {
  // Squirrel closes every window before quitting; hidden-to-tray must not cancel that.
  quitting = true;
  permissionVisit?.clear();
  computerUse?.cancelPending();
  try { installUpdate(); } catch (e) { quitting = false; throw e; }
}
async function approve(message: string, detail: string, signal?: AbortSignal) {
  const epoch = generation;
  const result = await dialog.showMessageBox(window, { type: 'question', title: t("desktop.main.impoComputerAccess"), message, detail, buttons: [t("settings.cancel"), t("desktop.main.allow")], defaultId: 0, cancelId: 0, noLink: true, ...(signal ? { signal } : {}) });
  if (epoch !== generation || signal?.aborted || result.response !== 1) throw new Error(t("desktop.main.computerAccessWasNotApproved"));
}
async function execute(name: DesktopToolName, input: Record<string, unknown>, context: ExecutionContext) {
  const { signal, beforeEffect } = context;
  if (name === 'impo_desktop_files') {
    if (input.action === 'write') {
      await scopedPath(String(input.path), prefs.roots, true);
      await approve(t("desktop.main.createThisFile"), `${input.path}\n\n${input.content}`, signal);
      await beforeEffect();
      return writeLocal(String(input.path), String(input.content), prefs.roots, app.getPath('userData'));
    }
    await beforeEffect(); return readLocal(input, prefs.roots, app.getPath('userData'));
  }
  if (name === 'impo_desktop_shell') {
    const cwd = await scopedPath(String(input.cwd), prefs.roots);
    await approve(t("desktop.main.runThisCommand"), t("desktop.main.folderCwdCommandThisCommand", { cwd, command: String(input.command) }), signal);
    await beforeEffect(); return runCommand(String(input.command), cwd, prefs.roots, signal);
  }
  if (name === 'impo_desktop_open') {
    await approve(t("desktop.main.openThisLinkYourBrowser"), String(input.url), signal);
    await beforeEffect(); await shell.openExternal(String(input.url)); return { opened: true };
  }
  if (name === 'impo_desktop_screen') {
    await beforeEffect();
    const shot = await operator.screenshot({ format: 'png', max_pixels: 1500000 });
    signal.throwIfAborted();
    const captureId = randomUUID();
    captures.clear(); captures.set(captureId, { shot, at: Date.now(), geometry: JSON.stringify(operator.screenSpace()) });
    const file = await api().uploadScreen(Buffer.from(shot.base64, 'base64'), signal, context.ownerId);
    return { kind: 'desktop_capture', captureId, ...file, width: shot.width, height: shot.height, expiresAt: new Date(captures.get(captureId)!.at + 60000).toISOString() };
  }
  const capture = captures.get(String(input.captureId));
  if (!capture || Date.now() - capture.at > 60000 || capture.geometry !== JSON.stringify(operator.screenSpace())) throw new Error(t("desktop.main.captureFreshScreenshotBeforeUsing"));
  const action: OperatorAction = { ...input, action: String(input.action) };
  const space = operator.screenSpace();
  for (const [x, y] of [['x', 'y'], ['x2', 'y2']] as const) if (x in input) {
    if (Number(input[x]) < 0 || Number(input[x]) >= capture.shot.width || Number(input[y]) < 0 || Number(input[y]) >= capture.shot.height) throw new Error(t("desktop.main.coordinatesAreOutsideScreenshot"));
    action[x] = space.originX + Number(input[x]) * space.width / capture.shot.width;
    action[y] = space.originY + Number(input[y]) * space.height / capture.shot.height;
  }
  await beforeEffect(); captures.clear();
  return operator.execute(action);
}
const rewindBinding = () => join(app.getPath('userData'), 'rewind-login.json');
function clearRewindBinding() {
  try { rmSync(rewindBinding(), { force: true }); }
  catch { console.warn('Could not clear offline Rewind access'); }
}
function keepRewindBinding(login: RewindAccount) {
  clearRewindBinding();
  if (!mac || !login.binding) return;
  try {
    if (safeStorage.isEncryptionAvailable())
      saveJSON(rewindBinding(), { proof: safeStorage.encryptString(login.binding).toString('base64') });
  } catch { clearRewindBinding(); }
}
function restoreRewind(input: { account: string; sessionId: string }) {
  if (!mac || !helper || quitting || !input || typeof input.account !== 'string' || typeof input.sessionId !== 'string'
    || !/^[\w-]{1,128}$/.test(input.account) || !/^[\w-]{1,128}$/.test(input.sessionId)) return false;
  const local = new RewindAccount(apiOrigin, input.account, '', undefined, input.sessionId);
  if (rewindAccount) return !rewindAccount.signal.aborted && local.binding === rewindAccount.binding;
  if (account) return false;
  try {
    const saved = readJSON<{ proof: string }>(rewindBinding());
    if (!saved || !safeStorage.isEncryptionAvailable() ||
      safeStorage.decryptString(Buffer.from(saved.proof, 'base64')) !== local.binding) return false;
  } catch { return false; }
  rewindAccount = local;
  rewind.resume();
  return true;
}
async function connect(value: { account: string; token: string }) {
  if (!value || typeof value.account !== 'string' || !value.account || value.account.length > 256 || typeof value.token !== 'string' || value.token.length > 16384) throw new Error(t("desktop.main.invalidDesktopSession"));
  const subject = development && value.token === `instant-dev-${value.account}` ? value.account : (() => { try { return JSON.parse(Buffer.from(value.token.split('.')[1], 'base64url').toString()).sub; } catch { return undefined; } })();
  if (subject !== value.account) throw new Error(t("desktop.main.desktopAccountDoesNotMatch"));
  if (account === value.account && rewindAccount?.acceptsRefresh(value.token)) { token = value.token; rewindAccount.refresh(value.token); heartbeat = Date.now(); return; }
  const epoch = generation, transition = ++rewindAccountTransition;
  // Server verification happens before this credential may create a device registration.
  const profile = await new DesktopApi(apiOrigin, () => value.token).request<{ accountId?: string }>('/profile');
  if (epoch !== generation || transition !== rewindAccountTransition) return;
  const local = rewindAccount?.offline && rewindAccount.acceptsRefresh(value.token) ? rewindAccount : undefined;
  if (local) local.refresh(value.token);
  else {
    rewind.suspendDelivery();
    await rewind.stop('manual').catch(() => undefined);
    if (epoch !== generation || transition !== rewindAccountTransition) return;
    rewindAccount?.dispose();
    await rewind.abandon();
    if (epoch !== generation || transition !== rewindAccountTransition) return;
    rewindAccount = new RewindAccount(apiOrigin, value.account, value.token);
  }
  keepRewindBinding(rewindAccount!);
  setErrorReportingAccount(profile.accountId);
  permissionVisit?.clear();
  computerUse?.cancelPending();
  resetExecution(); account = value.account; token = value.token; heartbeat = Date.now();
  const stored = readJSON<DesktopPreferences>(userPath());
  prefs = { ...defaults(), ...stored, paused: true, input: false };
  if (!Array.isArray(prefs.roots) || prefs.roots.some(p => typeof p !== 'string')) throw new Error(t("desktop.main.invalidSavedFolderConfiguration"));
  runner = new DeviceRunner(api(), installationId, new Receipts(join(app.getPath('userData'), 'receipts', storageKey(`${apiOrigin}\n${account}`))), allowedTools, execute, message => { activity = message; updateTray(); });
  activity = () => t("desktop.main.computerAccessPaused"); error = undefined; updateTray();
  if (local) rewind.online();
  else rewind.resume();
}
async function disconnect(expected: string) {
  if (!expected || (expected !== account && expected !== rewindAccount?.owner.account)) return;
  clearRewindBinding();
  sessionNotifications.clearAll();
  permissionVisit?.clear();
  computerUse?.cancelPending();
  const oldToken = token, transition = ++rewindAccountTransition;
  rewind.suspendDelivery();
  await rewind.stop('manual').catch(() => undefined);
  if (transition !== rewindAccountTransition) return;
  rewindAccount?.dispose(); rewindAccount = undefined;
  await rewind.abandon();
  if (transition !== rewindAccountTransition) return;
  pause(); account = ''; token = ''; runner = undefined; prefs = defaults(); syncChanges();
  setErrorReportingAccount(undefined);
  app.setBadgeCount(0); unreadCount = 0;
  activity = () => t("desktop.main.signConnectThisComputer"); updateTray();
  // Best effort remote revocation. Local execution stops before this request starts.
  if (oldToken) await new DesktopApi(apiOrigin, () => oldToken).request('/devices/register', { installationId, tools: [] }).catch(() => undefined);
}
function trustedURL(value: string) {
  try { const url = new URL(value); return url.origin === startURL.origin && (url.pathname === '/app' || url.pathname.startsWith('/app/')); } catch { return false; }
}
function readAttention() {
  return desktopAttention({ visible: !window.isDestroyed() && window.isVisible(), minimized: !window.isDestroyed() && window.isMinimized(), locked: screenLocked, idleSeconds: powerMonitor.getSystemIdleTime() });
}
function syncAttention() {
  const next = readAttention();
  if (sameAttention(attention, next)) return;
  attention = next;
  if (trustedURL(window.webContents.getURL())) window.webContents.send('impo:attention', attention);
}
function registerIPC() {
  const ownedFrame = (event: Electron.IpcMainEvent | Electron.IpcMainInvokeEvent) =>
    event.sender === window.webContents && event.senderFrame === window.webContents.mainFrame && trustedURL(event.senderFrame.url);
  const handle = (channel: string, action: (value: any) => unknown) => ipcMain.handle(`impo:${channel}`, (event, value) => {
    if (!ownedFrame(event)) throw new Error('Untrusted desktop frame');
    return action(value);
  });
  const requireComputerUseBundle = () => {
    if (!account) throw new Error(t("desktop.main.signFirst"));
    if (process.platform !== 'darwin' || !computerUseAppPath || !existsSync(computerUseAppPath))
      throw new Error(t("desktop.main.impoComputerUseMissingReinstall"));
    return computerUseAppPath;
  };
  handle('reveal-computer-use', () => { shell.showItemInFolder(requireComputerUseBundle()); });
  // Native dragging starts directly from a renderer drag gesture. Renderer input
  // cannot choose another file, destination, icon or permission identity.
  ipcMain.on('impo:drag-computer-use', event => {
    if (!ownedFrame(event)) return;
    try {
      const file = requireComputerUseBundle();
      if (!computerUseDragIcon || computerUseDragIcon.isEmpty()) throw new Error(t("desktop.main.applicationIconUnavailable"));
      event.sender.startDrag({ file, icon: computerUseDragIcon });
    } catch {
      event.sender.send('impo:computer-use-drag-error', t("desktop.main.couldNotStartDraggingChoose"));
    }
  });
  if (process.platform === 'darwin') {
    handle('drive-preview', input => drivePreview.show(input));
    handle('drive-preview-close', () => drivePreview.close());
  }
  handle('connect', connect); handle('disconnect', input => { drivePreview.close(); return disconnect(input); }); handle('state', state); handle('stop', pause);
  handle('update', updateState); handle('install-update', restartToUpdate);
  if (process.platform === 'darwin') handle('check-for-updates', checkForUpdates);
  handle('app-info', appInfo);
  handle('copy-chat-image', copyChatImage);
  handle('share-group-invite', (text: unknown) => {
    if (process.platform !== 'darwin' || typeof text !== 'string' || text.length > 2048 ||
        !/\nhttps:\/\/impo\.ai\/join\/[A-HJKMNP-Z2-9]{4}-[A-HJKMNP-Z2-9]{4}\n/.test(text)) {
      throw new Error(t("desktop.main.invalidBrowserLink"));
    }
    new ShareMenu({ texts: [text] }).popup({ window });
  });
  handle('share-chat-image', value => shareChatImage(window, value));
  handle('rewind-restore', restoreRewind);
  const erasure = (input: { account: string; challengeId: string; ownerId?: string }) => {
    if (!input || input.ownerId !== undefined || typeof input.account !== 'string' || typeof input.challengeId !== 'string'
      || !/^[\w-]{1,256}$/.test(input.account) || !/^[\w-]{1,256}$/.test(input.challengeId))
      throw new Error(t('desktop.main.invalidDesktopSession'));
    const key = storageKey(JSON.stringify([apiOrigin, input.account, input.challengeId]));
    return join(app.getPath('userData'), 'rewind-erasures', key);
  };
  handle('erase-deleted-account-rewinds', async input => {
    const marker = erasure(input);
    const login = rewindAccount;
    if (login && login.owner.account !== input.account) throw new Error(t('desktop.rewind.rewindAccountChanged'));
    try {
      if (!existsSync(marker)) return;
      if (login) {
        login.dispose();
        await rewind.erase(login);
      } else {
        DeviceLibrary.erase(join(app.getPath('userData'), 'rewind'), { origin: new URL(apiOrigin).origin, account: input.account });
      }
      clearRewindBinding();
      rmSync(marker, { force: true });
    } catch { throw new Error(t('desktop.rewindStore.rewindFilesThisMacAre')); }
  });
  handle('read-language', desktopLanguage);
  handle('set-language', async (value: unknown) => {
    const choice = languageChoice(value);
    saveJSON(languagePath(), { choice });
    const state = await applyDesktopLanguage(choice, app.getPreferredSystemLanguages());
    refreshNativeLanguage();
    return state;
  });
  if (mac) {
    handle('full-screen', () => window.isFullScreen());
    handle('set-appearance', (value: unknown) => { nativeTheme.themeSource = desktopAppearance(value); });
    handle('confirm', async (value: unknown) => {
      const input = desktopConfirm(value);
      const result = await dialog.showMessageBox(window, { type: 'warning', message: input.title, ...(input.detail ? { detail: input.detail } : {}), buttons: [input.confirm, t("settings.cancel")], defaultId: 0, cancelId: 1, noLink: true });
      return result.response === 0;
    });
    handle('alert', async (value: unknown) => {
      const input = desktopAlert(value);
      await dialog.showMessageBox(window, { type: 'warning', message: input.title, ...(input.detail ? { detail: input.detail } : {}), buttons: [t("desktopRewind.ok")], defaultId: 0, noLink: true });
    });
    handle('set-space-menu', (value: unknown) => {
      const names = spaceMenuNames(value);
      if (JSON.stringify(names) === JSON.stringify(spaceMenu)) return;
      spaceMenu = names; rebuildMenu();
    });
  }
  handle('debug-metrics', debugMetrics);
  handle('network-debug', (enabled: unknown) => { desktopNetworkMeter.enable(enabled === true); });
  handle('network-reset', (at: unknown) => {
    if (desktopNetworkMeter.enabled && typeof at === 'number' && Number.isSafeInteger(at)) desktopNetworkMeter.reset(at);
  });
  handle('network-snapshot', () => desktopNetworkMeter.snapshot());
  handle('set-badge', (value: unknown) => {
    const count = dockBadgeCount(value);
    app.setBadgeCount(count);
    if ((count > 0) !== (unreadCount > 0)) { unreadCount = count; updateTray(); } else unreadCount = count;
  });
  handle('attention', () => (attention = readAttention()));
  handle('show-notice', (value: unknown) => {
    const notice = desktopNotice(value);
    if (!Notification.isSupported() || BrowserWindow.getAllWindows().some(candidate => candidate.isFocused())) return;
    const notification = sessionNotifications.show(notice.sessionId, new Notification({ title: notice.title, body: notice.body }), notice.category);
    notification.on('close', () => sessionNotifications.forget(notice.sessionId, notification));
    notification.on('click', () => {
      sessionNotifications.forget(notice.sessionId, notification);
      window.show(); window.focus();
      if (trustedURL(window.webContents.getURL())) window.webContents.send('impo:open-notice', notice);
    });
    notification.show();
  });
  handle('clear-notice', (value: unknown) => { sessionNotifications.clear(noticeSession(value)); });
  handle('clear-notice-category', (category: unknown) => { sessionNotifications.clearCategory(category); });
  handle('notification-supported', () => Notification.isSupported());
  handle('refresh-permissions', async () => {
    if (!account) throw new Error(t("desktop.main.signFirst"));
    if (!computerUse) throw new Error(t("desktop.main.thisBuildDoesNotInclude"));
    if (rewind.state().status !== 'idle') throw new Error(t("desktop.computerUseLifecycle.finishCurrentRewindBeforeRestarting"));
    permissionVisit?.clear();
    if (!computerUse.recovering()) resetExecution();
    const epoch = generation, recovery = computerUse.recover();
    await recovery;
    if (epoch !== generation) throw new Error(t("desktop.computerUseLifecycle.computerSessionChanged"));
    return state();
  });
  handle('microphone-status', (): DesktopMicrophoneStatus => {
    if (process.platform !== 'darwin' && process.platform !== 'win32') return 'unknown';
    return systemPreferences.getMediaAccessStatus('microphone');
  });
  handle('open-microphone-settings', async () => {
    if (process.platform !== 'darwin') throw new Error(t("desktop.main.openYourSystemSettingsAllow"));
    try { await shell.openExternal('x-apple.systempreferences:com.apple.preference.security?Privacy_Microphone'); }
    catch { throw new Error(t("desktop.main.couldNotOpenSystemSettings")); }
  });
  handle('open-external', async (value: unknown) => {
    if (typeof value !== 'string' || value.length > 4096 || /[\s\\]/.test(value)) throw new Error(t("desktop.main.invalidBrowserLink"));
    const url = new URL(value);
    if (url.protocol !== 'https:' || url.username || url.password) throw new Error(t("desktop.main.invalidBrowserLink"));
    try { await shell.openExternal(url.href); }
    catch { throw new Error(t("desktop.main.couldNotOpenYourBrowser")); }
  });
  handle('configure', async (patch: Record<string, unknown>) => {
    if (!account || !patch || typeof patch !== 'object' || Object.keys(patch).some(key => !['paused', 'files', 'shell', 'screen', 'input', 'open'].includes(key) || typeof patch[key] !== 'boolean')) throw new Error(t("desktop.main.invalidComputerSettings"));
    const epoch = generation;
    if (Object.entries(patch).some(([key, value]) => key !== 'paused' && value === true && !prefs[key as keyof DesktopPreferences])) {
      const options = Object.keys(patch).map((capability) => t("desktop.nativeCapability", { capability }));
      const summary = new Intl.ListFormat(desktopLanguage().language).format(options);
      await approve(t("desktop.main.allowTheseComputerCapabilities"), summary + t("desktop.main.screenshotsFileContentsMayBe"));
    }
    if (epoch !== generation) throw new Error(t("desktop.computerUseLifecycle.computerSessionChanged"));
    const next = { ...prefs, ...patch };
    if (!next.paused && (next.screen || next.input) && process.platform === 'darwin') {
      if (!computerUse) throw new Error(t("desktop.main.thisBuildDoesNotInclude"));
      await computerUse.ensure();
      if (epoch !== generation) throw new Error(t("desktop.computerUseLifecycle.computerSessionChanged"));
    }
    resetExecution(); prefs = { ...prefs, ...patch };
    if (patch.input === true) controlUntil = Date.now() + 10 * 60 * 1000;
    if (prefs.paused || !prefs.screen || !prefs.input) { prefs.input = false; controlUntil = 0; }
    saveJSON(userPath(), prefs); updateTray(); return state();
  });
  handle('choose-folder', async () => {
    if (!account) throw new Error(t("desktop.main.signFirst"));
    const epoch = generation;
    const result = await dialog.showOpenDialog(window, { title: t("desktop.main.chooseFolderImpoMayAccess"), buttonLabel: t("desktop.chooseFolder"), properties: ['openDirectory'] });
    if (epoch !== generation) throw new Error(t("desktop.computerUseLifecycle.computerSessionChanged"));
    if (!result.canceled) { const roots = await Promise.all(result.filePaths.map(path => realpath(path))); resetExecution(); prefs.roots = [...new Set([...prefs.roots, ...roots])]; saveJSON(userPath(), prefs); }
    return state();
  });
  handle('remove-folder', (path: unknown) => { if (!account || typeof path !== 'string') throw new Error(t("desktop.main.invalidFolder")); resetExecution(); prefs.roots = prefs.roots.filter(p => p !== path); saveJSON(userPath(), prefs); return state(); });
  handle('permission', async (kind: string) => {
    if (!['screen', 'accessibility', 'microphone'].includes(kind)) throw new Error(t("desktop.main.invalidPermission"));
    if (helper && computerUse) {
      const login = rewindAccount;
      if ((!account && (!login?.offline || kind === 'accessibility')) || quitting) throw new Error(t("desktop.main.signFirst"));
      const owner = account, epoch = generation, selected = helper;
      const finish = permissionVisit?.begin(kind as 'screen' | 'accessibility' | 'microphone');
      try {
        await computerUse.requestPermission(async () => {
          if (login !== rewindAccount || account !== owner || epoch !== generation || quitting) throw new Error(t("desktop.computerUseLifecycle.computerSessionChanged"));
          if (!await selected.ready({ retry: true })) throw new Error(selected.failure());
          if (login !== rewindAccount || account !== owner || epoch !== generation || quitting) throw new Error(t("desktop.computerUseLifecycle.computerSessionChanged"));
          await selected.request(kind as 'screen' | 'accessibility' | 'microphone', kind !== 'microphone');
        });
      } finally {
        await finish?.().catch(() => console.warn('Computer permission check failed; use Retry Computer Use.'));
      }
    }
    else if (process.platform === 'darwin') throw new Error(t("desktop.main.impoComputerUseMissingReinstall"));
    else if (kind === 'microphone') throw new Error(t("desktop.main.recordingThisComputerNeedsMacos"));
  });
  const recording = (channel: string, action: (input: any) => unknown) => handle('rewind-' + channel, async input => {
    const login = rewindAccount;
    if (!login || login.signal.aborted || input?.account !== login.owner.account) throw new Error(t('desktop.rewind.rewindAccountChanged'));
    try {
      const result = await action(input);
      if (login !== rewindAccount || login.signal.aborted) throw new Error(t('desktop.rewind.rewindAccountChanged'));
      return result;
    } catch (error) {
      if (error instanceof Error && !('code' in error) && !error.message.includes('/') && !error.message.includes('\\')) throw error;
      throw new Error(t('desktop.rewindStore.rewindFilesThisMacAre'));
    }
  });
  handle('local-rewind-bytes', input => rewindAccount && rewindAccount.owner.account === input?.account ? rewind.localBytes() : 0);
  recording('prepare-erasure', input => saveJSON(erasure(input), true));
  recording('start', input => {
    if (computerUse?.recovering()) throw new Error(t("desktop.main.waitComputerPermissionCheckFinish"));
    return rewind.start(input);
  });
  recording('stop', () => rewind.stop('manual'));
  recording('state', () => rewind.refresh());
  recording('languages', input => rewind.languages(input));
  recording('history', input => rewind.history(input));
  recording('read', input => rewind.read(input));
  recording('removed', input => rewind.removed(input));
  recording('timeline', input => rewind.timeline(input));
  recording('play', input => rewind.play(input));
  recording('change', input => rewind.change(input));
  recording('local-list', scope => rewind.legacy.localRecordings(scope));
  recording('local-retry', scope => rewind.legacy.retryLocal(scope));
  recording('local-delete', scope => rewind.legacy.deleteLocal(scope));
}
async function bundledUI() {
  const root = app.isPackaged ? join(process.resourcesPath, 'web') : resolve(__dirname, '../../../../web/dist');
  if (!existsSync(join(root, 'index.html'))) throw new Error('Build the web client with npm run build:desktop first');
  session.defaultSession.protocol.handle('https', async request => {
    const url = new URL(request.url);
    if (url.origin !== startURL.origin || !trustedURL(url.href)) return session.defaultSession.fetch(request, { bypassCustomProtocolHandlers: true });
    if (request.method !== 'GET') return new Response(null, { status: 405 });
    let name: string;
    try { name = decodeURIComponent(url.pathname.slice('/app/'.length)); } catch { return new Response(null, { status: 400 }); }
    const path = resolve(root, name || 'index.html'), child = relative(root, path);
    if (child.startsWith('..') || isAbsolute(child)) return new Response(null, { status: 403 });
    const file = existsSync(path) && extname(path) ? path : join(root, 'index.html');
    // `.mjs`: the Family map's module worker (maplibre-gl); nosniff refuses a script served as octet-stream.
    const types: Record<string, string> = { '.html': 'text/html', '.js': 'text/javascript', '.mjs': 'text/javascript', '.css': 'text/css', '.svg': 'image/svg+xml', '.png': 'image/png', '.webp': 'image/webp', '.woff2': 'font/woff2', '.json': 'application/json', '.wasm': 'application/wasm' };
    return new Response(new Uint8Array(await readFile(file)), { headers: { 'Content-Type': types[extname(file)] || 'application/octet-stream', 'X-Content-Type-Options': 'nosniff' } });
  });
}
async function start() {
  let choice: unknown;
  try { choice = readJSON<{ choice?: unknown }>(languagePath())?.choice; } catch {}
  await applyDesktopLanguage(choice, app.getPreferredSystemLanguages());
  const installationPath = join(app.getPath('userData'), 'installation.json');
  installationId = readJSON<{ id: string }>(installationPath)?.id || randomUUID(); saveJSON(installationPath, { id: installationId });
  if (process.platform === 'darwin') {
    const appPath = defaultHelperPath(process.execPath, app.isPackaged, resolve(__dirname, '../../..'), app.isPackaged ? {} : process.env);
    if (existsSync(appPath)) { computerUseAppPath = appPath; helper = new MacHelper({ appPath, dataDir: join(app.getPath('userData'), 'computer-use') }); }
    permissions.useHelper(helper || null);
  }
  operator = new Operator({ helper, permissions: () => { const p = localPermissions(); return { accessibility: ['authorized', 'available'].includes(p.accessibility), screen: ['authorized', 'granted', 'available'].includes(p.screen) }; } });
  rewind = new DeviceRecorder({ helper, account: () => rewindAccount, directory: join(app.getPath('userData'), 'rewind'), log: line => console.log(line), timeZone: () => Intl.DateTimeFormat().resolvedOptions().timeZone,
    // In front, the Rewind page already says it; otherwise a notification does (contracts/echo-sessions.md, End alert).
    ended: alert => { if (Notification.isSupported() && !BrowserWindow.getAllWindows().some(window => window.isFocused())) new Notification({ title: alert.title, body: alert.body }).show(); } });
  if (helper) {
    computerUse = new ComputerUseLifecycle(helper, () => rewind.state().status !== 'idle');
    permissionVisit = new PermissionSettingsVisit(async restart => {
      if (!account || quitting || !computerUse) return;
      if (restart && rewind.state().status === 'idle') {
        if (!computerUse.recovering()) resetExecution();
        await computerUse.recover();
      } else await computerUse.refreshStatus();
    });
  }
  const resourcePath = app.isPackaged ? join(app.getAppPath(), 'resources') : resolve(__dirname, '../../../resources');
  const appIconPath = join(resourcePath, process.platform === 'darwin' ? 'app-icon-mac.png' : 'app-icon.png');
  const appIcon = nativeImage.createFromPath(appIconPath);
  if (appIcon.isEmpty()) throw new Error('Impo app icon is missing');
  computerUseDragIcon = appIcon.resize({ width: 64, height: 64 });
  app.dock?.setIcon(appIcon);
  const info = appInfo();
  if (!development) await bundledUI();
  // Only our main frame may copy text or use the microphone or the camera. macOS still
  // owns their consent; embedded pages and other permissions stay denied.
  session.defaultSession.setPermissionRequestHandler((contents, permission, callback, details) => callback(rendererPermissionAllowed({
    permission, owned: !!window && !window.isDestroyed() && contents === window.webContents && !contents.isDestroyed(),
    mainFrameURL: contents.isDestroyed() ? '' : contents.getURL(),
    requestingURL: details.requestingUrl, isMainFrame: details.isMainFrame,
    securityOrigin: 'securityOrigin' in details ? details.securityOrigin : undefined,
    mediaTypes: 'mediaTypes' in details ? details.mediaTypes : undefined,
  }, startURL.origin)));
  session.defaultSession.setPermissionCheckHandler((contents, permission, requestingOrigin, details) => rendererPermissionAllowed({
    permission, owned: !!window && !window.isDestroyed() && contents === window.webContents && !contents.isDestroyed(),
    mainFrameURL: contents && !contents.isDestroyed() ? contents.getURL() : '',
    requestingURL: details.requestingUrl, isMainFrame: details.isMainFrame, requestingOrigin,
    securityOrigin: details.securityOrigin, embeddingOrigin: details.embeddingOrigin,
    mediaTypes: details.mediaType ? [details.mediaType] : undefined,
  }, startURL.origin));
  const windowStatePath = join(app.getPath('userData'), 'window.json');
  let savedWindow: unknown;
  try { savedWindow = readJSON(windowStatePath); } catch { /* Invalid window geometry must not block opening the app. */ }
  const { maximized, ...bounds } = restoreWindowBounds(savedWindow, screen.getAllDisplays().map(display => display.workArea), screen.getPrimaryDisplay().workArea);
  const minWidth = mac ? Math.min(macMinimumWidth, screen.getDisplayMatching({ x: bounds.x ?? 0, y: bounds.y ?? 0, width: bounds.width, height: bounds.height }).workArea.width) : Math.min(760, bounds.width);
  window = new BrowserWindow({ ...bounds, width: Math.max(bounds.width, minWidth), minWidth, minHeight: Math.min(600, bounds.height), title: t('app.name'), icon: appIcon, show: false,
    ...(mac ? macWindowOptions() : { backgroundColor: nativeTheme.shouldUseDarkColors ? '#191E1C' : '#F3F1EC' }),
    webPreferences: { preload: join(__dirname, 'preload.js'), contextIsolation: true, sandbox: true, nodeIntegration: false, webSecurity: true, backgroundThrottling: false, navigateOnDragDrop: false, devTools: !app.isPackaged } });
  reportWindowHangs(window, 'main');
  let saveWindowTimer: ReturnType<typeof setTimeout> | undefined;
  const saveWindow = () => {
    if (saveWindowTimer) clearTimeout(saveWindowTimer);
    if (window.isDestroyed()) return;
    try { saveJSON(windowStatePath, { ...window.getNormalBounds(), maximized: window.isMaximized() }); }
    catch { /* Geometry is optional; disk errors must not interrupt the conversation. */ }
  };
  const scheduleWindowSave = () => { if (saveWindowTimer) clearTimeout(saveWindowTimer); saveWindowTimer = setTimeout(saveWindow, 300); };
  window.on('move', scheduleWindowSave);
  window.on('resize', scheduleWindowSave);
  window.on('maximize', scheduleWindowSave);
  window.on('unmaximize', scheduleWindowSave);
  window.on('closed', () => { drivePreview.close(); if (saveWindowTimer) clearTimeout(saveWindowTimer); });
  window.on('blur', () => permissionVisit?.blur());
  const sendFullScreen = () => { if (trustedURL(window.webContents.getURL())) window.webContents.send('impo:full-screen', window.isFullScreen()); };
  window.on('enter-full-screen', sendFullScreen);
  window.on('leave-full-screen', sendFullScreen);
  window.on('focus', () => { void syncSystemLanguage().catch(() => undefined); void permissionVisit?.focus().catch(() => console.warn('Computer permission check failed; use Retry Computer Use.')); });
  if (maximized) window.maximize();
  window.on('close', event => { saveWindow(); if (!quitting && tray) { event.preventDefault(); window.hide(); } });
  window.webContents.on('will-navigate', (event, url) => { if (!trustedURL(url)) { event.preventDefault(); void openLink(url); } });
  window.webContents.on('will-redirect', (event, url) => { if (event.isMainFrame && !trustedURL(url)) event.preventDefault(); });
  window.webContents.setWindowOpenHandler(({ url, frameName }) => {
    if (frameName.startsWith('impo-file-viewer-') && url.startsWith(`blob:${startURL.origin}/`)) {
      return {
        action: 'allow',
        createWindow: options => {
          const viewer = new BrowserWindow({
            ...options,
            webPreferences: {
              ...options.webPreferences, preload: undefined, nodeIntegration: false, contextIsolation: true, sandbox: true, plugins: true,
            },
          });
          reportWindowHangs(viewer, 'file-viewer');
          viewer.webContents.on('will-navigate', (event, nextURL) => {
            if (nextURL === url) return;
            event.preventDefault();
            void openLink(nextURL);
          });
          viewer.webContents.setWindowOpenHandler(({ url: nextURL }) => { void openLink(nextURL); return { action: 'deny' }; });
          return viewer.webContents;
        },
      };
    }
    void openLink(url);
    return { action: 'deny' };
  });
  window.webContents.on('context-menu', (_event, details) => {
    const items: MenuItemConstructorOptions[] = [];
    if (details.isEditable) {
      items.push({ role: 'undo', enabled: details.editFlags.canUndo }, { role: 'redo', enabled: details.editFlags.canRedo }, { type: 'separator' },
        { role: 'cut', enabled: details.editFlags.canCut }, { role: 'copy', enabled: details.editFlags.canCopy },
        { role: 'paste', enabled: details.editFlags.canPaste }, { role: 'selectAll', enabled: details.editFlags.canSelectAll });
    } else if (details.selectionText) items.push({ role: 'copy', enabled: details.editFlags.canCopy });
    let link: URL | undefined;
    try { const parsed = new URL(details.linkURL); if (['http:', 'https:'].includes(parsed.protocol) && !parsed.username && !parsed.password) link = parsed; } catch { /* No usable link under the pointer. */ }
    if (link) {
      const href = link.href;
      if (items.length) items.push({ type: 'separator' });
      items.push({ label: t("desktop.main.openLinkBrowser"), click: () => { void openLink(href); } }, { label: t("desktop.main.copyLinkAddress"), click: () => clipboard.writeText(href) });
    }
    if (details.mediaType === 'image' && details.hasImageContents) {
      if (items.length) items.push({ type: 'separator' });
      items.push({ label: t("desktop.main.copyImage"), click: () => window.webContents.copyImageAt(details.x, details.y) });
    }
    if (items.length) localizedMenu(Menu.buildFromTemplate(items)).popup({ window });
  });
  installWindowRecovery(window, {
    isQuitting: () => quitting, pause,
    prompt: async (kind, signal) => {
      const result = await dialog.showMessageBox(window, {
        type: 'warning', title: t('app.name'),
        message: kind === 'unresponsive' ? t("desktop.main.impoNotResponding") : kind === 'startup' ? t("desktop.main.impoCouldNotFinishOpening") : t("desktop.main.impoWindowStoppedWorking"),
        detail: t("desktop.main.computerAccessPausedReloadThis"),
        buttons: [t("app.reloadImpo"), kind === 'unresponsive' ? t("desktop.main.keepWaiting") : t("desktop.main.dismiss")], defaultId: 0, cancelId: 1, noLink: true, signal,
      });
      return result.response === 0 ? 'reload' : 'dismiss';
    },
    reload: () => window.webContents.reload(),
    failed: () => { void dialog.showMessageBox(window, { type: 'error', message: t("desktop.main.impoCouldNotReload"), detail: t("desktop.main.quitReopenImpoTryAgain") }).catch(() => undefined); },
  });
  registerIPC();
  // Brand artwork retains the original green and orange in both appearances.
  for (const [kind, file] of [['normal', 'tray-icon.png'], ['update', 'tray-icon-update.png'], ['unread', 'tray-icon-unread.png']] as const) {
    const icon = nativeImage.createFromPath(join(resourcePath, file));
    if (icon.isEmpty()) throw new Error('Impo menu-bar icon is missing');
    icon.setTemplateImage(false); trayIcons[kind] = icon;
  }
  tray = new Tray(trayIcons.normal); updateTray(); tray.on('click', () => window.show());
  const createApplicationMenu = () => {
    const view: MenuItemConstructorOptions = app.isPackaged ? {
      label: t('desktop.menu.view'),
      submenu: [
        { role: 'reload' }, { role: 'forceReload' }, { type: 'separator' },
        { role: 'resetZoom' }, { role: 'zoomIn' }, { role: 'zoomOut' }, { type: 'separator' },
        { role: 'togglefullscreen' },
      ],
    } : { role: 'viewMenu' };
    const file: MenuItemConstructorOptions[] = mac ? [{ label: t('desktop.menu.file'), submenu: [
      { label: t('desktop.menu.newGroup'), accelerator: 'Command+N', click: () => sendCommand({ kind: 'new-group' }) },
      { type: 'separator' }, { role: 'close' },
    ] }] : [];
    const edit: MenuItemConstructorOptions = mac ? { label: t('desktop.menu.edit'), submenu: [
      { role: 'undo' }, { role: 'redo' }, { type: 'separator' },
      { role: 'cut' }, { role: 'copy' }, { role: 'paste' }, { role: 'pasteAndMatchStyle' }, { role: 'delete' }, { role: 'selectAll' },
      { type: 'separator' }, { label: t('desktop.menu.speech'), submenu: [{ role: 'startSpeaking' }, { role: 'stopSpeaking' }] },
    ] } : { role: 'editMenu' };
    const spaces: MenuItemConstructorOptions[] = mac && spaceMenu.length ? [{ type: 'separator' }, ...spaceMenuItems(spaceMenu, sendCommand)] : [];
    Menu.setApplicationMenu(localizedMenu(Menu.buildFromTemplate([{ label: t("app.name"), submenu: [{ role: 'about' },
      { label: t("desktop.main.settings"), accelerator: 'CommandOrControl+,', click: openSettings },
      { label: t("desktop.main.stopComputerAccess"), accelerator: 'CommandOrControl+Shift+Escape', click: pause },
      { type: 'separator' }, { role: 'quit' }] }, ...file, edit, view,
      { label: t("desktop.main.go"), submenu: [
        { id: 'history-back', label: t("ui.back"), enabled: false, accelerator: process.platform === 'darwin' ? 'Command+[' : 'Alt+Left', click: () => navigateHistory('back') },
        { id: 'history-forward', label: t("desktop.main.forward"), enabled: false, accelerator: process.platform === 'darwin' ? 'Command+]' : 'Alt+Right', click: () => navigateHistory('forward') },
        ...spaces,
      ] }, { role: 'windowMenu' }])));
  };
  const refreshHistory = () => {
    const menu = Menu.getApplicationMenu(), history = window.webContents.navigationHistory;
    const back = menu?.getMenuItemById('history-back'), forward = menu?.getMenuItemById('history-forward');
    if (back) back.enabled = history.canGoBack();
    if (forward) forward.enabled = history.canGoForward();
  };
  rebuildMenu = () => {
    createApplicationMenu();
    refreshHistory();
  };
  refreshNativeLanguage = () => {
    app.setAboutPanelOptions({ applicationName: t('app.name'), applicationVersion: info.version, ...(info.build ? { version: String(info.build) } : {}), iconPath: appIconPath });
    createApplicationMenu();
    refreshHistory();
    updateTray();
  };
  refreshNativeLanguage();
  window.webContents.on('did-navigate', refreshHistory);
  window.webContents.on('did-navigate-in-page', refreshHistory);
  window.on('swipe', (_event, direction) => { if (direction === 'right') navigateHistory('back'); if (direction === 'left') navigateHistory('forward'); });
  globalShortcut.register('CommandOrControl+Shift+Escape', pause);
  powerMonitor.on('suspend', pause);
  powerMonitor.on('lock-screen', pause);
  powerMonitor.on('lock-screen', () => { screenLocked = true; syncAttention(); });
  powerMonitor.on('unlock-screen', () => { screenLocked = false; syncAttention(); });
  window.on('show', syncAttention); window.on('hide', syncAttention); window.on('minimize', syncAttention); window.on('restore', syncAttention);
  setInterval(() => {
    if (account && !prefs.paused && (prefs.screen || prefs.input)) void computerUse?.ensure().catch(() => undefined);
    else if (helper?.running()) void helper.status().catch(() => undefined);
  }, 5000);
  // Local checks each second, no server read: the pause deadlines, the change stream's lifetime and a
  // changed tool set. The runner reaches the server only to register that set or when a notice asks.
  setInterval(() => {
    if (account && ((!prefs.paused && Date.now() - heartbeat > 90000) || (prefs.input && Date.now() >= controlUntil))) pause();
    syncChanges();
    drive();
    syncAttention();
  }, 1000);
  startUpdates(() => {
    updateTray();
    if (trustedURL(window.webContents.getURL())) window.webContents.send('impo:update', updateState());
  });
  await window.loadURL(startURL.href); if (background) window.showInactive(); else window.show();
}
async function openLink(value: string) {
  try { const url = new URL(value); if (['https:', 'http:', 'mailto:', 'tel:'].includes(url.protocol) && !url.username && !url.password) await shell.openExternal(url.href); } catch { /* Invalid links do not leave the app. */ }
}
if (!app.requestSingleInstanceLock()) app.quit();
else {
  const clerkAuth = createClerkBridge({ storage: authStorage(), renderer: { scheme: 'impo-desktop', host: 'app' }, manageSingleInstanceLock: false });
  app.on('second-instance', () => { window?.show(); window?.focus(); });
  app.on('activate', () => window?.show());
  app.on('before-quit', event => {
    rewind?.suspendDelivery();
    if (!rewindStoppedForQuit && rewind && rewind.state().status !== 'idle') {
      rewindStoppedForQuit = true; event.preventDefault();
      void rewind.stop('manual').catch(() => undefined).finally(() => app.quit());
      return;
    }
    quitting = true; changes?.close(); permissionVisit?.clear(); computerUse?.cancelPending(); controller.abort(); clerkAuth.cleanup(); globalShortcut.unregisterAll(); void rewind?.abandon().finally(() => helper?.stop());
  });
  // Test and hand-check runs stay behind the person's work: no Dock icon, no activation, no focus.
  if (background && process.platform === 'darwin') app.setActivationPolicy('accessory');
  void app.whenReady().then(start).catch(async e => { await dialog.showMessageBox({ type: 'error', message: t("desktop.main.impoCouldNotStart"), detail: String(e.message || e) }); app.quit(); });
}
