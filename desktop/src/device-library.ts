import { randomUUID } from 'node:crypto';
import { closeSync, constants, existsSync, fstatSync, lstatSync, mkdirSync, openSync, readdirSync, readFileSync, realpathSync, rmSync, statfsSync } from 'node:fs';
import { join } from 'node:path';
import type { DevicePage, DeviceRecording, DeviceTransfer, RewindLine } from '../../contracts/desktop';
import { digest, parsePartName, writeRewindSession, type RewindOwner, type RewindPartFile } from './rewind-store';
import { t } from './language';
import type { DeviceNote, NoteStatus } from '../../web/src/device-notes';

export interface NoteTransfer {
  grant: string;
  status: NoteStatus;
  sent: number;
  sequence?: number;
  failed?: number[];
  characters: number;
  queuedAt?: number;
  tailAt?: number;
  registered?: boolean;
  attempted?: boolean;
  batch?: { through: number; hash: string };
  cloud?: DeviceNote;
  next?: number;
  delay?: number;
}

export type Channel = 'audio' | 'summary';
export interface Volume {
  id: string;
  offset: number;
  size: number;
  sent: number;
  attempted?: boolean;
  registered?: boolean;
  cleaned?: boolean;
  result?: string;
  fingerprint?: string;
}
export interface Transfer {
  volumes: Volume[];
  state: DeviceTransfer;
  next?: number;
  delay?: number;
  revoke?: boolean;
}
export interface Recording extends Omit<DeviceRecording, Channel> {
  version: 2;
  ownerId: string;
  timeZone: string;
  reason?: 'duration' | 'manual';
  characters: number;
  alternate?: boolean;
  incremental?: boolean;
  failed?: number[];
  repairing?: number[];
  note?: NoteTransfer;
  previous?: { locale: string; completed: number; characters: number; speech: DeviceRecording['speech'] };
  audio?: Transfer;
  summary?: Transfer;
}

export function ensure(value: unknown): asserts value {
  if (!value) throw new Error(t('desktop.rewindStore.rewindFilesThisMacAre'));
}
export function validId(id: unknown): id is string {
  return typeof id === 'string' && /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/.test(id);
}
export function validLocale(value: unknown): value is string {
  return typeof value === 'string' && /^[a-z]{2,3}(?:-[a-z0-9]{2,8}){0,4}$/i.test(value);
}
function read(path: string, limit: number) {
  const fd = openSync(path, constants.O_RDONLY | constants.O_NOFOLLOW | constants.O_NONBLOCK);
  try {
    const stat = fstatSync(fd);
    ensure(stat.isFile() && stat.nlink === 1 && stat.size > 0 && stat.size <= limit);
    return readFileSync(fd);
  } finally { closeSync(fd); }
}
function safeDirectory(path: string, create = false) {
  if (create && !existsSync(path)) mkdirSync(path, { mode: 0o700 });
  ensure(lstatSync(path).isDirectory() && realpathSync(path) === path);
  return path;
}
export function snapshot(r: Recording): DeviceRecording {
  const { id, locale, startedAt, endedAt, speech, completed, count, issue, deleting } = r;
  return { id, locale, startedAt, endedAt, speech, completed, count, issue, deleting, retryFailed: r.retryFailed,
    audio: r.audio?.state, summary: r.summary?.state, noteStatus: r.note?.status, missingSpeech: !!r.failed?.length };
}

function enqueue(note: NoteTransfer | undefined) {
  if (!note || !['queued', 'waiting'].includes(note.status)) return;
  if (note.batch) note.tailAt ??= Date.now();
  else note.queuedAt ??= Date.now();
}

