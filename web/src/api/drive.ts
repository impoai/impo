import type { ImpoClient } from "./client";
import type { DeliveredFile } from "./types";

export type DriveAuthor = {
  kind: "member";
  userId: string | null;
  name: string;
  imageUrl: string | null;
  self: boolean;
};

export type DriveVersion = Omit<DeliveredFile, "schemaVersion"> & {
  id: string;
  number: number;
  baseVersionId: string | null;
  restoredFromVersionId?: string;
  merged?: { fromVersionId: string; keptBoth: number };
  sha256: string;
  author: DriveAuthor | null;
  impo: boolean;
  requestedBy: DriveAuthor | null;
  createdAt: string;
};

export type DriveFolder = { id: string; name: string; system?: "chatFiles" };

export type DriveItem = DriveFolder & {
  parentId: string | null;
  kind: "folder" | "file";
  source: "chat" | "drive" | "impo";
  sourceMessageId: string | null;
  createdBy: DriveAuthor | null;
  createdAt: string;
  updatedAt: string;
  canHide: boolean;
  currentVersion?: DriveVersion;
  versionCount?: number;
  childCount?: number;
};

export type DriveListing = { items: DriveItem[]; nextCursor: string | null; usage?: { bytes: number } };
export type DriveDetail = { item: DriveItem; path: DriveFolder[]; versions: DriveVersion[] };
export type DriveVersionReceipt = { item: DriveItem; version: DriveVersion; text?: string };
export type DriveSkill = { item: DriveItem; command: string; description: string };
export type DriveSkills = { folder: DriveItem; skills: DriveSkill[] };
export type DriveFilter = { kind?: "photo" | "file"; author?: string; fileId?: string };

export const driveKey = ["drive"] as const;
export const driveItemsKey = (parentId: string | null, filter: DriveFilter) =>
  [...driveKey, "list", parentId, filter] as const;
export const driveItemKey = (id: string) => [...driveKey, "item", id] as const;
export const driveSkillsKey = (scope: string) => [...driveKey, "skills", scope] as const;
const driveItemPath = (id: string) => `/drive/items/${encodeURIComponent(id)}`;

export function getDriveItems(api: ImpoClient, parentId: string | null, filter: DriveFilter, cursor: string | null, signal: AbortSignal) {
  const query = new URLSearchParams();
  if (parentId) query.set("parentId", parentId);
  if (filter.kind) query.set("kind", filter.kind);
  if (filter.author) query.set("author", filter.author);
  if (filter.fileId) query.set("fileId", filter.fileId);
  if (cursor) query.set("cursor", cursor);
  return api.get<DriveListing>(`/drive/items${query.size ? "?" + query : ""}`, signal);
}

export const getDriveItem = (api: ImpoClient, id: string, signal: AbortSignal) =>
  api.get<DriveDetail>(driveItemPath(id), signal);

export async function findDriveFile(api: ImpoClient, fileId: string, signal: AbortSignal) {
  const { items } = await getDriveItems(api, null, { fileId }, null, signal);
  const files = items.filter((item) => item.kind === "file");
  const match = files.find((item) => item.source === "chat") ?? files[0];
  if (!match) return;
  const detail = await getDriveItem(api, match.id, signal);
  if (detail.item.kind === "file") return detail;
}

export const getDriveSkills = (api: ImpoClient, signal: AbortSignal) =>
  api.get<DriveSkills>("/drive/skills", signal);

export const createDriveItem = (api: ImpoClient, item: { id: string; parentId: string | null } &
  ({ kind: "folder"; name: string } | { kind: "file"; attachmentId: string })) =>
  api.mutate<{ item: DriveItem }>("/drive/items", item);

export const createDriveDocument = (api: ImpoClient, item: { id: string; name: string; parentId: string | null; text: string }, signal: AbortSignal) =>
  api.mutate<{ item: DriveItem }>("/drive/items", { ...item, kind: "file" }, "POST", signal);

export const saveDriveText = (api: ImpoClient, itemId: string, input: { id: string; baseVersionId: string; text: string } &
  ({ baseSha256: string } | { replace: true }), signal: AbortSignal) =>
  api.mutate<DriveVersionReceipt>(`${driveItemPath(itemId)}/versions`, input, "POST", signal);

export const changeDriveItem = (api: ImpoClient, id: string, patch: { name: string } | { parentId: string | null }) =>
  api.mutate<{ item: DriveItem }>(driveItemPath(id), patch, "PATCH");

export const hideDriveItem = (api: ImpoClient, id: string) =>
  api.mutate<{ hidden: true }>(driveItemPath(id), {}, "DELETE");

export const undoDriveVersion = (
  api: ImpoClient, itemId: string, id: string, baseVersionId: string, fromVersionId: string,
) => api.mutate<{ item: DriveItem; version: DriveVersion }>(`${driveItemPath(itemId)}/versions`, {
  id, baseVersionId, fromVersionId,
});

export function validDriveName(value: string) {
  const name = value.trim();
  return name && [...name].length <= 200 && !/[\p{Cc}/\\]/u.test(name) ? name : undefined;
}

export const canHideDriveItem = (item: DriveItem) => item.canHide && !item.system &&
  (item.kind === "file" || (item.childCount ?? 0) === 0);

export const driveFile = (version: DriveVersion, name = version.name): DeliveredFile => ({
  schemaVersion: 1, fileId: version.fileId, name, mediaType: version.mediaType,
  sizeBytes: version.sizeBytes, preview: version.preview,
});

export const driveFolderURL = (id?: string) => id ? `/files/${encodeURIComponent(id)}` : "/files";

export function driveUploadId(fileId: string) {
  return /^upload_[\da-f]{8}(?:-[\da-f]{4}){3}-[\da-f]{12}$/i.test(fileId);
}

export const showInDriveURL = (fileId: string) => `/files?file=${encodeURIComponent(fileId)}`;
export const chatFilesURL = "/files?show=chatFiles";
