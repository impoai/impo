import { createContext, useContext, useEffect, useRef, useState } from "react";
import { Spinner } from "@astryxdesign/core/Spinner";
import { driveUploadId } from "./api/drive";
import type { DeliveredFile } from "./api/types";
import { showBrowserFile } from "./browser-file";
import { loadDeliveredFile, saveDeliveredFile } from "./chat-image-actions";
import { useFileStill } from "./DeliveredImageGallery";
import { DrivePreview } from "./DrivePreview";
import { hasPage, loadsWholeStill } from "./file-stills";
import { fileExtension, fileMediaType, fileType, formatChatFileSize } from "./file-types";
import { FileTypeTile } from "./FileTypeTile";
import { interfaceLanguage, t } from "./i18n/runtime";
import { useMessageFileAccess } from "./message-sync-view";
import { useNearScreen } from "./near-screen";
import { useSession } from "./session";
import { Button, ErrorNotice, HStack, VStack } from "./ui";

export const ChatFileCardActions = createContext<{
  canActivate: (keyboard: boolean) => boolean;
  downloadingFileId?: string;
}>({ canActivate: () => true });

const rasterMediaByExtension = new Map([
  ["png", "image/png"],
  ["jpg", "image/jpeg"],
  ["jpeg", "image/jpeg"],
  ["gif", "image/gif"],
  ["webp", "image/webp"],
  ["avif", "image/avif"],
  ["bmp", "image/bmp"],
  ["ico", "image/x-icon"],
  ["tif", "image/tiff"],
  ["tiff", "image/tiff"],
  ["heic", "image/heic"],
  ["heif", "image/heif"],
]);
const rasterMediaTypes = new Set([...rasterMediaByExtension.values(), "image/vnd.microsoft.icon"]);

const audioVideoMediaByExtension: Readonly<Record<string, string>> = {
  m4v: "video/mp4", mov: "video/quicktime", mkv: "video/x-matroska", mpg: "video/mpeg",
  mp3: "audio/mpeg", m4a: "audio/mp4", oga: "audio/ogg", opus: "audio/ogg", aif: "audio/aiff",
};

function browserMediaType(file: DeliveredFile) {
  const kind = fileType(file.name, file.mediaType).id;
  const extension = fileExtension(file.name);
  const mime = fileMediaType(file.mediaType);
  if (kind === "pdf") return "application/pdf";
  if (kind === "text" || kind === "code" ||
      (kind === "spreadsheet" && (["csv", "tsv"].includes(extension) ||
        ["text/csv", "text/tab-separated-values"].includes(mime)))) return "text/plain";
  if (kind === "image") return rasterMediaTypes.has(mime) ? mime : rasterMediaByExtension.get(extension);
  if (kind !== "audio" && kind !== "video") return;
  return mime.startsWith(kind + "/") ? mime : audioVideoMediaByExtension[extension] ?? `${kind}/${extension}`;
}

export function ChatFileCard({ file }: { file: DeliveredFile }) {
  const { api } = useSession();
  const guard = useMessageFileAccess();
  const { canActivate, downloadingFileId } = useContext(ChatFileCardActions);
  const element = useRef<HTMLDivElement>(null);
  const near = useNearScreen(element, 200);
  const paged = hasPage(file) && (!!file.preview || loadsWholeStill(file));
  const page = useFileStill(paged ? file : undefined, near);
  const active = useRef<AbortController>(undefined);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState(false);
  const [preview, setPreview] = useState<Blob>();
  const busy = loading || downloadingFileId === file.fileId;
  const size = Number.isSafeInteger(file.sizeBytes) && file.sizeBytes >= 0 ? formatChatFileSize(file.sizeBytes, interfaceLanguage()) : undefined;
  const openError = t("drive.openFailed", { name: file.name });

  useEffect(() => () => active.current?.abort(), []);

  async function open(keyboard: boolean) {
    if (active.current || busy || !canActivate(keyboard)) return;
    const mediaType = driveUploadId(file.fileId) ? undefined : browserMediaType(file);
    const inApp = !!driveUploadId(file.fileId) || mediaType === "application/pdf" || (!mediaType && !!window.impoDrivePreview);
    const controller = new AbortController();
    active.current = controller;
    setError(false);
    setLoading(true);

    let viewer: Window | undefined;
    try {
      if (mediaType && !inApp && !window.impoDesktop) {
        viewer = window.open("about:blank", "_blank") ?? undefined;
        if (!viewer) throw new Error(openError);
        viewer.opener = null;
      }
      const blob = await loadDeliveredFile(api, file, controller.signal, guard(file.fileId));
      if (inApp) setPreview(blob);
      else if (mediaType) showBrowserFile(blob, mediaType, viewer, openError);
      else saveDeliveredFile(blob, file.name);
    } catch {
      viewer?.close();
      if (!controller.signal.aborted && !api.controller.signal.aborted) setError(true);
    } finally {
      active.current = undefined;
      if (!controller.signal.aborted) setLoading(false);
    }
  }

  return <VStack ref={element} className="file-card" gap={2}>
    <Button label={size ? `${file.name}, ${size}` : file.name} variant="secondary" width="100%" className="fills-width"
      style={{ height: "auto", textAlign: "start" }} data-chat-file={file.fileId}
      onClick={(event) => void open(event.detail === 0)}>
      <VStack as="span" className="file-card-body">
      {paged && !page.failed && <VStack as="span" className="file-card-page" hAlign="center" vAlign="center" aria-hidden="true">
        {page.image ? <img src={page.image} alt="" /> : <Spinner size="sm" />}
      </VStack>}
      <HStack as="span" gap={3} vAlign="center" className="file-card-content">
        <FileTypeTile name={file.name} mediaType={file.mediaType} />
        <VStack as="span" gap={1} className="file-card-text">
          <strong className="file-card-name">{file.name}</strong>
          {size && <small className="muted">{size}</small>}
        </VStack>
        {busy && <Spinner size="sm" aria-label={t("settings.loading")} />}
      </HStack>
      </VStack>
    </Button>
    {error && <ErrorNotice error={openError} />}
    {preview && <DrivePreview file={file} initialBlob={preview} close={() => setPreview(undefined)} />}
  </VStack>;
}