export class DeviceLibrary {
  readonly ownerId: string;
  private readonly folder: string;
  readonly items = new Map<string, Recording>();
  private readonly partsCache = new Map<string, RewindPartFile[]>();
  damaged = false;
  constructor(root: string, owner: RewindOwner) {
    this.ownerId = digest(owner.origin + '\n' + owner.account);
    this.folder = safeDirectory(join(safeDirectory(join(safeDirectory(root, true), 'v2'), true), this.ownerId), true);
    for (const id of readdirSync(this.folder).filter(validId)) {
      try {
        const r = JSON.parse(read(join(this.path(id), 'record.json'), 16_000_000).toString()) as Recording;
        ensure(r.version === 2 && r.id === id && r.ownerId === this.ownerId && validLocale(r.locale) &&
          Number.isSafeInteger(r.startedAt) && Number.isSafeInteger(r.count) && Number.isSafeInteger(r.completed) &&
          r.count >= r.completed && r.completed >= 0);
        for (const list of [r.failed, r.repairing, r.note?.failed]) {
          if (list) ensure(Array.isArray(list) && list.every(i => Number.isSafeInteger(i) && i >= 0 && i < r.completed));
        }
        if (r.repairing) ensure(r.repairing.every(i => r.failed?.includes(i)));
        if (r.note) {
          const n = r.note;
          if (!r.incremental || !validId(n.grant) || !Number.isSafeInteger(n.sent) || n.sent < 0 || n.sent > r.completed ||
              (n.sequence !== undefined && (!Number.isSafeInteger(n.sequence) || n.sequence < n.sent)) ||
              !['queued', 'waiting', 'failed', 'stopped', 'synced', 'deleted'].includes(n.status) ||
              !Number.isSafeInteger(n.characters) || n.characters < 0 || n.characters > r.characters ||
              (n.cloud && n.cloud.sessionId !== r.id)) {
            delete r.note;
            this.damaged = true;
          }
        }
        if (r.previous) ensure(validLocale(r.previous.locale) && Number.isSafeInteger(r.previous.completed) &&
          r.previous.completed > 0 && r.previous.completed <= r.count && Number.isSafeInteger(r.previous.characters) &&
          r.previous.characters > 0 && ['complete', 'failed', 'missing', 'unsupported'].includes(r.previous.speech));
        for (const job of [r.audio, r.summary]) {
          if (job) ensure(job.volumes.length && job.volumes.every(v => validId(v.id) && Number.isSafeInteger(v.offset)
            && v.offset >= 0 && Number.isSafeInteger(v.size) && v.size > 0 && v.size <= 5000
            && Number.isSafeInteger(v.sent) && v.sent >= 0 && v.sent <= v.size));
        }
        this.items.set(id, r);
      } catch { this.damaged = true; }
    }
  }
  static erase(root: string, owner: RewindOwner) {
    if (!existsSync(root)) return;
    safeDirectory(root);
    const ownerId = digest(owner.origin + '\n' + owner.account);
    for (const version of ['v1', 'v2']) {
      const parent = join(root, version);
      if (!existsSync(parent)) continue;
      safeDirectory(parent);
      const path = join(parent, ownerId);
      if (existsSync(path)) rmSync(safeDirectory(path), { recursive: true, force: true });
    }
  }
  path(id: string) {
    ensure(validId(id));
    return safeDirectory(join(this.folder, id));
  }
  readAccess() {
    const path = join(safeDirectory(this.folder), 'note-access.json');
    if (!existsSync(path)) return;
    const saved = JSON.parse(read(path, 4_000_000).toString());
    ensure(saved.owner === this.ownerId);
    return saved.access;
  }
  writeAccess(access: unknown) {
    writeRewindSession(join(safeDirectory(this.folder), 'note-access.json'), { owner: this.ownerId, access });
  }
  space() {
    const stat = statfsSync(this.folder);
    return stat.bavail * stat.bsize > 128 * 1024 * 1024;
  }
  get(id: string) {
    const r = this.items.get(id);
    if (!r) throw new Error(t('rewind.localMissing'));
    return r;
  }
  create(locale: string, grant?: string) {
    ensure(validLocale(locale));
    const r: Recording = { version: 2, id: randomUUID(), ownerId: this.ownerId, startedAt: Date.now(), locale,
      incremental: true, note: grant ? { grant, status: 'queued', sent: 0, characters: 0 } : undefined,
      timeZone: Intl.DateTimeFormat().resolvedOptions().timeZone || 'UTC', speech: 'working', count: 0, completed: 0, characters: 0 };
    mkdirSync(join(this.folder, r.id), { mode: 0o700 });
    this.save(r);
    this.items.set(r.id, r);
    return r;
  }
  save(r: Recording) {
    ensure(r.ownerId === this.ownerId);
    writeRewindSession(join(this.path(r.id), 'record.json'), r);
  }
  parts(r: Recording) {
    const cached = this.partsCache.get(r.id);
    if (cached) return cached;
    const parts = readdirSync(this.path(r.id)).flatMap(name => {
      const range = parsePartName(name);
      return range ? [{ ...range, name }] : [];
    }).sort((a, b) => a.sequence - b.sequence);
    ensure(parts.every((p, i) => p.sequence === i + 1));
    if (r.endedAt && r.count && r.issue !== 'recovery') ensure(parts.length === r.count);
    if (r.issue !== 'recovery') this.partsCache.set(r.id, parts);
    return parts;
  }
  publish(r: Recording) {
    this.partsCache.delete(r.id);
    const parts = this.parts(r);
    ensure(parts.length >= r.count);
    if (r.count === parts.length) return;
    r.count = parts.length;
    this.save(r);
  }
  seal(r: Recording, issue?: Recording['issue']) {
    this.partsCache.delete(r.id);
    const parts = this.parts(r);
    ensure(parts.length >= r.completed);
    r.count = parts.length;
    r.endedAt = Math.max(r.startedAt + 1, Date.parse(parts.at(-1)?.endedAt ?? '') || Date.now());
    r.issue = issue ?? (r.count ? undefined : 'empty');
    if (!r.count || issue === 'recovery') r.speech = 'failed';
    else if (r.completed === r.count) r.speech = r.failed?.length ? 'failed' : r.characters ? 'complete' : 'silent';
    else if (!r.incremental) r.speech = 'working';
    this.save(r);
  }
  file(r: Recording, index: number) {
    ensure(!r.deleting && Number.isSafeInteger(index) && index >= 0 && index < r.count);
    return join(this.path(r.id), this.parts(r)[index].name);
  }
  bytes(r: Recording, index: number) { return read(this.file(r, index), 1_048_576); }
  restart(r: Recording, locale: string) {
    ensure((r.completed < r.count || r.failed?.length) && (!r.completed || r.locale === locale));
    const next: Recording = { ...r, locale, speech: 'working', retryFailed: undefined, repairing: r.failed?.slice() };
    this.save(next);
    Object.assign(r, next);
  }
  speechFailure(r: Recording, state: 'unsupported' | 'failed' | 'missing') {
    r.speech = state;
    if (r.previous) {
      const { locale, completed, characters, speech } = r.previous;
      Object.assign(r, { locale, completed, characters, speech, previous: undefined, alternate: !r.alternate, retryFailed: true });
    }
    this.save(r);
  }
  skipFailedPart(r: Recording) {
    ensure(r.incremental && r.completed < r.count && !r.repairing?.length);
    const index = r.completed;
    const next: Recording = { ...r, completed: index + 1, failed: [...(r.failed ?? []), index] };
    if (next.note) {
      next.note.failed = [...(next.note.failed ?? []), index];
      enqueue(next.note);
    }
    if (r.endedAt && next.completed === next.count) next.speech = 'failed';
    this.save(next);
    Object.assign(r, next);
  }
  private textFile(r: Recording, index: number) {
    return this.file(r, index) + (r.alternate ? '.alt.json' : '.json');
  }
  private savedLines(r: Recording, index: number): RewindLine[] {
    const lines: RewindLine[] = JSON.parse(read(this.textFile(r, index), 384 * 1024).toString());
    ensure(Array.isArray(lines) && lines.length <= 1000);
    return lines.map(({ startMs, endMs, text }) => {
      ensure(Number.isSafeInteger(startMs) && Number.isSafeInteger(endMs) && typeof text === 'string');
      return { startMs, endMs, text };
    });
  }
  lines(r: Recording, index: number) {
    ensure(index >= 0 && index < r.completed && !r.deleting);
    return r.failed?.includes(index) ? [] : this.savedLines(r, index);
  }
  recoverLines(r: Recording) {
    const index = r.repairing?.[0] ?? r.completed;
    if (!r.incremental || !existsSync(this.textFile(r, index))) return false;
    this.storeLines(r, this.savedLines(r, index), true);
    return true;
  }
  storeLines(r: Recording, lines: RewindLine[], recovered = false) {
    const index = r.repairing?.[0] ?? r.completed;
    const part = this.parts(r)[index];
    const length = Date.parse(part.endedAt) - Date.parse(part.startedAt);
    const clean = lines.map(({ startMs, endMs, text }) => {
      ensure(Number.isSafeInteger(startMs) && Number.isSafeInteger(endMs) && typeof text === 'string');
      const start = Math.min(length, Math.max(0, startMs));
      return { startMs: start, endMs: Math.min(length, Math.max(start, endMs)), text };
    }).sort((a, b) => a.startMs - b.startMs);
    const characters = clean.reduce((sum, line) => sum + line.text.length, 0);
    ensure(clean.length <= 1000 && Buffer.byteLength(JSON.stringify(clean)) < 380 * 1024);
    if (!recovered) writeRewindSession(this.textFile(r, index), clean);
    const next = { ...r, characters: r.characters + characters };
    if (r.repairing?.length) {
      next.failed = r.failed?.filter(i => i !== index);
      next.repairing = r.repairing.slice(1);
      if (next.note && index >= (next.note.batch?.through ?? next.note.sent))
        next.note.failed = next.note.failed?.filter(i => i !== index);
    } else {
      next.completed++;
      enqueue(next.note);
    }
    if (next.endedAt && next.completed === next.count && !next.repairing?.length) {
      if (!next.characters && next.previous) return this.speechFailure(r, 'failed');
      next.speech = next.failed?.length ? 'failed' : next.characters ? 'complete' : 'silent';
      next.previous = undefined;
    }
    this.save(next);
    Object.assign(r, next);
  }
  page(r: Recording, offset: number): DevicePage {
    ensure(!r.deleting && Number.isSafeInteger(offset) && offset >= 0 && offset <= r.count);
    let unreadableText = false;
    const parts = this.parts(r).slice(offset, offset + 30).map(({ startedAt, endedAt }, i) => {
      const index = offset + i;
      let lines: RewindLine[] | undefined;
      if (index < r.completed) {
        try { lines = this.lines(r, index); } catch { unreadableText = true; }
      }
      return { index, startedAt, endedAt, lines };
    });
    return { item: snapshot(r), cloud: r.note?.cloud, summaries: r.summary?.volumes.flatMap(v => v.result ? [v.result] : []) ?? [], parts, unreadableText };
  }
  purge(r: Recording) {
    const path = this.path(r.id);
    this.partsCache.delete(r.id);
    if (r.audio || r.summary) {
      for (const name of readdirSync(path)) {
        if (name !== 'record.json') rmSync(join(path, name), { recursive: true, force: true });
      }
    } else {
      rmSync(path, { recursive: true, force: true });
      this.items.delete(r.id);
    }
  }
  bytesUsed() {
    let bytes = 0;
    for (const id of this.items.keys()) {
      const path = this.path(id);
      for (const name of readdirSync(path)) {
        const stat = lstatSync(join(path, name));
        if (stat.isFile()) bytes += stat.size;
      }
    }
    return bytes;
  }
}
