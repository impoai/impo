export interface CursorWrite {
  sessionId: string;
  seq: number;
  coversNewest: boolean;
}

export interface CursorReporterOptions {
  send: (write: CursorWrite) => Promise<number>;
  visible: () => boolean;
  delayMs?: number;
  setTimer?: (run: () => void, ms: number) => unknown;
  clearTimer?: (timer: unknown) => void;
}

export const CURSOR_REPORT_DELAY_MS = 1000;

const key = (sessionId: string) => sessionId.toLowerCase();

export class CursorReporter {
  private known = new Map<string, number>();
  private pending = new Map<string, CursorWrite>();
  private timers = new Map<string, unknown>();
  private writing = new Set<string>();
  private leaving = new Set<string>();
  private readonly delayMs: number;
  private readonly setTimer: (run: () => void, ms: number) => unknown;
  private readonly clearTimer: (timer: unknown) => void;
  constructor(private readonly options: CursorReporterOptions) {
    this.delayMs = options.delayMs ?? CURSOR_REPORT_DELAY_MS;
    this.setTimer = options.setTimer ?? ((run, ms) => setTimeout(run, ms));
    this.clearTimer =
      options.clearTimer ??
      ((timer) => clearTimeout(timer as ReturnType<typeof setTimeout>));
  }

  cursor(sessionId: string): number | undefined {
    return this.known.get(key(sessionId));
  }

  learn(sessionId: string, seq: number) {
    if (!Number.isSafeInteger(seq) || seq < 0) return;
    const known = this.known.get(key(sessionId));
    if (known === undefined || seq > known) this.known.set(key(sessionId), seq);
  }

  report(sessionId: string, seq: number, coversNewest: boolean) {
    if (!Number.isSafeInteger(seq) || seq < 0 || this.covers(sessionId, seq))
      return;
    if (!this.options.visible()) return;
    const id = key(sessionId);
    const waiting = this.pending.get(id);
    if (!waiting || seq >= waiting.seq)
      this.pending.set(id, { sessionId, seq, coversNewest });
    this.cancelTimer(id);
    this.timers.set(
      id,
      this.setTimer(() => {
        this.timers.delete(id);
        void this.write(id, true);
      }, this.delayMs),
    );
  }

  leave(sessionId: string) {
    const id = key(sessionId);
    if (!this.timers.has(id)) return;
    this.cancelTimer(id);
    if (this.writing.has(id)) this.leaving.add(id);
    else void this.write(id, false);
  }

  close() {
    for (const id of [...this.timers.keys()]) this.cancelTimer(id);
    this.pending.clear();
  }

  private covers(sessionId: string, seq: number) {
    const known = this.known.get(key(sessionId));
    return known !== undefined && seq <= known;
  }

  private cancelTimer(id: string) {
    const timer = this.timers.get(id);
    if (timer === undefined) return;
    this.clearTimer(timer);
    this.timers.delete(id);
  }

  private async write(id: string, onScreen: boolean) {
    const write = this.pending.get(id);
    if (!write || this.writing.has(id)) return;
    if (this.covers(id, write.seq)) {
      this.pending.delete(id);
      return;
    }
    if (onScreen && !this.options.visible()) return;
    this.pending.delete(id);
    this.writing.add(id);
    const before = this.known.get(id);
    this.known.set(id, write.seq);
    try {
      const stored = await this.options.send(write);
      if (!Number.isSafeInteger(stored) || stored < 0) return;
      if (stored < write.seq && this.known.get(id) === write.seq)
        this.known.set(id, stored);
      else this.learn(id, stored);
    } catch {
      if (this.known.get(id) !== write.seq) return;
      if (before === undefined) this.known.delete(id);
      else this.known.set(id, before);
    } finally {
      this.writing.delete(id);
      const left = this.leaving.delete(id);
      if (this.pending.has(id) && !this.timers.has(id))
        void this.write(id, onScreen && !left);
    }
  }
}
