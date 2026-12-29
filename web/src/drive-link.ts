import { driveFile, driveFolderURL, type DriveItem, type DriveVersion } from "./api/drive";

export type DriveLink = { itemId: string; versionId?: string };

const uuid = /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i;
const isDriveId = (value: string) => value.length === 36 && uuid.test(value);

export function parseDriveLink(address: unknown): DriveLink | undefined {
  if (typeof address !== "string") return undefined;
  const match = /^ai\.impo:\/\/files\/([^/?#]+)(?:\?([^#]*))?$/i.exec(address.trim());
  if (!match || !isDriveId(match[1])) return undefined;
  const itemId = match[1].toLowerCase();
  if (match[2] === undefined) return { itemId };
  const query = [...new URLSearchParams(match[2])];
  if (query.length !== 1 || query[0][0] !== "v" || !isDriveId(query[0][1])) return undefined;
  return { itemId, versionId: query[0][1].toLowerCase() };
}

export function driveLinksInMessage(message: ParentNode) {
  return driveLinkChoices(Array.from(message.querySelectorAll("[data-drive-link]"), (element) => ({
    address: element.getAttribute("data-drive-link"), label: element.textContent,
  })));
}

export function driveLinkChoices(links: Iterable<{ address: string | null; label: string | null }>) {
  const choices = new Map<string, { link: DriveLink; label: string }>();
  for (const { address, label } of links) {
    const link = parseDriveLink(address);
    if (link && !choices.has(link.itemId)) choices.set(link.itemId, { link, label: label?.trim() ?? "" });
  }
  return [...choices.values()];
}

export function driveItemLocation(item: Pick<DriveItem, "id" | "parentId">) {
  return driveFolderURL(item.parentId ?? undefined) + "?item=" + encodeURIComponent(item.id);
}

export function driveLinkTarget(link: DriveLink, item: DriveItem, versions: readonly DriveVersion[], showInFiles: boolean) {
  if (item.id !== link.itemId) return undefined;
  if (showInFiles) return { kind: "folder" as const, path: driveItemLocation(item) };
  if (item.kind === "folder")
    return link.versionId ? undefined : { kind: "folder" as const, path: driveFolderURL(item.id) };
  const current = item.currentVersion;
  const version = !link.versionId || current?.id === link.versionId
    ? current : versions.find(({ id }) => id === link.versionId);
  return version && { kind: "document" as const, file: driveFile(version, version === current ? item.name : version.name) };
}
