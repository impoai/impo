const bucket = "impo-downloads-v1";
const previousStickers = "impo-stickers-v1";
const root = "https://impo.ai/.cache/downloads/";
const publicScope = "";
const outgoingPrefix = "outgoing/";
const limit = 1_000_000_000;
const prefix = (scope: string) => root + encodeURIComponent(scope) + "/";
const key = (scope: string, id: string) => prefix(scope) + encodeURIComponent(id);
export const stillDownloadId = (id: string) => "still/" + id;
let writes = Promise.resolve();
let revision = 0;

async function open() {
  return globalThis.caches?.open(bucket);
}

function write<T>(action: () => Promise<T>): Promise<T> {
  const result = writes.then(action);
  writes = result.then(() => undefined, () => undefined);
  return result;
}

function headers(blob: Blob) {
  return {
    "Content-Type": blob.type,
    "Content-Length": String(blob.size),
    "X-Impo-Opened": String(Date.now()),
  };
}

export async function keptDownload(scope: string, id: string, size?: number) {
  try {
    const authorization = revision;
    const files = await open();
    const url = key(scope, id);
    const entry = await files?.match(url);
    if (!entry || authorization !== revision) return;
    const blob = await entry.blob();
    if (authorization !== revision || (size !== undefined && blob.size !== size)) return;
    if (files && !entry.headers.has("X-Impo-Outbox") && Date.now() - Number(entry.headers.get("X-Impo-Opened")) > 60_000)
      void write(async () => {
        if (authorization === revision) await files.put(url, new Response(blob, { headers: headers(blob) }));
      }).catch(() => {});
    return blob;
  } catch {}
}

export const stickerDownloadScope = publicScope;
export const downloadRevision = () => revision;

export async function rememberDownload(scope: string, id: string, blob: Blob, started: number, access?: () => Promise<boolean>) {
  if (blob.size > limit || revision !== started) return;
  await write(async () => {
    if (revision !== started || access && !await access()) return;
    const files = await open();
    await files?.put(key(scope, id), new Response(blob, { headers: headers(blob) }));
    if (access && !await access()) await files?.delete(key(scope, id));
  }).catch(() => {});
}

export function keepOutgoingUploads(scope: string, outboxKey: string, clientId: string,
  uploads: readonly { id: string; file: File }[], signal: AbortSignal) {
  return write(async () => {
    signal.throwIfAborted();
    const cache = await open();
    if (!cache) throw new Error("Attachment storage is unavailable");
    const written: string[] = [];
    try {
      for (const { id, file } of uploads) {
        signal.throwIfAborted();
        const url = key(scope, outgoingPrefix + id);
        await cache.put(url, new Response(file, { headers: {
          ...headers(file), "X-Impo-Outbox": outboxKey, "X-Impo-Client-Message": clientId,
        } }));
        written.push(url);
      }
      signal.throwIfAborted();
    } catch (error) {
      await Promise.allSettled(written.map((url) => cache.delete(url)));
      throw error;
    }
  });
}

export function keepOutgoingRecording(scope: string, outboxKey: string, clientId: string, id: string, bytes: Blob, signal: AbortSignal) {
  return write(async () => {
    signal.throwIfAborted();
    const cache = await open();
    if (!cache) throw new Error("Attachment storage is unavailable");
    await cache.put(key(scope, outgoingPrefix + id), new Response(bytes, { headers: {
      ...headers(bytes), "X-Impo-Outbox": outboxKey, "X-Impo-Client-Message": clientId,
    } }));
  });
}

export async function outgoingUpload(scope: string, id: string, size?: number) {
  try {
    const files = await open();
    const entry = await files?.match(key(scope, outgoingPrefix + id));
    const blob = await entry?.blob();
    if (blob && (size === undefined || blob.size === size)) return blob;
  } catch {}
}

export function releaseOutgoingUploads(scope: string, uploads: readonly { id: string }[]) {
  return write(async () => {
    const cache = await open();
    if (!cache) return;
    await Promise.all(uploads.map(({ id }) => cache.delete(key(scope, outgoingPrefix + id))));
  });
}

