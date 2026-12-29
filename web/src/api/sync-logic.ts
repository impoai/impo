/**
 * The account's change stream (contracts/sync.md): SSE framing, notices, the version rule,
 * the 250 ms batch, reconnect backoff and invalidation of its cached reads.
 */
import type { QueryClient, QueryKey } from "@tanstack/react-query";
import type { DesktopNotice } from "../../../contracts/desktop";

export interface SseEvent {
  event: string;
  data: string;
}

const MAX_EVENT = 1_048_576;

/** Incremental SSE framing: feed decoded text, get whole events. Comments (`: keepalive`) are skipped. */
export class SseParser {
  private buffer = "";
  private event = "";
  private data: string[] = [];
  private size = 0;
  push(text: string): SseEvent[] {
    this.buffer += text;
    const events: SseEvent[] = [];
    let match: RegExpExecArray | null;
    // A lone `\r` at the end may be the first half of `\r\n`; wait for the next chunk.
    while ((match = /\r\n|\n|\r(?!$)/.exec(this.buffer))) {
      const line = this.buffer.slice(0, match.index);
      this.buffer = this.buffer.slice(match.index + match[0].length);
      const event = this.line(line);
      if (event) events.push(event);
    }
    if (this.buffer.length > MAX_EVENT) throw new Error("Change event is too large.");
    return events;
  }
  private line(line: string): SseEvent | undefined {
    if (!line) {
      const event = this.data.length
        ? { event: this.event || "message", data: this.data.join("\n") }
        : undefined;
      this.event = "";
      this.data = [];
      this.size = 0;
      return event;
    }
    if (line.startsWith(":")) return;
    const colon = line.indexOf(":");
    const field = colon < 0 ? line : line.slice(0, colon);
    const value = colon < 0 ? "" : line.slice(colon + 1).replace(/^ /, "");
    if (field === "event") this.event = value;
    else if (field === "data") {
      this.data.push(value);
      this.size += value.length;
      if (this.size > MAX_EVENT) throw new Error("Change event is too large.");
    }
  }
}

export type Notice =
  | { kind: "version"; version: number }
  | { kind: "changed"; version: number; resources: string[]; deviceId?: string };

/** A stream event as a notice; anything malformed or unknown is ignored. */
export function parseNotice(event: SseEvent): Notice | undefined {
  if (event.event !== "version" && event.event !== "changed") return;
  let value: unknown;
  try {
    value = JSON.parse(event.data);
  } catch {
    return;
  }
  if (!value || typeof value !== "object") return;
  const v = value as Record<string, unknown>;
  if (!Number.isSafeInteger(v.version) || (v.version as number) < 0) return;
  const version = v.version as number;
  if (event.event === "version") return { kind: "version", version };
  if (!Array.isArray(v.resources) || v.resources.some((r) => typeof r !== "string"))
    return;
  return {
    kind: "changed",
    version,
    resources: v.resources as string[],
    ...(typeof v.deviceId === "string" && v.deviceId ? { deviceId: v.deviceId } : {}),
  };
}

export const sessionAlertCategories = ["chat", "tasks", "scheduledTasks"] as const;

export type PersonEvent =
  | { kind: "readState"; sessionId: string; ownerId: string; lastReadSeq?: number }
  | { kind: "notice"; notice: DesktopNotice };

const identifier = (value: unknown): value is string =>
  typeof value === "string" && /^[0-9A-Za-z_-]{1,128}$/.test(value);
const copy = (value: unknown, maximum: number): value is string =>
  typeof value === "string" && value.length <= maximum;

