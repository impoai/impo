// Private device outbox. Every upload identity and receipt survives process death.
import { createHash, randomUUID } from 'node:crypto';
import { closeSync, existsSync, fsyncSync, lstatSync, mkdirSync, openSync, readdirSync, readFileSync, renameSync, rmdirSync, unlinkSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';

export interface RewindOwner { origin: string; account: string }
export interface RewindReceipt { status: 'accepted'; batchId: string; streamId: string; sequence: number }
export interface RewindPart {
  name: string; sequence: number; startedAt: string; endedAt: string;
  batchId: string; segmentId: string; bytes: number; sha256: string;
  receipt?: RewindReceipt;
  /** Only the authenticated batch_deleted business response may set this. */
  deleted?: true;
}
export interface RewindManifest {
  version: 1; owner: RewindOwner; id: string; streamId: string;
  startedAt: number; plannedEndAt: number; timeZone: string;
  registered: boolean; parts: RewindPart[];
  ended?: { at: number; reason: 'manual' | 'duration' };
  batchIds?: string[]; manifestAccepted?: boolean; endAccepted?: boolean;
  issue?: string;
  /** The Family the recording belongs to, pinned at start (contracts/family.md); absent for Personal. */
  ownerId?: string;
}
const uuid = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
export const digest = (bytes: Buffer | string) => createHash('sha256').update(bytes).digest('hex');
export const sameOwner = (a: RewindOwner, b: RewindOwner) => a.origin === b.origin && a.account === b.account;
function requireThat(value: unknown): asserts value { if (!value) throw new Error('Saved Rewind metadata is invalid; its files have been retained.'); }
function directory(path: string) {
  requireThat(!existsSync(path) || (lstatSync(path).isDirectory() && !lstatSync(path).isSymbolicLink()));
  mkdirSync(path, { recursive: true, mode: 0o700 });
  // Persist the namespace before any server call can acknowledge its identity.
  flushDirectory(join(path, '..'));
}
function flushDirectory(path: string) { const fd = openSync(path, 'r'); try { fsyncSync(fd); } finally { closeSync(fd); } }

/** Flush the file before publication. A failed write never authorizes a network request. */
export function writeRewindManifest(path: string, value: RewindManifest) {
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
export function matchingReceipt(value: unknown, manifest: RewindManifest, part: RewindPart): value is RewindReceipt {
  const receipt = value as RewindReceipt | null;
  return !!receipt && receipt.status === 'accepted' && receipt.batchId === part.batchId && receipt.streamId === manifest.streamId && receipt.sequence === part.sequence;
}

export class RewindStore {
  constructor(readonly root: string, private readonly persist = writeRewindManifest) {}
  ownerDirectory(owner: RewindOwner) {
    requireThat(owner.account && owner.account.length <= 256 && new URL(owner.origin).origin === owner.origin);
    return join(this.root, 'v1', digest(`${owner.origin}\n${owner.account}`));
  }
  path(owner: RewindOwner, id: string) { requireThat(uuid.test(id)); return join(this.ownerDirectory(owner), id); }
  create(owner: RewindOwner, startedAt: number, plannedEndAt: number, timeZone: string, ownerId?: string): RewindManifest {
    requireThat(ownerId === undefined || uuid.test(ownerId));
    const manifest: RewindManifest = { version: 1, owner: { ...owner }, id: randomUUID(), streamId: randomUUID(), startedAt, plannedEndAt, timeZone, registered: false, parts: [], ...(ownerId ? { ownerId } : {}) };
    for (const path of [this.root, join(this.root, 'v1'), this.ownerDirectory(owner), this.path(owner, manifest.id)]) directory(path);
    this.save(manifest); return manifest;
  }
  private save(manifest: RewindManifest) { this.persist(join(this.path(manifest.owner, manifest.id), 'session.json'), manifest); }
  read(owner: RewindOwner, id: string): RewindManifest {
    const path = this.path(owner, id), file = join(path, 'session.json');
    requireThat(lstatSync(path).isDirectory() && !lstatSync(path).isSymbolicLink() && lstatSync(file).isFile() && !lstatSync(file).isSymbolicLink() && lstatSync(file).size <= 2_000_000);
    const m: RewindManifest = JSON.parse(readFileSync(file, 'utf8'));
    requireThat(m.version === 1 && m.owner && sameOwner(owner, m.owner) && m.id === id && uuid.test(m.streamId) && Number.isFinite(m.startedAt) && Number.isFinite(m.plannedEndAt) && m.plannedEndAt > m.startedAt && typeof m.timeZone === 'string' && typeof m.registered === 'boolean' && Array.isArray(m.parts) && m.parts.length <= 3000);
    requireThat((m.manifestAccepted === undefined || typeof m.manifestAccepted === 'boolean') && (m.endAccepted === undefined || typeof m.endAccepted === 'boolean') && (m.issue === undefined || typeof m.issue === 'string') && (m.ownerId === undefined || (typeof m.ownerId === 'string' && uuid.test(m.ownerId))));
    requireThat(!m.ended || (Number.isFinite(m.ended.at) && m.ended.at >= m.startedAt && m.ended.at <= m.plannedEndAt && ['manual', 'duration'].includes(m.ended.reason)));
    const sequences = new Set<number>(), ids = new Set<string>();
    for (const p of m.parts) {
      const parsed = parsePartName(p.name);
      requireThat(parsed && parsed.sequence === p.sequence && parsed.startedAt === p.startedAt && parsed.endedAt === p.endedAt && uuid.test(p.batchId) && uuid.test(p.segmentId) && Number.isSafeInteger(p.bytes) && p.bytes >= 0 && /^[0-9a-f]{64}$/.test(p.sha256) && !sequences.has(p.sequence) && !ids.has(p.batchId));
      requireThat((p.receipt === undefined || matchingReceipt(p.receipt, m, p)) && (p.deleted === undefined || p.deleted === true));
      sequences.add(p.sequence); ids.add(p.batchId);
    }
    requireThat(m.batchIds === undefined || (Array.isArray(m.batchIds) && m.batchIds.length === ids.size && new Set(m.batchIds).size === ids.size && m.batchIds.every(id => ids.has(id))));
    return m;
  }
  update(owner: RewindOwner, id: string, change: (manifest: RewindManifest) => void) {
    const manifest = this.read(owner, id); change(manifest); this.save(manifest); return manifest;
  }
  list(owner: RewindOwner) {
    const path = this.ownerDirectory(owner);
    if (!existsSync(path)) return { sessions: [] as RewindManifest[], unreadable: 0 };
    requireThat(lstatSync(path).isDirectory() && !lstatSync(path).isSymbolicLink());
    const sessions: RewindManifest[] = []; let unreadable = 0;
    for (const name of readdirSync(path)) {
      try { sessions.push(this.read(owner, name)); } catch { unreadable++; }
    }
    return { sessions: sessions.sort((a, b) => a.startedAt - b.startedAt), unreadable };
  }
  legacyCount() { return existsSync(this.root) ? readdirSync(this.root).filter(name => uuid.test(name)).length : 0; }
  /** Empty helper directories are harmless; every other unrecognized file is preserved. */
  hasUnknown(manifest: RewindManifest): boolean {
    const path = this.path(manifest.owner, manifest.id);
    return readdirSync(path).some(name => {
      if (name === 'session.json' || manifest.parts.some(p => p.name === name)) return false;
      const child = join(path, name);
      return !(name === 'pending' && lstatSync(child).isDirectory() && !lstatSync(child).isSymbolicLink() && readdirSync(child).length === 0);
    });
  }
  seal(owner: RewindOwner, id: string) {
    let manifest = this.read(owner, id);
    const path = this.path(owner, id);
    for (const name of readdirSync(path).sort()) {
      const parsed = parsePartName(name); if (!parsed) continue;
      const file = join(path, name); requireThat(lstatSync(file).isFile() && !lstatSync(file).isSymbolicLink());
      const existing = manifest.parts.find(p => p.sequence === parsed.sequence);
      if (existing) { requireThat(existing.name === name); continue; }
      requireThat(manifest.batchIds === undefined && manifest.parts.length < 3000);
      requireThat(lstatSync(file).size <= 786_432);
      const fd = openSync(file, 'r');
      let bytes: Buffer;
      try { fsyncSync(fd); bytes = readFileSync(fd); } finally { closeSync(fd); }
      manifest.parts.push({ name, ...parsed, batchId: randomUUID(), segmentId: randomUUID(), bytes: bytes.length, sha256: digest(bytes) });
      manifest.parts.sort((a, b) => a.sequence - b.sequence);
      this.save(manifest);
    }
    if (manifest.ended && !manifest.batchIds && !this.hasUnknown(manifest)) {
      manifest.batchIds = manifest.parts.map(p => p.batchId).sort(); this.save(manifest);
    }
    return manifest;
  }
  close(owner: RewindOwner, id: string, at?: number, reason: 'manual' | 'duration' = 'manual') {
    const m = this.seal(owner, id);
    this.update(owner, id, value => {
      value.ended ??= { at: Math.max(value.startedAt, Math.min(value.plannedEndAt, at ?? Math.max(value.startedAt, ...m.parts.map(p => Date.parse(p.endedAt))))), reason };
    });
    return this.seal(owner, id);
  }
  audio(manifest: RewindManifest, part: RewindPart) {
    const path = join(this.path(manifest.owner, manifest.id), part.name);
    requireThat(lstatSync(path).isFile() && !lstatSync(path).isSymbolicLink() && lstatSync(path).size === part.bytes && part.bytes <= 786_432);
    const bytes = readFileSync(path); requireThat(bytes.length === part.bytes && digest(bytes) === part.sha256); return bytes;
  }
  acknowledge(manifest: RewindManifest, part: RewindPart, receipt: unknown, deleted = false) {
    requireThat(deleted || matchingReceipt(receipt, manifest, part));
    const saved = this.update(manifest.owner, manifest.id, value => {
      const current = value.parts.find(p => p.batchId === part.batchId); requireThat(current && current.sha256 === part.sha256);
      if (deleted) current.deleted = true; else current.receipt = receipt as RewindReceipt;
    });
    this.cleanup(saved);
  }
  /** Replays receipt-before-unlink safely; changed audio is retained even with an old receipt. */
  cleanup(manifest: RewindManifest) {
    for (const part of manifest.parts.filter(p => p.receipt || p.deleted)) {
      const path = join(this.path(manifest.owner, manifest.id), part.name);
      if (existsSync(path)) { this.audio(manifest, part); unlinkSync(path); }
    }
  }
  prune(manifest: RewindManifest) {
    if (!manifest.endAccepted || !manifest.batchIds || manifest.parts.some(p => !p.receipt && !p.deleted) || this.hasUnknown(manifest)) return;
    this.cleanup(manifest);
    const path = this.path(manifest.owner, manifest.id), pending = join(path, 'pending');
    if (existsSync(pending)) rmdirSync(pending);
    unlinkSync(join(path, 'session.json')); rmdirSync(path);
  }
}
