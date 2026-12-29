import { ApiError } from "./api/client";
import type { DriveAuthor, DriveFolder, DriveItem, DriveListing, DriveVersion } from "./api/drive";
import { formatChatFileSize } from "./file-types";
import { interfaceDate, interfaceLanguage, t } from "./i18n/runtime";

export const driveName = ({ name, system }: DriveFolder) => system === "chatFiles" ? t("drive.chatFiles") : name;
export const driveTitle = (group: boolean) => t(group ? "drive.groupTitle" : "drive.title");

export function driveDate(value: string, now = Date.now()) {
  const at = Date.parse(value);
  if (!Number.isFinite(at)) return undefined;
  const date = new Date(at);
  const today = new Date(now);
  if (at > now || date.toDateString() === today.toDateString()) {
    const minutes = Math.max(0, Math.floor((now - at) / 60_000));
    if (minutes === 0) return t("conversationList.justNow");
    const unit = (count: number, unit: "minute" | "hour") =>
      new Intl.NumberFormat(interfaceLanguage(), { style: "unit", unit, unitDisplay: "short" }).format(count);
    return minutes < 60 ? unit(minutes, "minute") : unit(Math.floor(minutes / 60), "hour");
  }
  const yesterday = new Date(now);
  yesterday.setDate(yesterday.getDate() - 1);
  if (date.toDateString() === yesterday.toDateString()) return t("messageTime.yesterday");
  return interfaceDate(at, date.getFullYear() === today.getFullYear()
    ? { month: "short", day: "numeric" } : { year: "numeric", month: "short", day: "numeric" });
}

export function driveAuthor(author: DriveAuthor | null, agent: string) {
  return author ? (author.self ? t("drive.me") : author.name) : agent;
}

export function driveRowDetail(item: DriveItem, agent: string) {
  if (item.system === "chatFiles") return t("drive.chatFilesHelp");
  const date = driveDate(item.updatedAt);
  if (item.kind === "folder") return [
    t("drive.itemCount", { count: item.childCount ?? 0 }), date,
  ].filter(Boolean).join(" · ");
  return [
    driveAuthor(item.createdBy, agent), date,
    item.currentVersion && formatChatFileSize(item.currentVersion.sizeBytes, interfaceLanguage()),
    (item.versionCount ?? 0) > 1 ? t("drive.versionInRow", { count: item.versionCount }) : undefined,
  ].filter(Boolean).join(" · ");
}

export function driveVersionAuthor(version: DriveVersion, agent: string) {
  const author = version.impo
    ? (version.requestedBy ? t("drive.agentFor", { agent, name: version.requestedBy.name }) : agent)
    : driveAuthor(version.author, agent);
  return [author, version.restoredFromVersionId ? t("drive.undid") : undefined, driveDate(version.createdAt),
    formatChatFileSize(version.sizeBytes, interfaceLanguage())]
    .filter(Boolean).join(" · ");
}

export function driveError(error: unknown) {
  if (error instanceof ApiError) {
    if (error.status === 409 && error.code === "drive_version_conflict") return t("drive.conflict");
    if (["author_only", "drive_system_folder", "drive_invalid_move", "drive_folder_not_empty", "not_found", "attachment_too_large"].includes(error.code))
      return error.message;
  }
  return t("drive.saveFailed");
}

export function uniqueDriveItems(pages: readonly DriveListing[]) {
  const items = new Map<string, DriveItem>();
  for (const page of pages)
    for (const item of page.items)
      if (!items.has(item.id)) items.set(item.id, item);
  return [...items.values()];
}
