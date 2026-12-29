import { t } from "./language";
import { createHash, randomUUID } from 'node:crypto';
import { existsSync, mkdirSync, openSync, closeSync, fsyncSync, readFileSync, renameSync, writeFileSync } from 'node:fs';
import { join, dirname } from 'node:path';

export const storageKey = (value: string) => createHash('sha256').update(value).digest('hex');
/** Flush before rename: execution must never start before its uncertainty receipt is durable. */
export function saveJSON(path: string, value: unknown) {
  mkdirSync(dirname(path), { recursive: true, mode: 0o700 });
  const temporary = `${path}.${randomUUID()}.tmp`;
  const fd = openSync(temporary, 'wx', 0o600);
  try { writeFileSync(fd, JSON.stringify(value)); fsyncSync(fd); } finally { closeSync(fd); }
  renameSync(temporary, path);
  if (process.platform !== 'win32') { const directory = openSync(dirname(path), 'r'); try { fsyncSync(directory); } finally { closeSync(directory); } }
}
export function readJSON<T>(path: string): T | undefined {
  if (!existsSync(path)) return undefined;
  return JSON.parse(readFileSync(path, 'utf8')) as T;
}
export interface Receipt { executionId: string; success: boolean; output?: unknown; error?: string }
export class Receipts {
  constructor(private readonly directory: string) {}
  private path(id: string) { return join(this.directory, `${storageKey(id)}.json`); }
  get(id: string) {
    const value = readJSON<Receipt>(this.path(id));
    if (value && (typeof value.executionId !== 'string' || typeof value.success !== 'boolean' || (value.success ? !('output' in value) : typeof value.error !== 'string'))) throw new Error(t("desktop.storage.invalidSavedDesktopReceiptExecution"));
    return value;
  }
  put(id: string, value: Receipt) { saveJSON(this.path(id), value); }
}