export function parsePersonEvent(event: SseEvent): PersonEvent | undefined {
  if (event.event !== "readState" && event.event !== "notice") return;
  let value: unknown;
  try {
    value = JSON.parse(event.data);
  } catch {
    return;
  }
  if (!value || typeof value !== "object") return;
  const v = value as Record<string, unknown>;
  if (!identifier(v.sessionId) || !identifier(v.ownerId)) return;
  if (event.event === "readState") {
    const seq = v.lastReadSeq;
    if (seq !== undefined && (!Number.isSafeInteger(seq) || (seq as number) < 0))
      return;
    return {
      kind: "readState",
      sessionId: v.sessionId,
      ownerId: v.ownerId,
      ...(seq === undefined ? {} : { lastReadSeq: seq as number }),
    };
  }
  const category = sessionAlertCategories.find((name) => name === v.category);
  if (
    !identifier(v.eventId) ||
    !category ||
    !identifier(v.targetId) ||
    !copy(v.title, 1024) ||
    !v.title.trim() ||
    !copy(v.body, 8192) ||
    typeof v.failed !== "boolean"
  )
    return;
  return {
    kind: "notice",
    notice: {
      eventId: v.eventId,
      sessionId: v.sessionId,
      ownerId: v.ownerId,
      category,
      targetId: v.targetId,
      title: v.title,
      body: v.body,
      failed: v.failed,
    },
  };
}

export type StreamClient = "web" | "desktop";

export function eventsPath(device: string | undefined, client: StreamClient) {
  return device
    ? `/events?device=${encodeURIComponent(device)}&client=${client}`
    : "/events";
}

/** What to refetch: every shown resource, or the named ones. */
export type Refetch = "all" | string[];

/**
 * The version rule. `last` is the version this client applied last (undefined before the first
 * connection). On the first connection the cached reads are only stale when one of them was read
 * at an older version than the stream's (`lowestRead`, from `Impo-Data-Version`).
 */
export function applyNotice(
  last: number | undefined,
  notice: Notice,
  lowestRead?: number,
): { last: number | undefined; refetch?: Refetch } {
  if (notice.kind === "version") {
    if (last === undefined)
      return {
        last: notice.version,
        ...(lowestRead !== undefined && lowestRead < notice.version
          ? { refetch: "all" as const }
          : {}),
      };
    return notice.version > last
      ? { last: notice.version, refetch: "all" }
      : { last };
  }
  if (last !== undefined && notice.version <= last) return { last };
  return {
    last: notice.version,
    refetch: notice.resources.length ? [...notice.resources] : "all",
  };
}

export function mergeRefetch(a: Refetch | undefined, b: Refetch): Refetch {
  if (a === "all" || b === "all") return "all";
  return [...new Set([...(a ?? []), ...b])];
}

/** Notices within `delay` ms of the first one are handled as one refetch. */
export class NoticeBatch {
  private pending?: Refetch;
  private named = new Set<string>();
  private timer?: unknown;
  constructor(
    private flush: (refetch: Refetch, named: ReadonlySet<string>) => void,
    private delay = 250,
    private setTimer: (fn: () => void, ms: number) => unknown = (fn, ms) =>
      setTimeout(fn, ms),
    private clearTimer: (timer: unknown) => void = (timer) =>
      clearTimeout(timer as ReturnType<typeof setTimeout>),
  ) {}
  get waiting() { return this.pending !== undefined; }
  add(refetch: Refetch) {
    this.pending = mergeRefetch(this.pending, refetch);
    if (refetch !== "all") for (const resource of refetch) this.named.add(resource);
    if (this.timer !== undefined) return;
    this.timer = this.setTimer(() => {
      this.timer = undefined;
      const pending = this.pending;
      const named = this.named;
      this.pending = undefined;
      this.named = new Set();
      if (pending) this.flush(pending, named);
    }, this.delay);
  }
  close() {
    if (this.timer !== undefined) this.clearTimer(this.timer);
    this.timer = undefined;
    this.pending = undefined;
    this.named.clear();
  }
}

/** Reconnect after 1, 2, 4 … seconds, at most 30. `attempt` counts failures since the last good connection. */
export const backoffDelay = (attempt: number) =>
  Math.min(30_000, 1000 * 2 ** Math.max(0, attempt));

