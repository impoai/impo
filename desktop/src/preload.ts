// Electron shell pattern adapted from nanoMuse; only the Impo client bridge is exposed.
import { contextBridge, ipcRenderer } from 'electron';
import type { DesktopBridge } from '../../contracts/desktop';
const { exposeClerkBridge } = require('@clerk/electron/preload') as { exposeClerkBridge(): void };
const bridge: DesktopBridge = {
  connect: input => ipcRenderer.invoke('impo:connect', input),
  disconnect: account => ipcRenderer.invoke('impo:disconnect', account),
  state: () => ipcRenderer.invoke('impo:state'),
  configure: input => ipcRenderer.invoke('impo:configure', input),
  chooseFolder: () => ipcRenderer.invoke('impo:choose-folder'),
  removeFolder: path => ipcRenderer.invoke('impo:remove-folder', path),
  permission: kind => ipcRenderer.invoke('impo:permission', kind),
  ...(process.platform === 'darwin' ? { refreshPermissions: () => ipcRenderer.invoke('impo:refresh-permissions') } : {}),
  appInfo: () => ipcRenderer.invoke('impo:app-info'),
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
  openExternal: url => ipcRenderer.invoke('impo:open-external', url),
  stop: () => ipcRenderer.invoke('impo:stop'),
  update: () => ipcRenderer.invoke('impo:update'),
  installUpdate: () => ipcRenderer.invoke('impo:install-update'),
  rewindStart: input => ipcRenderer.invoke('impo:rewind-start', input),
  rewindStop: () => ipcRenderer.invoke('impo:rewind-stop'),
  rewindState: () => ipcRenderer.invoke('impo:rewind-state'),
};
if (process.isMainFrame) {
  exposeClerkBridge();
  contextBridge.exposeInMainWorld('impoDesktop', Object.freeze(bridge));
}
