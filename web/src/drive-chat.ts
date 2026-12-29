import type { PendingCommand } from "./api/outbox";
import type { Part } from "./api/types";
import { parseDriveLink, type DriveLink } from "./drive-link";

export type DriveFileReference = DriveLink & { name?: string; change?: "created" | "edited" };
export type DriveChatDraft = { scope: string; file: DriveFileReference; quote?: string; toAgent: boolean };
export const driveFilePartType = "data-impo-drive-file";
export const driveFileUnavailable = "drive_file_unavailable";

export function readDriveFileReference(value: unknown): DriveFileReference | undefined {
  if (!value || typeof value !== "object") return;
  const { itemId, versionId, name, change } = value as Record<string, unknown>;
  if (typeof itemId !== "string") return;
  const link = parseDriveLink("ai.impo://files/" + itemId + (typeof versionId === "string" ? "?v=" + versionId : ""));
  if (!link || link.itemId !== itemId.toLowerCase()) return;
  return { ...link, ...(typeof name === "string" ? { name } : {}),
    ...(change === "created" || change === "edited" ? { change } : {}) };
}

export const driveFileIds = ({ itemId, versionId }: DriveFileReference) => ({ itemId, ...(versionId ? { versionId } : {}) });
export const driveFilePart = (file: DriveFileReference): Part => ({ type: driveFilePartType, data: file });
export const messageDriveFile = (parts?: readonly Part[]) =>
  parts?.flatMap((part) => part.type === driveFilePartType ? readDriveFileReference(part.data) ?? [] : []).at(-1);

export function withoutDriveFile(command: PendingCommand, clientMessageId: string, createdAt: string): PendingCommand {
  const { driveFile: _driveFile, clientContext, ...rest } = command.body;
  const context = clientContext && typeof clientContext === "object" && !Array.isArray(clientContext)
    ? Object.fromEntries(Object.entries(clientContext).filter(([key]) => key !== "file"))
    : clientContext;
  return {
    path: command.path, createdAt, preserveComposer: true,
    body: { ...rest, ...(context ? { clientContext: context } : {}), clientMessageId },
    parts: command.parts?.filter((part) => part.type !== driveFilePartType),
    ...(command.voice ? { voice: command.voice } : {}),
    replacesFileRefusal: String(command.body.clientMessageId),
  };
}