function matchingAccount(url: string, account: string) {
  return url.startsWith(prefix(account)) || url.startsWith(root + encodeURIComponent(account) + "~");
}

async function remove(matches: (url: string) => boolean) {
  revision++;
  return write(async () => {
    const files = await open();
    if (!files) return;
    for (const entry of await files.keys()) if (matches(entry.url)) await files.delete(entry);
  });
}

export function removeDownload(scope: string, id: string) {
  return removeDownloads(scope, [id]);
}

export function removeDownloads(scope: string, ids: Iterable<string>) {
  const urls = new Set(Array.from(ids).flatMap((id) => [key(scope, id), key(scope, stillDownloadId(id))]));
  if (!urls.size) return Promise.resolve();
  revision++;
  return write(async () => {
    const files = await open();
    if (!files) return;
    await Promise.all([...urls].map((url) => files.delete(url)));
  });
}

export function discardUnlistedDownloads(account: string, allowed: ReadonlySet<string>, replaced: ReadonlySet<string>) {
  const groups = root + encodeURIComponent(account) + "~";
  return remove((url) => {
    if (!url.startsWith(groups)) return false;
    const [owner, file] = url.slice(groups.length).split("/");
    if (file?.startsWith(encodeURIComponent(outgoingPrefix))) return false;
    return !allowed.has(owner.toLowerCase()) || replaced.has(owner.toLowerCase());
  });
}

export function discardGroupOutgoingUploads(scope: string) {
  const outgoing = key(scope, outgoingPrefix);
  return remove((url) => url.startsWith(outgoing));
}

export async function clearDownloads(account: string, includePublic = true) {
  await remove((url) => matchingAccount(url, account) || (includePublic && url.startsWith(prefix(publicScope))));
  await globalThis.caches?.delete(previousStickers);
}

async function entries(files: Cache, matches: (url: string) => boolean) {
  const result = [];
  for (const request of await files.keys()) {
    if (!matches(request.url)) continue;
    const response = await files.match(request);
    if (response) result.push({
      request,
      bytes: Number(response.headers.get("Content-Length")) || 0,
      opened: Number(response.headers.get("X-Impo-Opened")) || 0,
      outboxKey: response.headers.get("X-Impo-Outbox"),
      clientId: response.headers.get("X-Impo-Client-Message"),
    });
  }
  return result;
}

function hasPendingUpload(entry: { outboxKey: string | null; clientId: string | null; opened: number }) {
  if (!entry.outboxKey || !entry.clientId) return false;
  if (Date.now() - entry.opened < 60_000) return true;
  try {
    const raw = globalThis.localStorage.getItem(entry.outboxKey);
    const value: unknown = raw ? JSON.parse(raw) : [];
    return (Array.isArray(value) ? value : [value]).some((command) => {
      const saved = command as { body?: { clientMessageId?: unknown }; replacesFileRefusal?: unknown } | null;
      return saved?.body?.clientMessageId === entry.clientId || saved?.replacesFileRefusal === entry.clientId;
    });
  } catch {
    return true;
  }
}

export async function downloadBytes(account: string) {
  const files = await open();
  if (!files) return 0;
  return (await entries(files, (url) => matchingAccount(url, account) || url.startsWith(prefix(publicScope))))
    .reduce((sum, entry) => sum + entry.bytes, 0);
}

export function trimDownloads() {
  return write(async () => {
    const files = await open();
    if (!files) return;
    const downloads = await entries(files, () => true);
    let total = downloads.reduce((sum, entry) => sum + entry.bytes, 0);
    if (total <= limit) return;
    for (const entry of downloads.sort((a, b) => a.opened - b.opened)) {
      if (hasPendingUpload(entry)) continue;
      if (await files.delete(entry.request)) total -= entry.bytes;
      if (total <= limit) break;
    }
  });
}
