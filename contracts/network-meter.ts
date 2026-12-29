export interface NetworkCall {
  at: number;
  sent: number;
  received: number;
  status?: number;
  duration?: number;
  cancelled?: boolean;
}

export interface NetworkEndpoint {
  method: string;
  path: string;
  count: number;
  sent: number;
  received: number;
  cancelled: number;
  calls: NetworkCall[];
}

export interface NetworkSnapshot {
  since: number;
  requests: number;
  received: number;
  sent: number;
  cancelled: number;
  endpoints: NetworkEndpoint[];
}

const historyLimit = 20;
const pathWords = new Set((
  "account activity attachments audio authorization batches browser branch call cancel catalog chat china-phone china-sms client close code codes complete " +
  "confirm connection connections configs connectors consent contexts continue conversation copies custom delete deletions device-recoveries devices disconnect " +
  "download echo end events family family-invites feedback file files finish folders gadgets group-code health images import install invitations invite invites " +
  "join labels library links listening live locations main-chat made manage media members memories memory messages models name notes notifications onboard owner " +
  "pair personal photo photo-life photos places plans preferences presence product products profile publish read read-state register remove rename reply research " +
  "revoke runs save saved-logins scheduled-tasks search segments session sessions settings share shared sign-in speech start state stickers stop subscriptions subscription " +
  "submissions sync tasks ticket tickets today trail transcribe transcript triggers turn unpair update upload usage user-model validate vault version voice voice-messages " +
  "apple checkout google portal stripe previews stream"
).split(" "));

export function networkPath(address: string) {
  const path = new URL(address, "https://impo.invalid").pathname.replace(/^\/api\/v1(?=\/|$)/, "");
  return "/" + path.split("/").filter(Boolean).map((segment) => pathWords.has(segment) ? segment : "{id}").join("/");
}

export class NetworkMeter {
  private since = 0;
  private generation = 0;
  private recording = false;
  private endpoints = new Map<string, NetworkEndpoint>();

  constructor(private readonly now = Date.now) {}

  get enabled() { return this.recording; }

  enable(enabled: boolean) {
    if (enabled && !this.recording && this.generation === 0) this.reset();
    this.recording = enabled;
  }

  reset(at = this.now()) {
    this.since = at;
    this.generation++;
    this.endpoints.clear();
  }

  private endpoint(method: string, path: string) {
    const key = `${method} ${path}`;
    let row = this.endpoints.get(key);
    if (!row) {
      row = { method, path, count: 0, sent: 0, received: 0, cancelled: 0, calls: [] };
      this.endpoints.set(key, row);
    }
    return row;
  }

  streamBytes(path: string, received: number) {
    if (this.recording && received > 0) this.endpoint("GET", path).received += received;
  }

  begin(method: string, path: string, sent = 0) {
    if (!this.recording) return;
    const row = this.endpoint(method, path);
    const call: NetworkCall = { at: this.now(), sent, received: 0 };
    const generation = this.generation;
    let finished = false;
    row.count++;
    row.sent += sent;
    row.calls.unshift(call);
    if (row.calls.length > historyLimit) row.calls.length = historyLimit;

    return {
      status: (status: number) => {
        if (this.recording && generation === this.generation) call.status = status;
      },
      sent: (bytes: number) => {
        if (finished || !this.recording || bytes <= 0) return;
        this.endpoint(method, path).sent += bytes;
        if (generation === this.generation) call.sent += bytes;
      },
      received: (bytes: number) => {
        if (finished || !this.recording || bytes <= 0) return;
        this.endpoint(method, path).received += bytes;
        if (generation === this.generation) call.received += bytes;
      },
      finish: (cancelled = false, wireBytes?: number) => {
        if (finished) return;
        finished = true;
        if (!this.recording || generation !== this.generation) return;
        if (wireBytes !== undefined && wireBytes > 0) {
          row.received += wireBytes - call.received;
          call.received = wireBytes;
        }
        call.duration = Math.max(0, this.now() - call.at);
        if (cancelled) {
          row.cancelled++;
          call.cancelled = true;
        }
      },
    };
  }

