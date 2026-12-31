import { t } from "./language";
import { createHash, randomUUID } from 'node:crypto';
import { closeSync, existsSync, fsyncSync, lstatSync, mkdirSync, openSync, readdirSync, readFileSync, renameSync, rmSync, unlinkSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { lstat, readdir } from 'node:fs/promises';

export interface RewindOwner { origin: string; account: string }
export interface RewindPartFile { name: string; sequence: number; startedAt: string; endedAt: string }
export interface RewindSession {
  version: 1; owner: RewindOwner; id: string; streamId: string;
  startedAt: number; plannedEndAt: number; timeZone: string;
  heardUntil?: number;
  ended?: { at: number; reason: 'manual' | 'duration' };
  endAccepted?: boolean;
  registrationPending?: boolean;
  recordFirst?: boolean;
  deferredStart?: boolean;
  blocked?: 'plan' | 'consent' | 'closed';
  recovered?: boolean;
  audioChoice?: 'keep' | 'delete';
  /** The Family the recording belongs to, pinned at start (contracts/family.md); absent for Personal. */
  ownerId?: string;
}
const uuid = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
const registrationWindowMs = 7 * 86_400_000 - 3_600_000;
export const partBytesLimit = 786_432;
export const digest = (bytes: Buffer | string) => createHash('sha256').update(bytes).digest('hex');
export const sameOwner = (a: RewindOwner, b: RewindOwner) => a.origin === b.origin && a.account === b.account;
function requireThat(value: unknown): asserts value { if (!value) throw new Error(t("desktop.rewindStore.rewindFilesThisMacAre")); }
function flushDirectory(path: string) { const fd = openSync(path, 'r'); try { fsyncSync(fd); } finally { closeSync(fd); } }

/** Flush the file before publication. A failed write never authorizes a network request. */
export function writeRewindSession(path: string, value: unknown) {
  const temporary = `${path}.${randomUUID()}.tmp`;
  let fd: number | undefined;
  try {
    fd = openSync(temporary, 'wx', 0o600); writeFileSync(fd, JSON.stringify(value)); fsyncSync(fd); closeSync(fd); fd = undefined;
    renameSync(temporary, path); flushDirectory(join(path, '..'));
  } finally {
    if (fd !== undefined) closeSync(fd);
    if (existsSync(temporary)) unlinkSync(temporary);
  }
}

/** The helper atomically publishes this filename only after finishing the AAC file. */
export function parsePartName(name: string): { sequence: number; startedAt: string; endedAt: string } | undefined {
  const match = /^part-(\d+)-(\d+)-(\d+)\.m4a$/.exec(name);
  if (!match) return;
  const sequence = Number(match[1]), start = Number(match[2]), end = Number(match[3]);
  if (!Number.isSafeInteger(sequence) || sequence < 1 || !Number.isSafeInteger(start) || !Number.isSafeInteger(end) || end <= start || !Number.isFinite(new Date(start).getTime()) || !Number.isFinite(new Date(end).getTime())) return;
  return { sequence, startedAt: new Date(start).toISOString(), endedAt: new Date(end).toISOString() };
}

export class RewindStore {
  constructor(readonly root: string, private readonly persist: (path: string, value: RewindSession) => void = writeRewindSession) {}
  ownerDirectory(owner: RewindOwner) {
    requireThat(owner.account && owner.account.length <= 256 && new URL(owner.origin).origin === owner.origin);
    return join(this.root, 'v1', digest(`${owner.origin}\n${owner.account}`));
  }
  path(owner: RewindOwner, id: string) { requireThat(uuid.test(id)); return join(this.ownerDirectory(owner), id); }
  async localBytes(owner: RewindOwner): Promise<number> {
    const directory = this.ownerDirectory(owner);
    let bytes = 0;
    for (const session of await readdir(directory, { withFileTypes: true }).catch(() => [])) {
      if (!session.isDirectory() || !uuid.test(session.name)) continue;
      const path = join(directory, session.name);
      for (const file of await readdir(path, { withFileTypes: true }).catch(() => [])) {
        if (!file.isFile()) continue;
        const info = await lstat(join(path, file.name)).catch(() => undefined);
        if (info?.isFile()) bytes += info.size;
      }
    }
    return bytes;
  }
  create(owner: RewindOwner, startedAt: number, plannedEndAt: number, timeZone: string,
    start?: { audioChoice?: 'keep' | 'delete' }): RewindSession {
    const session: RewindSession = { version: 1, owner: { ...owner }, id: randomUUID(), streamId: randomUUID(), startedAt, plannedEndAt, timeZone,
      ...(start ? { recordFirst: true, registrationPending: true, audioChoice: start.audioChoice } : {}) };
    mkdirSync(this.path(owner, session.id), { recursive: true, mode: 0o700 });
    this.save(session); return session;
  }
  private save(session: RewindSession) { this.persist(join(this.path(session.owner, session.id), 'session.json'), session); }
  read(owner: RewindOwner, id: string): RewindSession {
    const path = this.path(owner, id), file = join(path, 'session.json');
    requireThat(lstatSync(path).isDirectory() && lstatSync(file).isFile() && lstatSync(file).size <= 2_000_000);
    const m = JSON.parse(readFileSync(file, 'utf8'));
    requireThat(m && m.version === 1 && m.owner && sameOwner(owner, m.owner) && m.id === id && uuid.test(m.streamId) && Number.isFinite(m.startedAt) && Number.isFinite(m.plannedEndAt) && m.plannedEndAt > m.startedAt && typeof m.timeZone === 'string');
    requireThat(m.ownerId === undefined || (typeof m.ownerId === 'string' && uuid.test(m.ownerId)));
    requireThat(m.ended === undefined || (m.ended && Number.isFinite(m.ended.at) && ['manual', 'duration'].includes(m.ended.reason)));
    const within = (at: number) => Math.max(m.startedAt, Math.min(m.plannedEndAt, at));
    const earlierParts: number[] = Array.isArray(m.parts) ? m.parts.map((part: { endedAt?: unknown } | null) => Date.parse(String(part?.endedAt))).filter(Number.isFinite) : [];
    return {
      version: 1, owner: { ...owner }, id, streamId: m.streamId, startedAt: m.startedAt, plannedEndAt: m.plannedEndAt, timeZone: m.timeZone,
      heardUntil: within(Math.max(Number.isFinite(m.heardUntil) ? m.heardUntil : m.startedAt, ...earlierParts)),
      ...(m.ended ? { ended: { at: within(m.ended.at), reason: m.ended.reason } } : {}),
      ...(m.registrationPending === true ? { registrationPending: true } : {}),
      ...(m.recordFirst === true ? { recordFirst: true } : {}),
      ...(m.deferredStart === true ? { deferredStart: true } : {}),
      ...(m.blocked === 'plan' || m.blocked === 'consent' || m.blocked === 'closed' ? { blocked: m.blocked } : {}),
      ...(m.recovered === true ? { recovered: true } : {}),
      ...(m.audioChoice === 'keep' || m.audioChoice === 'delete' ? { audioChoice: m.audioChoice } : {}),
      ...(m.endAccepted === true ? { endAccepted: true } : {}), ...(m.ownerId ? { ownerId: m.ownerId } : {}),
    };
  }
  private update(session: RewindSession, change: (value: RewindSession) => void) {
    const value = this.read(session.owner, session.id); change(value); this.save(value); return value;
  }
  heard(session: RewindSession, at: number) {
    return this.update(session, value => { value.heardUntil = Math.max(value.heardUntil ?? value.startedAt, Math.min(value.plannedEndAt, at)); });
  }
  markRegistered(session: RewindSession) {
    return this.update(session, (value) => { delete value.registrationPending; delete value.audioChoice; });
  }
  defer(session: RewindSession) {
    return this.update(session, (value) => { value.deferredStart = true; });
  }
  splitUnsent(session: RewindSession, audioChoice: 'delete' | undefined, now: number): RewindSession | undefined {
    const parts = this.parts(session);
    const startedAt = Math.min(...parts.map(part => Date.parse(part.startedAt))), endedAt = Math.max(...parts.map(part => Date.parse(part.endedAt)));
    if (!parts.length || session.recovered || now >= endedAt + registrationWindowMs) return;
    const rest: RewindSession = {
      version: 1, owner: { ...session.owner }, id: randomUUID(), streamId: randomUUID(), startedAt, plannedEndAt: endedAt, timeZone: session.timeZone,
      heardUntil: endedAt, ended: { at: endedAt, reason: session.ended?.reason ?? 'manual' }, registrationPending: true, recordFirst: true, deferredStart: true, recovered: true,
      ...(audioChoice ? { audioChoice } : {}), ...(session.ownerId ? { ownerId: session.ownerId } : {}),
    };
    mkdirSync(this.path(rest.owner, rest.id), { recursive: true, mode: 0o700 });
    this.save(rest);
    for (const part of parts) renameSync(join(this.path(session.owner, session.id), part.name), join(this.path(rest.owner, rest.id), part.name));
    this.remove(session.owner, session.id);
    return rest;
  }
  retry(session: RewindSession) {
    return this.update(session, (value) => { delete value.recovered; });
  }
  block(session: RewindSession, reason: NonNullable<RewindSession['blocked']>) {
    return this.update(session, (value) => { value.blocked = reason; });
  }
  end(session: RewindSession, at: number, reason: 'manual' | 'duration') {
    return this.update(session, value => { value.ended ??= { at: Math.max(value.startedAt, Math.min(value.plannedEndAt, at)), reason }; });
  }
  ids(owner: RewindOwner): string[] {
    const path = this.ownerDirectory(owner);
    if (!existsSync(path)) return [];
    requireThat(lstatSync(path).isDirectory());
    return readdirSync(path).filter(name => uuid.test(name));
  }
  parts(session: RewindSession): RewindPartFile[] {
    const found: RewindPartFile[] = [];
    for (const name of readdirSync(this.path(session.owner, session.id))) {
      const parsed = parsePartName(name);
      if (parsed) found.push({ name, ...parsed });
    }
    return found.sort((a, b) => a.sequence - b.sequence);
  }
  audio(session: RewindSession, part: RewindPartFile) {
    const path = join(this.path(session.owner, session.id), part.name), size = lstatSync(path);
    requireThat(parsePartName(part.name) && size.isFile() && size.size > 0 && size.size <= partBytesLimit);
    return readFileSync(path);
  }
  removePart(session: RewindSession, part: RewindPartFile) {
    requireThat(parsePartName(part.name));
    rmSync(join(this.path(session.owner, session.id), part.name), { force: true });
  }
  dropAudio(session: RewindSession) {
    const path = this.path(session.owner, session.id);
    if (!existsSync(path)) return;
    for (const name of readdirSync(path)) if (name !== 'session.json') rmSync(join(path, name), { recursive: true, force: true });
  }
  remove(owner: RewindOwner, id: string) { rmSync(this.path(owner, id), { recursive: true, force: true }); }
}
