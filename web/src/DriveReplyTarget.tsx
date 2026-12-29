import { useEffect } from "react";
import { useNavigate } from "react-router";
import { driveLinkTarget, type DriveLink } from "./drive-link";
import { driveReadDenied, useDriveItem, useKeptDriveListItem } from "./drive-queries";
import { DrivePreview } from "./DrivePreview";
import { t } from "./i18n/runtime";
import { ChatFileMessage } from "./message-sync-view";
import { Button, HStack } from "./ui";

export function DriveReplyTarget({ link, showInFiles, close }: {
  link: DriveLink; showInFiles: boolean; close: () => void;
}) {
  const navigate = useNavigate();
  const query = useDriveItem(link.itemId);
  const kept = useKeptDriveListItem(link.itemId);
  const denied = driveReadDenied(query.error);
  const item = query.data?.item ?? kept;
  const target = !denied && item && driveLinkTarget(link, item, query.data?.versions ?? [], showInFiles);
  const folderPath = target && target.kind === "folder" ? target.path : undefined;
  const parents = query.data?.path;

  useEffect(() => {
    if (!folderPath || !item) return;
    const drivePath = showInFiles ? parents : [...(parents ?? []), item];
    navigate(folderPath, { state: { drivePath, fromDriveLink: true } });
    close();
  }, [close, folderPath, item, navigate, parents, showInFiles]);

  if (target && target.kind === "document") return (
    <ChatFileMessage.Provider value={undefined}>
      <DrivePreview file={target.file} item={link.versionId ? undefined : item} close={close} />
    </ChatFileMessage.Provider>
  );
  if (folderPath) return null;
  if (!denied && (query.error || query.isPaused)) return <HStack gap={2} vAlign="center">
    <small role="alert" className="reply-notice">{t("drive.loadFailed")}</small>
    <Button label={t("app.tryAgain")} size="sm" variant="ghost" onClick={() => void query.refetch()} />
  </HStack>;
  if (query.isFetching) return <small role="status" className="reply-notice">{t("settings.loading")}</small>;
  return <small role="alert" className="reply-notice">
    {t("drive.fileNotFound")}
  </small>;
}
