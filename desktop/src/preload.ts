import type { DesktopChatImages } from "../../web/src/desktop-chat-images";
import type { DesktopLocalStorage } from "../../web/src/desktop-local-storage";
import type { InterfaceLanguageState, LanguageChoice } from '../../web/src/i18n/languages';
// Electron shell pattern adapted from nanoMuse; only the Impo client bridge is exposed.
import { contextBridge, ipcRenderer } from 'electron';
import type { DesktopAlert, DesktopAppearance, DesktopAttention, DesktopBridge, DesktopCommand, DesktopConfirm, DesktopNotice, DesktopUpdate } from '../../contracts/desktop';
const { exposeClerkBridge } = require('@clerk/electron/preload') as { exposeClerkBridge(): void };
let verifiedAccount: string | undefined;
const bridge: DesktopBridge & Partial<DesktopChatImages> & DesktopLocalStorage = {
  platform: process.platform,
  ...(process.platform === 'darwin' ? {
    shareGroupInvite: (text: string) => ipcRenderer.invoke('impo:share-group-invite', text),
    fullScreen: () => ipcRenderer.invoke('impo:full-screen'),
    onFullScreen: (listener: (fullScreen: boolean) => void) => {
      const receive = (_event: unknown, fullScreen: boolean) => listener(fullScreen === true);
      ipcRenderer.on('impo:full-screen', receive);
      return () => { ipcRenderer.removeListener('impo:full-screen', receive); };
    },
    setAppearance: (appearance: DesktopAppearance) => ipcRenderer.invoke('impo:set-appearance', appearance),
    confirm: (input: DesktopConfirm) => ipcRenderer.invoke('impo:confirm', input),
    alert: (input: DesktopAlert) => ipcRenderer.invoke('impo:alert', input),
    setSpaceMenu: (names: string[]) => ipcRenderer.invoke('impo:set-space-menu', names),
    onCommand: (listener: (command: DesktopCommand) => void) => {
      const receive = (_event: unknown, command: DesktopCommand) => listener(command);
      ipcRenderer.on('impo:command', receive);
      return () => { ipcRenderer.removeListener('impo:command', receive); };
    },
  } : {}),
  connect: async input => {
    await ipcRenderer.invoke('impo:connect', input);
    verifiedAccount = input.account;
  },
  disconnect: account => {
    if (verifiedAccount === account) verifiedAccount = undefined;
    return ipcRenderer.invoke('impo:disconnect', account);
  },
  state: () => ipcRenderer.invoke('impo:state'),
  configure: input => ipcRenderer.invoke('impo:configure', input),
  chooseFolder: () => ipcRenderer.invoke('impo:choose-folder'),
  removeFolder: path => ipcRenderer.invoke('impo:remove-folder', path),
  permission: kind => ipcRenderer.invoke('impo:permission', kind),
  ...(process.platform === 'darwin' ? { refreshPermissions: () => ipcRenderer.invoke('impo:refresh-permissions') } : {}),
  appInfo: () => ipcRenderer.invoke('impo:app-info'),
  debugMetrics: () => ipcRenderer.invoke('impo:debug-metrics'),
  networkDebug: enabled => ipcRenderer.invoke('impo:network-debug', enabled),
  networkReset: at => ipcRenderer.invoke('impo:network-reset', at),
  networkSnapshot: () => ipcRenderer.invoke('impo:network-snapshot'),
  ...(process.platform === 'darwin' ? {
    startComputerUseDrag: () => ipcRenderer.send('impo:drag-computer-use'),
    revealComputerUse: () => ipcRenderer.invoke('impo:reveal-computer-use'),
    onComputerUseDragError: (listener: (message: string) => void) => {
      const receive = (_event: unknown, message: string) => listener(message);
      ipcRenderer.on('impo:computer-use-drag-error', receive);
      return () => { ipcRenderer.removeListener('impo:computer-use-drag-error', receive); };
    },
  } : {}),
  microphoneStatus: () => ipcRenderer.invoke('impo:microphone-status'),
  ...(process.platform === 'darwin' ? {
    openMicrophoneSettings: () => ipcRenderer.invoke('impo:open-microphone-settings'),
  } : {}),
  onOpenSettings: listener => {
    const receive = () => listener();
    ipcRenderer.on('impo:open-settings', receive);
    return () => { ipcRenderer.removeListener('impo:open-settings', receive); };
  },
  onUpdate: listener => {
    const receive = (_event: unknown, update: DesktopUpdate) => listener(update);
    ipcRenderer.on('impo:update', receive);
    return () => { ipcRenderer.removeListener('impo:update', receive); };
  },
  setBadge: count => ipcRenderer.invoke('impo:set-badge', count),
  attention: () => ipcRenderer.invoke('impo:attention'),
  onAttention: listener => {
    const receive = (_event: unknown, attention: DesktopAttention) => listener(attention);
    ipcRenderer.on('impo:attention', receive);
    return () => { ipcRenderer.removeListener('impo:attention', receive); };
  },
  showNotice: notice => ipcRenderer.invoke('impo:show-notice', notice),
  clearNotice: sessionId => ipcRenderer.invoke('impo:clear-notice', sessionId),
  clearNoticeCategory: category => ipcRenderer.invoke('impo:clear-notice-category', category),
  notificationSupported: () => ipcRenderer.invoke('impo:notification-supported'),
  onOpenNotice: listener => {
    const receive = (_event: unknown, notice: DesktopNotice) => listener(notice);
    ipcRenderer.on('impo:open-notice', receive);
    return () => { ipcRenderer.removeListener('impo:open-notice', receive); };
  },
  openExternal: url => ipcRenderer.invoke('impo:open-external', url),
  copyChatImage: bytes => ipcRenderer.invoke('impo:copy-chat-image', bytes),
  localRewindBytes: () => ipcRenderer.invoke('impo:local-rewind-bytes', { account: verifiedAccount }),
  ...(process.platform === 'darwin' ? { shareChatImage: input => ipcRenderer.invoke('impo:share-chat-image', input) } : {}),
  stop: () => ipcRenderer.invoke('impo:stop'),
  update: () => ipcRenderer.invoke('impo:update'),
  ...(process.platform === 'darwin' ? { checkForUpdates: () => ipcRenderer.invoke('impo:check-for-updates') } : {}),
  installUpdate: () => ipcRenderer.invoke('impo:install-update'),
  rewindStart: input => ipcRenderer.invoke('impo:rewind-start', input),
  rewindStop: () => ipcRenderer.invoke('impo:rewind-stop', { account: verifiedAccount }),
  rewindState: () => ipcRenderer.invoke('impo:rewind-state', { account: verifiedAccount }),
  prepareRewindErasure: input => ipcRenderer.invoke('impo:rewind-prepare-erasure', input),
  eraseDeletedAccountRewinds: input => ipcRenderer.invoke('impo:erase-deleted-account-rewinds', input),
  rewindRestore: async input => {
    const restored = await ipcRenderer.invoke('impo:rewind-restore', input);
    if (restored) verifiedAccount = input.account;
    return restored;
  },
  rewindLanguages: input => ipcRenderer.invoke('impo:rewind-languages', input),
  rewindHistory: input => ipcRenderer.invoke('impo:rewind-history', input),
  rewindRead: input => ipcRenderer.invoke('impo:rewind-read', input),
  rewindRemoved: input => ipcRenderer.invoke('impo:rewind-removed', input),
  rewindTimeline: input => ipcRenderer.invoke('impo:rewind-timeline', input),
  rewindPlay: input => ipcRenderer.invoke('impo:rewind-play', input),
  rewindChange: input => ipcRenderer.invoke('impo:rewind-change', input),
  rewindLocalList: scope => ipcRenderer.invoke('impo:rewind-local-list', scope),
  rewindLocalRetry: scope => ipcRenderer.invoke('impo:rewind-local-retry', scope),
  rewindLocalDelete: scope => ipcRenderer.invoke('impo:rewind-local-delete', scope),
};
if (process.isMainFrame) {
  exposeClerkBridge();
  contextBridge.exposeInMainWorld('impoDesktop', Object.freeze(bridge));
  if (process.platform === 'darwin') contextBridge.exposeInMainWorld('impoDrivePreview', {
    show: (name: string, bytes: ArrayBuffer) => ipcRenderer.invoke('impo:drive-preview', { name, bytes }),
    close: () => ipcRenderer.invoke('impo:drive-preview-close'),
  });
  contextBridge.exposeInMainWorld('impoDesktopLanguage', {
    readLanguage: () => ipcRenderer.invoke('impo:read-language'),
    setLanguage: (choice: LanguageChoice) => ipcRenderer.invoke('impo:set-language', choice),
    onLanguage: (listener: (state: InterfaceLanguageState) => void) => {
      const receive = (_event: unknown, state: InterfaceLanguageState) => listener(state);
      ipcRenderer.on('impo:language', receive);
      return () => { ipcRenderer.removeListener('impo:language', receive); };
    },
  });
}
