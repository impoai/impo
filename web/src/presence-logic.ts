export interface Presence {
  active: boolean;
  viewing: string | null;
}

export const PRESENCE_IDLE_MS = 60_000;

export const samePresence = (a: Presence, b: Presence) =>
  a.active === b.active && a.viewing === b.viewing;

export function presenceBody(presence: Presence) {
  return {
    active: presence.active,
    viewing: presence.viewing ? { sessionId: presence.viewing } : null,
  };
}

export interface PresenceTrackerOptions {
  report: (presence: Presence) => void;
  now?: () => number;
  idleMs?: number;
  setTimer?: (run: () => void, ms: number) => unknown;
  clearTimer?: (timer: unknown) => void;
}

export class PresenceTracker {
  private visible = false;
  private lastInput = Number.NEGATIVE_INFINITY;
  private system: boolean | undefined;
  private viewing: string | null | undefined = null;
  private reported: Presence | undefined;
  private timer: unknown;
  private readonly now: () => number;
  private readonly idleMs: number;
  private readonly setTimer: (run: () => void, ms: number) => unknown;
  private readonly clearTimer: (timer: unknown) => void;
  constructor(private readonly options: PresenceTrackerOptions) {
    this.now = options.now ?? (() => Date.now());
    this.idleMs = options.idleMs ?? PRESENCE_IDLE_MS;
    this.setTimer = options.setTimer ?? ((run, ms) => setTimeout(run, ms));
    this.clearTimer =
      options.clearTimer ??
      ((timer) => clearTimeout(timer as ReturnType<typeof setTimeout>));
  }

  get presence(): Presence {
    const active = this.active();
    return { active, viewing: active ? this.viewing ?? null : null };
  }

  setVisible(visible: boolean) {
    if (this.visible === visible) return;
    this.visible = visible;
    this.update();
  }

  input() {
    this.lastInput = this.now();
    if (!this.reported?.active) this.update();
  }

  setSystemActive(active: boolean) {
    if (this.system === active) return;
    this.system = active;
    this.update();
  }

  setViewing(sessionId: string | null | undefined) {
    if (this.viewing === sessionId) return;
    this.viewing = sessionId;
    this.update();
  }

  announce() {
    this.reported = undefined;
    this.update();
  }

  forget() {
    this.reported = undefined;
  }

  start() {
    this.update();
  }

  stop() {
    this.disarm();
  }

  private active() {
    if (this.system !== undefined) return this.system;
    return this.visible && this.now() - this.lastInput < this.idleMs;
  }

  private disarm() {
    if (this.timer === undefined) return;
    this.clearTimer(this.timer);
    this.timer = undefined;
  }

  private update() {
    const next = this.presence;
    if (this.system === undefined && next.active) {
      if (this.timer === undefined)
        this.timer = this.setTimer(
          () => {
            this.timer = undefined;
            this.update();
          },
          Math.max(1, this.lastInput + this.idleMs - this.now()),
        );
    } else this.disarm();
    if (this.viewing === undefined && (next.active || !this.reported?.active)) return;
    if (this.reported && samePresence(this.reported, next)) return;
    this.reported = next;
    this.options.report(next);
  }
}

export const REPORT_ATTEMPTS = 3;
export const REPORT_RETRY_MS = 1000;

export interface LatestSenderOptions {
  attempts?: number;
  retryMs?: number;
  wait?: (ms: number) => Promise<void>;
}

export class LatestSender<T> {
  private waiting: { value: T } | undefined;
  private running = false;
  private readonly attempts: number;
  private readonly retryMs: number;
  private readonly wait: (ms: number) => Promise<void>;
  constructor(
    private readonly send: (value: T) => Promise<void>,
    options: LatestSenderOptions = {},
  ) {
    this.attempts = options.attempts ?? REPORT_ATTEMPTS;
    this.retryMs = options.retryMs ?? REPORT_RETRY_MS;
    this.wait =
      options.wait ??
      ((ms) => new Promise<void>((resolve) => setTimeout(resolve, ms)));
  }

  push(value: T) {
    this.waiting = { value };
    if (!this.running) void this.run();
  }

  private async run() {
    this.running = true;
    let failures = 0;
    try {
      while (this.waiting) {
        const next = this.waiting;
        this.waiting = undefined;
        try {
          await this.send(next.value);
          failures = 0;
        } catch {
          if (this.waiting) {
            failures = 0;
            continue;
          }
          failures++;
          if (failures >= this.attempts) return;
          await this.wait(this.retryMs * 2 ** (failures - 1));
          if (this.waiting) failures = 0;
          else this.waiting = next;
        }
      }
    } finally {
      this.running = false;
    }
  }
}

export class ViewingSessions {
  private shown = new Map<symbol, string | undefined>();
  private queued = false;
  private tracker: Pick<PresenceTracker, "setViewing"> | undefined;
  constructor(
    private readonly schedule: (run: () => void) => void = (run) =>
      queueMicrotask(run),
  ) {}

  attach(tracker: Pick<PresenceTracker, "setViewing">) {
    this.tracker = tracker;
    tracker.setViewing(this.target());
  }

  detach() {
    this.tracker = undefined;
  }

  current(): string | null {
    return this.target() ?? null;
  }

  target(): string | null | undefined {
    let last: string | null | undefined = null;
    for (const sessionId of this.shown.values()) last = sessionId;
    return last;
  }

  show(sessionId: string | undefined): () => void {
    const token = Symbol(sessionId);
    this.shown.set(token, sessionId);
    this.settle();
    return () => {
      if (this.shown.delete(token)) this.settle();
    };
  }

  private settle() {
    if (this.queued) return;
    this.queued = true;
    this.schedule(() => {
      this.queued = false;
      this.tracker?.setViewing(this.target());
    });
  }
}
