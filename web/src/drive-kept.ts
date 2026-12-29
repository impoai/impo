import type { DriveDetail, DriveListing, DriveSkills } from "./api/drive";

const prefix = "impo:drive:";
const entryLimit = 24;

const driveStorageKey = (scope: string) => prefix + encodeURIComponent(scope) + ":pages";
export const keptSkillsKey = "skills";
type DriveSnapshot = DriveListing | DriveDetail | DriveSkills;

function readSnapshots(scope: string, storage: Storage) {
  const raw = storage.getItem(driveStorageKey(scope));
  const snapshots: unknown = raw ? JSON.parse(raw) : {};
  return snapshots && typeof snapshots === "object" && !Array.isArray(snapshots)
    ? snapshots as Record<string, DriveSnapshot>
    : {};
}

export function keptDrive<T extends DriveSnapshot>(scope: string, key: string): T | undefined {
  try { return readSnapshots(scope, localStorage)[key] as T | undefined; }
  catch { return undefined; }
}

export function keptDriveListItem(scope: string, id: string) {
  try {
    for (const entry of Object.values(readSnapshots(scope, localStorage)).reverse()) {
      if (!("items" in entry)) continue;
      const item = entry.items.find((item) => item.id === id);
      if (item) return item;
    }
  } catch {}
  return undefined;
}

export function keepDrive(scope: string, key: string, snapshot: DriveSnapshot) {
  try {
    const entries = readSnapshots(scope, localStorage);
    const skills = key === keptSkillsKey ? snapshot : entries[keptSkillsKey];
    delete entries[keptSkillsKey];
    delete entries[key];
    if (key !== keptSkillsKey) entries[key] = snapshot;
    const pages = Object.fromEntries(Object.entries(entries).slice(-entryLimit));
    if (skills) pages[keptSkillsKey] = skills;
    localStorage.setItem(driveStorageKey(scope), JSON.stringify(pages));
  } catch {}
}

export function forgetKeptDriveSkills(scope: string) {
  try {
    const entries = readSnapshots(scope, localStorage);
    delete entries[keptSkillsKey];
    localStorage.setItem(driveStorageKey(scope), JSON.stringify(entries));
  } catch {}
}

export function forgetDriveScope(scope: string, storage?: Storage) {
  try { (storage ?? localStorage).removeItem(driveStorageKey(scope)); }
  catch {}
}

export function pruneGroupDrives(account: string, owners: readonly string[]) {
  try {
    const allowed = new Set(owners.map((id) => driveStorageKey(`${account}~${id.toLowerCase()}`)));
    const groupPrefix = prefix + encodeURIComponent(account) + "~";
    for (const key of Object.keys(localStorage))
      if (key.startsWith(groupPrefix) && !allowed.has(key)) localStorage.removeItem(key);
  } catch {}
}

export function removeKeptDriveItem(scope: string, id: string) {
  try {
    const entries = readSnapshots(scope, localStorage);
    for (const [key, entry] of Object.entries(entries)) {
      if ("items" in entry) {
        entries[key] = { ...entry, items: entry.items.filter((item) => item.id !== id) };
      } else if ("skills" in entry) {
        if (entry.folder.id === id || entry.folder.parentId === id) delete entries[key];
        else entries[key] = { ...entry, skills: entry.skills.filter(({ item }) => item.id !== id) };
      } else if (entry.item.id === id) {
        delete entries[key];
      }
    }
    localStorage.setItem(driveStorageKey(scope), JSON.stringify(entries));
  } catch {}
}
