import { useState } from "react";
import { FileText, X } from "lucide-react";
import type { DriveFileReference } from "./drive-chat";
import { DriveReplyTarget } from "./DriveReplyTarget";
import { driveTitle } from "./drive-text";
import { t } from "./i18n/runtime";
import { useSession } from "./session";
import { Button, HStack } from "./ui";

export function DriveChatFile({ file, author, remove, readOnly }: {
  file: DriveFileReference; author?: string; remove?: () => void; readOnly?: boolean;
}) {
  const { api } = useSession();
  const [open, setOpen] = useState(false);
  const name = file.name || driveTitle(!!api.owner);
  const label = file.change === "created"
    ? author ? t("driveWriting.personStarted", { author, name }) : t("driveWriting.youStarted", { name })
    : file.change === "edited"
      ? author ? t("driveWriting.personChanged", { author, name }) : t("driveWriting.youChanged", { name })
      : name;
  return <HStack className={file.change ? "drive-change-line" : "drive-chat-file"} gap={1}
    vAlign="center" hAlign={file.change ? "center" : "start"}>
    <Button label={label} icon={file.change ? undefined : <FileText />} variant="secondary" size="sm"
      className="drive-reference-button" onClick={() => setOpen(true)}>
      <small className="drive-reference-label">{label}</small>
    </Button>
    {remove && <Button label={t("driveWriting.removeFile")} icon={<X />} isIconOnly variant="ghost" size="sm"
      isDisabled={readOnly} onClick={remove} />}
    {open && <DriveReplyTarget link={{ itemId: file.itemId }} showInFiles={false} close={() => setOpen(false)} />}
  </HStack>;
}