  snapshot(): NetworkSnapshot {
    return mergeNetworkSnapshots(this.since, [{
      since: this.since, requests: 0, received: 0, sent: 0, cancelled: 0, endpoints: [...this.endpoints.values()],
    }]);
  }
}

export function mergeNetworkSnapshots(since: number, snapshots: readonly NetworkSnapshot[]): NetworkSnapshot {
  const rows = new Map<string, NetworkEndpoint>();
  let requests = 0, received = 0, sent = 0, cancelled = 0;
  for (const snapshot of snapshots) {
    for (const endpoint of snapshot.endpoints) {
      const key = `${endpoint.method} ${endpoint.path}`;
      const { method, path } = endpoint;
      const row = rows.get(key) ?? { method, path, count: 0, received: 0, sent: 0, cancelled: 0, calls: [] };
      requests += endpoint.count;
      sent += endpoint.sent;
      received += endpoint.received;
      cancelled += endpoint.cancelled;
      row.count += endpoint.count;
      row.sent += endpoint.sent;
      row.received += endpoint.received;
      row.cancelled += endpoint.cancelled;
      row.calls = [...row.calls, ...endpoint.calls].sort((a, b) => b.at - a.at).slice(0, historyLimit).map((call) => ({ ...call }));
      rows.set(key, row);
    }
  }
  const endpoints = [...rows.values()].sort((a, b) => b.count - a.count || b.received - a.received || a.path.localeCompare(b.path));
  return { since, requests, received, sent, cancelled, endpoints };
}

export function networkBytes(body: unknown): number {
  if (typeof body === "string") return new TextEncoder().encode(body).byteLength;
  if (body instanceof ArrayBuffer || ArrayBuffer.isView(body)) return body.byteLength;
  if (body instanceof Blob) return body.size;
  if (body instanceof URLSearchParams) return new TextEncoder().encode(body.toString()).byteLength;
  return 0;
}

const measured = new WeakSet<Response>();
export const isMeteredResponse = (response: Response) => measured.has(response);

type WireBytes = (address: string, started: number) => number | undefined;

export async function meteredFetch(
  meter: NetworkMeter,
  fetcher: typeof fetch,
  input: string | URL,
  init: RequestInit,
  options?: { path?: string; wireBytes?: WireBytes },
): Promise<Response> {
  if (!meter.enabled) return fetcher(input, init);
  const address = String(input);
  const call = meter.begin(init.method ?? "GET", options?.path ?? networkPath(address), networkBytes(init.body))!;
  const started = performance.now();
  const signal = init.signal;
  const finish = (cancelled = false) => {
    signal?.removeEventListener("abort", onAbort);
    call.finish(cancelled, options?.wireBytes?.(address, started));
  };
  const onAbort = () => finish(true);
  signal?.addEventListener("abort", onAbort, { once: true });
  try {
    const response = await fetcher(input, init);
    call.status(response.status);
    if (!response.body || response.headers.get("Content-Length") === "0") {
      finish(signal?.aborted);
      return response;
    }
    const reader = response.body.getReader();
    const stream = new ReadableStream<Uint8Array>({
      async pull(controller) {
        try {
          const next = await reader.read();
          if (next.done) {
            finish(signal?.aborted);
            controller.close();
          } else {
            call.received(next.value.byteLength);
            controller.enqueue(next.value);
          }
        } catch (error) {
          finish(signal?.aborted);
          controller.error(error);
        }
      },
      async cancel(reason) {
        finish(true);
        await reader.cancel(reason);
      },
    });
    const wrapped = new Response(stream, { status: response.status, statusText: response.statusText, headers: response.headers });
    for (const key of ["url", "redirected", "type"] as const)
      Object.defineProperty(wrapped, key, { value: response[key] });
    measured.add(wrapped);
    return wrapped;
  } catch (error) {
    finish(signal?.aborted);
    throw error;
  }
}
