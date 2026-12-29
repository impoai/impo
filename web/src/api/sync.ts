import { messageSyncHeaders } from "./message-sync-types";
import { isMeteredResponse } from "../../../contracts/network-meter";
import { networkMeter } from "../network-debug";
import type { ImpoClient } from "./client";
import {
  NoticeBatch,
  SseParser,
  applyNotice,
  backoffDelay,
  eventsPath,
  parseNotice,
  parsePersonEvent,
  type Notice,
  type PersonEvent,
  type Refetch,
  type StreamClient,
} from "./sync-logic";

export interface SyncStreamOptions {
  /** Waits between reconnects; rejects when `signal` aborts. */
  wait?: (ms: number, signal: AbortSignal) => Promise<void>;
  /** The notice batch window (contracts/sync.md: 250 ms). */
  coalesceMs?: number;
  /** Each notice as received; for tests and diagnostics. */
  onNotice?: (notice: Notice) => void;
  onConnected?: (connected: boolean) => void;
  onMessageSync?: () => void;
  device?: string;
  client?: StreamClient;
  onPersonEvent?: (event: PersonEvent) => void;
  lastVersion?: number;
}

const waitFor = (ms: number, signal: AbortSignal) =>
  new Promise<void>((resolve, reject) => {
    const timer = setTimeout(resolve, ms);
    signal.addEventListener(
      "abort",
      () => {
        clearTimeout(timer);
        reject(signal.reason);
      },
      { once: true },
    );
  });

/**
 * The account's one `GET /events` stream (contracts/sync.md). It reconnects after 1, 2, 4 … 30 s,
 * applies the version rule and hands each 250 ms batch of notices to `refetch`. Closing the
 * client (sign-out, account switch) closes the stream.
 */
export class SyncStream {
  private abort = new AbortController();
  private last?: number;
  private applied?: number;
  private batch: NoticeBatch;
  private started = false;
  constructor(
    private api: ImpoClient,
    refetch: (refetch: Refetch, named: ReadonlySet<string>) => void,
    private options: SyncStreamOptions = {},
  ) {
    this.last = this.applied = options.lastVersion;
    this.batch = new NoticeBatch((changes, named) => {
      refetch(changes, named);
      this.applied = this.last;
    }, options.coalesceMs ?? 250);
  }
  /** The version this client applied last; undefined before the first connection. */
  get version() {
    return this.last;
  }
  get appliedVersion() { return this.applied; }
  start() {
    if (this.started) return;
    this.started = true;
    void this.run();
  }
  close() {
    this.abort.abort();
    this.batch.close();
  }
  private get signal() {
    return AbortSignal.any([this.abort.signal, this.api.controller.signal]);
  }
  private async run() {
    const signal = this.signal;
    const wait = this.options.wait ?? waitFor;
    let attempt = 0;
    while (!signal.aborted) {
      try {
        await this.connect(signal, () => {
          attempt = 0;
          this.options.onConnected?.(true);
        });
      } catch {
        /* Reconnects below; the next connection's first event realigns. */
      } finally {
        this.options.onConnected?.(false);
      }
      if (signal.aborted) break;
      try {
        await wait(backoffDelay(attempt++), signal);
      } catch {
        break;
      }
    }
    this.batch.close();
  }
  private async connect(signal: AbortSignal, connected: () => void) {
    const response = await this.api.response(
      eventsPath(this.options.device, this.options.client ?? "web"),
      { headers: { Accept: "text/event-stream", ...(this.options.onMessageSync ? messageSyncHeaders : {}) }, signal },
    );
    if (
      !response.headers.get("content-type")?.includes("text/event-stream") ||
      !response.body
    ) {
      await response.body?.cancel().catch(() => {});
      throw new Error("Impo returned an invalid change stream.");
    }
    const reader = response.body.getReader();
    const decoder = new TextDecoder("utf-8");
    const parser = new SseParser();
    const cancel = () => void reader.cancel().catch(() => {});
    signal.addEventListener("abort", cancel, { once: true });
    let first = true;
    try {
      while (!signal.aborted) {
        const chunk = await reader.read();
        if (chunk.value && networkMeter.enabled && !isMeteredResponse(response))
          networkMeter.streamBytes("/events", chunk.value.byteLength);
        const text = decoder.decode(chunk.value, { stream: !chunk.done });
        for (const event of parser.push(text)) {
          if (!first && event.event === "messageSync" && this.options.onMessageSync) {
            this.options.onMessageSync();
            continue;
          }
          const person = parsePersonEvent(event);
          if (person) {
            if (first) continue;
            if (person.kind === "readState") this.batch.add(["readState"]);
            this.options.onPersonEvent?.(person);
            continue;
          }
          const notice = parseNotice(event);
          if (!notice) continue;
          // Every connection opens with `version`; anything else first is not this stream.
          if (first && notice.kind !== "version")
            throw new Error("The change stream did not start with its version.");
          if (first) connected();
          const step = applyNotice(
            this.last,
            notice,
            first && this.last === undefined
              ? this.api.takeLowestVersion()
              : undefined,
          );
          first = false;
          this.last = step.last;
          this.options.onNotice?.(notice);
          if (step.refetch) this.batch.add(step.refetch);
          else if (!this.batch.waiting) this.applied = this.last;
        }
        if (chunk.done) break;
      }
    } finally {
      signal.removeEventListener("abort", cancel);
      await reader.cancel().catch(() => {});
      reader.releaseLock();
    }
  }
}
