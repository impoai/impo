import type { DriveVersion } from "./api/drive";

export const driveTextBytes = 1024 * 1024;
export const driveTextCharacters = 200_000;
export const driveDraftInterval = 300;

const encoder = new TextEncoder();
export const driveTextSize = (text: string) => encoder.encode(text).length;
export const validDriveText = (text: string) =>
  !!text && !text.includes("\0") && !/\p{Surrogate}/u.test(text) && driveTextSize(text) <= driveTextBytes;

export async function driveTextHash(text: string) {
  const bytes = await crypto.subtle.digest("SHA-256", encoder.encode(text));
  return Array.from(new Uint8Array(bytes), (byte) => byte.toString(16).padStart(2, "0")).join("");
}

export async function readDriveText(bytes: ArrayBuffer, expectedHash?: string) {
  const text = new TextDecoder("utf-8", { ignoreBOM: true }).decode(bytes);
  if (!expectedHash || bytes.byteLength > driveTextBytes || text.length > driveTextCharacters) return { text };
  try {
    new TextDecoder("utf-8", { fatal: true }).decode(bytes);
    if (await driveTextHash(text) === expectedHash) return { text, hash: expectedHash };
  } catch {}
  return { text };
}

type Base = { versionId: string; sha256: string };
type Save = { id: string; text: string; replaceBase?: string };
type Refusal = { kind: "conflict" } | { kind: "rejected"; message?: string };
type Saved = { version: DriveVersion; text?: string; sentId: string; sentHash: string };
export type DriveWriting = {
  id: string;
  itemId: string;
  owner: string;
  account: string;
  parentId: string | null;
  name: string;
  base?: Base;
  draft?: string;
  pending?: Save;
  waiting?: Save;
  refused?: Refusal;
  saved?: Saved;
  recreated?: true;
};
export type DriveEditorSeed = { entry: DriveWriting; text: string; after?: string };

export const driveBase = (version: DriveVersion): Base => ({ versionId: version.id, sha256: version.sha256 });
export const driveUnsaved = (entry?: DriveWriting) => entry?.waiting ?? entry?.pending;
export const writeInProgress = (entry?: DriveWriting) => entry?.draft !== undefined || !!driveUnsaved(entry);

export function keepDriveDraft(entry: DriveWriting | undefined, seed: DriveEditorSeed, text: string): DriveWriting {
  const current = entry ?? seed.entry;
  if (writeInProgress(current)) return { ...current, draft: text };
  const saved = current.saved;
  return {
    ...current, name: seed.entry.name, parentId: seed.entry.parentId, draft: text,
    base: saved && seed.after === saved.sentId
      ? { versionId: saved.version.id, sha256: saved.sentHash }
      : seed.entry.base,
  };
}

export function finishDriveDraft(entry: DriveWriting, save: Save, textHash: string): DriveWriting {
  const current = { ...entry, draft: undefined };
  const latest = driveUnsaved(entry);
  if (!entry.refused && (latest ? latest.text === save.text : current.base?.sha256 === textHash || !save.text))
    return current;
  if (current.pending && !current.refused) return { ...current, waiting: save };
  return { ...current, pending: save, refused: undefined, waiting: undefined };
}

export function acceptDriveSave(entry: DriveWriting, version: DriveVersion, sentHash: string, verifiedText?: string): DriveWriting {
  const sent = entry.pending!;
  return {
    ...entry,
    base: entry.waiting || entry.draft !== undefined ? { versionId: version.id, sha256: sentHash } : driveBase(version),
    pending: entry.waiting, waiting: undefined,
    saved: { version, text: verifiedText, sentId: sent.id, sentHash },
  };
}

export function refuseDriveSave(entry: DriveWriting, refused: Refusal): DriveWriting {
  const pending = entry.waiting ?? entry.pending!;
  return { ...entry, pending: { id: pending.id, text: pending.text }, waiting: undefined, refused };
}

export function recreateDriveSave(entry: DriveWriting, itemId: string): DriveWriting {
  if (entry.base) return {
    ...entry, itemId, base: undefined, pending: entry.waiting ?? entry.pending, waiting: undefined,
    saved: undefined, recreated: true,
  };
  if (entry.parentId !== null) return { ...entry, itemId, parentId: null };
  return refuseDriveSave(entry, { kind: "rejected" });
}

export function discardDriveDraft(entry: DriveWriting, discardRefused: boolean): DriveWriting {
  const discarded = discardRefused && (entry.refused || !entry.base)
    ? { ...entry, pending: undefined, waiting: undefined, refused: undefined } : entry;
  return { ...discarded, draft: undefined };
}

export const driveDraftDue = (last: number, now: number) => now - last >= driveDraftInterval;