/** The react-query key prefixes each resource's routes are cached under in this client. */
const QUERY_KEYS: Record<string, readonly (readonly unknown[])[]> = {
  profile: [["/profile"], ["personal-profile"], ["/usage"]],
  profileResearch: [["/profile/research"]],
  // contracts/photo-life.md: the person's photo evidence sources and the profile written from them.
  photoLife: [["/photo-life"]],
  readState: [["read-state"]],
  today: [["feed"]],
  todaySettings: [["/today/settings"]],
  notificationSettings: [["/notifications/settings"]],
  tasks: [["/tasks"]],
  userModel: [["/user-model"]],
  memories: [["/memories/summary"], ["memories"]],
  // Invites and member lists change with the same notice (contracts/gadget-sharing.md).
  gadgets: [["/gadgets"], ["/gadgets/invites"], ["gadget-members"]],
  schedules: [["/scheduled-tasks"], ["runs"]],
  connectors: [["/connectors"], ["/connectors?include=custom_mcp"]],
  rewind: [["echo-notes"], ["echo-session"], ["echo-note"]],
  vault: [["/vault"]],
  deviceRecoveries: [["/device-recoveries"]],
  browser: [["/browser"]],
  // contracts/family.md, Sync: the Family, its members and the contexts list change together.
  family: [["family"], ["/usage"]],
  familyInvites: [["family-invites"]],
  // contracts/family-everyday.md: members' latest points and trails, and the Family's shared photos.
  familyLocations: [["family-locations"]],
  familyLibrary: [["family-library"]],
  drive: [["drive"]],
};
/** Every resource this client caches; "all" means these, plus every open conversation. */
export const CACHED_RESOURCES = Object.keys(QUERY_KEYS);

export function queryKeysFor(resource: string): readonly (readonly unknown[])[] {
  return QUERY_KEYS[resource] ?? [];
}

export function membershipQueryKeys(
  refetch: Refetch,
  named: ReadonlySet<string>,
  inGroup: boolean,
): QueryKey[] {
  const personalCatchUp = refetch === "all" && !inGroup;
  const keys: QueryKey[] = [];
  if (personalCatchUp || named.has("family")) keys.push(["family", "contexts"]);
  if (personalCatchUp || named.has("familyInvites")) keys.push(["family-invites"]);
  if (refetch === "all" || named.has("notificationSettings")) keys.push(["/notifications/settings"]);
  return keys;
}

/** A notice must not reuse an older first read, even before this query has cached data. */
export async function invalidateChangedQueries(
  cache: QueryClient,
  queryKey: QueryKey,
  signal: AbortSignal,
): Promise<void> {
  if (signal.aborted) return;
  // React Query's normal invalidation cancels an in-flight refetch only when data
  // already exists. Explicitly cancel initial reads so their late results cannot
  // clear this notice's invalidation and become the fresh visible snapshot.
  await cache.cancelQueries({
    queryKey,
    type: "active",
    predicate: (query) =>
      !query.isStatic() &&
      query.state.data === undefined &&
      query.state.fetchStatus === "fetching",
  });
  if (signal.aborted) return;
  return cache.invalidateQueries({ queryKey });
}

/** The history path a conversation resource names, as ConversationController keys it. */
export function conversationPathFor(resource: string): string | undefined {
  if (resource === "mainChat") return "/conversation";
  const task = /^conversation:([0-9A-Za-z-]{1,64})$/.exec(resource);
  return task ? `/tasks/${task[1]!.toLowerCase()}/conversation` : undefined;
}

/** The resources of a refetch, expanded: "all" names every cached resource. */
export function refetchResources(refetch: Refetch): {
  resources: string[];
  allConversations: boolean;
  conversations: Set<string>;
} {
  if (refetch === "all")
    return { resources: CACHED_RESOURCES, allConversations: true, conversations: new Set() };
  const conversations = new Set<string>();
  for (const resource of refetch) {
    const path = conversationPathFor(resource);
    if (path) conversations.add(path);
  }
  return { resources: refetch, allConversations: false, conversations };
}
