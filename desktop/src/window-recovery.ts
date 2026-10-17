type Events = {
  on(event: string, listener: (...args: any[]) => void): unknown;
  removeListener(event: string, listener: (...args: any[]) => void): unknown;
};
export type WindowFailure = 'crash' | 'startup' | 'unresponsive';
type RecoveryOptions = {
  isQuitting(): boolean;
  pause(): void;
  prompt(kind: WindowFailure, signal: AbortSignal): Promise<'reload' | 'dismiss'>;
  reload(): void | Promise<void>;
  failed(): void;
  delayMs?: number;
};

/** Recover only after an explicit choice; a transient stall must not discard drafts. */
export function installWindowRecovery(
  window: Events & { isDestroyed(): boolean; webContents: Events },
  options: RecoveryOptions,
): () => void {
  // BrowserWindow.webContents is a native getter and throws after the window closes.
  const contents = window.webContents;
  let timer: ReturnType<typeof setTimeout> | undefined;
  let active: { kind: WindowFailure; controller: AbortController } | undefined;
  let disposed = false;
  const unavailable = () => disposed || window.isDestroyed() || options.isQuitting();
  const clearTimer = () => { if (timer) clearTimeout(timer); timer = undefined; };
  const recover = async (kind: WindowFailure) => {
    if (unavailable()) return;
    options.pause();
    // An aborted hang dialog may settle after a new crash. It no longer owns recovery.
    if (active && !active.controller.signal.aborted) return;
    const recovery = { kind, controller: new AbortController() };
    active = recovery;
    try {
      const result = await options.prompt(kind, recovery.controller.signal);
      if (result === 'reload' && !recovery.controller.signal.aborted && !unavailable()) await options.reload();
    } catch {
      if (!recovery.controller.signal.aborted && !unavailable()) options.failed();
    } finally { if (active === recovery) active = undefined; }
  };
  const gone = (_event: unknown, details: { reason?: string }) => {
    clearTimer();
    if (['crashed', 'oom', 'abnormal-exit', 'launch-failed', 'integrity-failure'].includes(details?.reason || '')) void recover('crash');
  };
  const startup = () => { void recover('startup'); };
  const unresponsive = () => {
    if (timer || active || unavailable()) return;
    timer = setTimeout(() => { timer = undefined; void recover('unresponsive'); }, options.delayMs ?? 2000);
  };
  const responsive = () => {
    clearTimer();
    if (active?.kind === 'unresponsive') active.controller.abort();
  };
  const dispose = () => {
    disposed = true; clearTimer(); active?.controller.abort();
    contents.removeListener('render-process-gone', gone);
    contents.removeListener('preload-error', startup);
    window.removeListener('unresponsive', unresponsive);
    window.removeListener('responsive', responsive);
    window.removeListener('closed', dispose);
  };
  contents.on('render-process-gone', gone);
  contents.on('preload-error', startup);
  window.on('unresponsive', unresponsive);
  window.on('responsive', responsive);
  window.on('closed', dispose);
  return dispose;
}
