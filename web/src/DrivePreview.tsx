import { lazy, Suspense, useEffect, useMemo, useState } from "react";
import { Download, History, MessageCircle, Share2, Sparkles } from "lucide-react";
import { MoreMenu } from "@astryxdesign/core/MoreMenu";
import { driveFile, type DriveItem } from "./api/drive";
import { showBrowserFile } from "./browser-file";
import { fileExtension, fileMediaType } from "./file-types";
import { FileTypeTile } from "./FileTypeTile";
import { Markdown } from "./content";
import { ImageViewer, useBlobURL, useDeliveredImage } from "./DeliveredImageGallery";
import { isDeliveredImage } from "./delivered-images";
import { isVideoFile } from "./video-rules";
import type { DeliveredFile } from "./api/types";
import { driveReadDenied, useDriveItem } from "./drive-queries";
import { useDriveWriting } from "./drive-writing-view";
import { DriveEditor, DriveWriteStatus, driveEditorReference, useDriveChatDraft } from "./DriveWritingViews";
import { DriveVersions } from "./DriveDialogs";
import {
  driveBase, driveTextBytes, driveTextCharacters, driveUnsaved, readDriveText, writeInProgress, type DriveEditorSeed,
} from "./drive-writing";
import { useSession } from "./session";
import { t } from "./i18n/runtime";
import { Button, Dialog, DialogBody, DialogFooter, DialogHeader, ErrorNotice, Loading, VStack } from "./ui";

const DrivePdf = lazy(() => import("./DrivePdf"));

declare global {
  interface Window {
    impoDrivePreview?: {
      show(name: string, bytes: ArrayBuffer): Promise<void>;
      close(): Promise<void>;
    };
  }
}

function documentKind(file: DeliveredFile) {
  const type = file.mediaType.split(";")[0]?.trim().toLowerCase();
  const ext = file.name.split(".").at(-1)?.toLowerCase() ?? "";
  if (type === "application/pdf" || ext === "pdf") return "pdf";
  if (type === "application/rtf" || type === "text/rtf" || ext === "rtf") return "other";
  if (type === "text/markdown" || ["md", "markdown"].includes(ext)) return "markdown";
  if (type === "text/html" || ["htm", "html"].includes(ext)) return file.sizeBytes <= 10 * 1024 * 1024 ? "html" : "other";
  if (type?.startsWith("text/") || type === "application/json" ||
    ["txt", "csv", "tsv", "log", "json", "yaml", "yml", "js", "ts", "css", "xml", "py", "swift"].includes(ext)) return "text";
  return "other";
}

const officeExtension: Readonly<Record<string, string>> = {
  "application/msword": "doc", "application/vnd.ms-excel": "xls", "application/vnd.ms-powerpoint": "ppt",
  "application/vnd.openxmlformats-officedocument.wordprocessingml.document": "docx",
  "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet": "xlsx",
  "application/vnd.openxmlformats-officedocument.presentationml.presentation": "pptx",
  "application/rtf": "rtf", "text/rtf": "rtf", "application/zip": "zip",
};

function nativePreviewName(file: DeliveredFile) {
  const extension = fileExtension(file.name) ? undefined : officeExtension[fileMediaType(file.mediaType)];
  return extension ? `${file.name}.${extension}` : file.name;
}

function htmlPreview(html: string) {
  const template = document.createElement("template");
  template.innerHTML = html;
  for (const element of template.content.querySelectorAll("script, iframe, frame, frameset, link, base, meta, object, embed, form, template, noscript"))
    element.remove();
  for (const element of template.content.querySelectorAll("*"))
    for (const attribute of [...element.attributes]) {
      const name = attribute.localName.toLowerCase();
      if (name.startsWith("on") || ["href", "srcset", "ping", "action", "formaction", "srcdoc"].includes(name))
        element.removeAttributeNode(attribute);
    }
  return `<!doctype html><html><head><meta charset="utf-8"><meta http-equiv="Content-Security-Policy" content="default-src 'none'; img-src data:; font-src data:; style-src 'unsafe-inline'; base-uri 'none'; form-action 'none'"><meta name="referrer" content="no-referrer"></head><body>${template.innerHTML}</body></html>`;
}

function DocumentText({ text, kind, name }: { text: string; kind: "markdown" | "html" | "text"; name: string }) {
  const html = useMemo(() => kind === "html" ? htmlPreview(text) : undefined, [kind, text]);
  if (html !== undefined)
    return <iframe title={name} className="drive-document-frame" sandbox="" srcDoc={html} referrerPolicy="no-referrer" />;
  const shortened = text.length > driveTextCharacters;
  const cut = text.charCodeAt(driveTextCharacters - 1);
  const shown = shortened ? text.slice(0, cut >= 0xd800 && cut <= 0xdbff ? driveTextCharacters - 1 : driveTextCharacters) : text;
  return <VStack gap={3}>
    {kind === "markdown" ? <Markdown text={shown} /> : <pre className="drive-document-text">{shown}</pre>}
    {shortened && <small className="muted">{t("drive.previewShortened")}</small>}
  </VStack>;
}

function DriveDocument({ file: originalFile, item: opened, initialBlob, close }: {
  file: DeliveredFile; item?: DriveItem; initialBlob?: Blob; close: () => void;
}) {
  const { api } = useSession();
  const { entries, store } = useDriveWriting();
  const writing = opened && entries.find((entry) => entry.id === opened.id || entry.itemId === opened.id);
  const detail = useDriveItem(writing?.itemId ?? opened?.id);
  const gone = driveReadDenied(detail.error);
  const item = detail.data?.item ?? opened;
  const version = writing && item?.id !== writing.itemId ? undefined : item?.currentVersion;
  const saved = !gone && writing?.saved && (!version || writing.saved.version.number >= version.number) ? writing.saved : undefined;
  const displayedVersion = saved?.version ?? version;
  const file = displayedVersion ? driveFile(displayedVersion, item?.name ?? originalFile.name) : originalFile;
  const kind = documentKind(file);
  const textKind = kind === "markdown" || kind === "text";
  const initial = file.fileId === originalFile.fileId ? initialBlob : undefined;
  const query = useDeliveredImage(file, !initial && !gone);
  const blob = initial ?? query.data;
  const url = useBlobURL(blob);
  const [loaded, setLoaded] = useState<{ blob: Blob; text?: string; hash?: string }>();
  const [editing, setEditing] = useState<DriveEditorSeed>();
  const [versionsOpen, setVersionsOpen] = useState(false);
  const [historical, setHistorical] = useState<DeliveredFile>();
  const [nativeFailure, setNativeFailure] = useState(false);
  const [windowFailure, setWindowFailure] = useState(false);
  const towardChat = useDriveChatDraft(close);
  const unsaved = driveUnsaved(writing)?.text;
  const local = unsaved ?? saved?.text;
  const actual = loaded?.blob === blob ? loaded : undefined;
  const remoteText = !gone ? actual?.text : undefined;
  const exact = !gone && textKind && actual?.hash !== undefined && actual.hash === displayedVersion?.sha256;
  const editable = !!store && !!item && textKind && (writing?.draft !== undefined || unsaved !== undefined ||
    saved?.text !== undefined && saved.text.length <= driveTextCharacters || exact);
  const shareable = !gone && !!url;
  const original = useMemo(() => blob ? new File([blob], file.name, { type: file.mediaType }) : undefined,
    [blob, file.name, file.mediaType]);
  const nativeName = nativePreviewName(file);
  const native = kind === "other" && blob && blob.size <= 10 * 1024 * 1024 ? window.impoDrivePreview : undefined;
  const browserShare = !!original && typeof navigator.share === "function" &&
    typeof navigator.canShare === "function" && navigator.canShare({ files: [original] });
  useEffect(() => {
    if (!blob || gone || kind === "pdf" || kind === "other") return;
    let live = true;
    void (async () => {
      try {
        const bytes = await (textKind ? blob.slice(0, driveTextBytes + 1) : blob).arrayBuffer();
        const decoded = await readDriveText(bytes, textKind ? displayedVersion?.sha256 : undefined);
        if (live) setLoaded({ blob, ...decoded });
      } catch { if (live) setLoaded({ blob }); }
    })();
    return () => { live = false; };
  }, [blob, displayedVersion, gone, kind, textKind]);
  useEffect(() => {
    if (!native || !blob) return;
    let disposed = false;
    void (async () => {
      try {
        const bytes = await blob.arrayBuffer();
        if (!disposed) await native.show(nativeName, bytes);
      } catch {
        if (!disposed) setNativeFailure(true);
      }
    })();
    return () => {
      disposed = true;
      void native.close().catch(() => undefined);
    };
  }, [native, blob, nativeName]);

  function edit() {
    const text = writing?.draft ?? local ?? remoteText;
    if (!editable || !item || text === undefined) return;
    const base = writing && writeInProgress(writing) ? writing.base : displayedVersion && driveBase(displayedVersion);
    const seed = writing ?? { id: item.id, itemId: item.id, name: item.name, parentId: item.parentId,
      account: api.account, owner: api.owner?.toLowerCase() ?? "", base };
    setEditing({ entry: { ...seed, base, name: item.name, parentId: item.parentId }, text, after: driveUnsaved(writing)?.id });
  }

  function download() {
    if (!url) return;
    const link = document.createElement("a");
    link.href = url;
    link.download = file.name;
    link.click();
  }
  function openWindow() {
    if (!blob) return;
    setWindowFailure(false);
    try { showBrowserFile(blob, "application/pdf", undefined, t("drive.previewFailed")); }
    catch { setWindowFailure(true); }
  }
  function share() {
    if (original) void navigator.share({ files: [original] }).catch(() => undefined);
  }
  const fileActions = item && !gone;
  if (editing && store) return <DriveEditor seed={editing} store={store} current={version} close={() => setEditing(undefined)}
    chat={fileActions && displayedVersion ? {
      ask: towardChat.ask, comment: towardChat.comment,
      open: (quote, toAgent, entry) => towardChat.open({
        ...driveEditorReference(item, entry),
        versionId: writeInProgress(entry) || editing.after ? undefined : editing.entry.base?.versionId,
      }, toAgent, quote),
    } : undefined} />;
  if (historical) return <DriveDocument file={historical} close={() => setHistorical(undefined)} />;
  if (versionsOpen && item) return <DriveVersions item={item} visible close={() => setVersionsOpen(false)} open={setHistorical} />;
  const shownText = local ?? remoteText;
  return <Dialog isOpen onOpenChange={(open) => !open && close()} width="min(52rem, calc(100vw - var(--spacing-6)))">
    <DialogHeader title={file.name} onOpenChange={(open) => !open && close()} />
    <DialogBody className="drive-document">
      {writing && store && <DriveWriteStatus entry={writing} store={store} versions={detail.data?.versions} edit={edit} />}
      {gone && !writing?.recreated && <ErrorNotice error={t("driveWriting.fileGone")} />}
      {shownText !== undefined && (kind === "markdown" || kind === "text" || kind === "html")
        ? <DocumentText text={shownText} kind={kind} name={file.name} /> :
        gone ? null :
        !initial && query.error ? <ErrorNotice error={t("drive.openFailed", { name: file.name })} retry={() => void query.refetch()} /> :
        !blob ? <Loading /> :
        kind === "pdf" ? <Suspense fallback={<Loading />}><DrivePdf blob={blob} name={file.name} /></Suspense> :
        kind !== "other" ? actual ? <ErrorNotice error={t("drive.previewFailed")} /> : <Loading /> :
        <VStack className="empty" gap={5} hAlign="start">
          <FileTypeTile name={file.name} mediaType={file.mediaType} />
          <h2>{file.name}</h2>
          <p>{t(native && !nativeFailure ? "drive.nativePreview" : "drive.downloadToOpen")}</p>
          {fileActions && shareable && (!native || nativeFailure) &&
            <Button label={t("content.download")} icon={<Download />} variant="secondary" onClick={download} />}
        </VStack>}
      {windowFailure && <ErrorNotice error={t("drive.previewFailed")} />}
    </DialogBody>
    <DialogFooter wrap="wrap">
      {shareable && kind === "pdf" && <Button label={t("drive.openNewWindow")} variant="secondary" onClick={openWindow} />}
      {editable && writing?.draft === undefined && <Button label={t("driveWriting.edit")} variant="secondary" onClick={edit} />}
      {fileActions ? <MoreMenu label={t("drive.itemActions", { name: item.name })} variant="toolbar" items={[
        { label: towardChat.ask, icon: <Sparkles />, onClick: () => towardChat.open(driveEditorReference({ ...item, currentVersion: displayedVersion }, writing), true) },
        ...(towardChat.comment ? [{ label: t("driveWriting.comment"), icon: <MessageCircle />,
          onClick: () => towardChat.open(driveEditorReference({ ...item, currentVersion: displayedVersion }, writing), false) }] : []),
        { label: t("drive.versions"), icon: <History />, onClick: () => setVersionsOpen(true) },
        ...(shareable ? [
          ...(browserShare ? [{ label: t("messageActionSurface.share"), icon: <Share2 />, onClick: share }] : []),
          { label: t("content.download"), icon: <Download />, onClick: download },
        ] : []),
      ]} /> : <>
        {shareable && browserShare && <Button label={t("messageActionSurface.share")} icon={<Share2 />} variant="secondary" onClick={share} />}
        {shareable && <Button label={t("content.download")} icon={<Download />} variant="secondary" onClick={download} />}
      </>}
      <Button label={t("drive.done")} variant="ghost" onClick={close} />
    </DialogFooter>
  </Dialog>;
}

export function DrivePreview({ file, item, photos, initialBlob, close }: {
  file: DeliveredFile; item?: DriveItem; photos?: DeliveredFile[]; initialBlob?: Blob; close: () => void;
}) {
  if (isVideoFile(file)) return <ImageViewer key={file.fileId} files={[file]} initialIndex={0} close={close} />;
  if (!isDeliveredImage(file)) return <DriveDocument key={item?.id ?? file.fileId} file={file} item={item} initialBlob={initialBlob} close={close} />;
  const gallery = [...new Map((photos ?? []).map((photo) => [photo.fileId, photo])).values()];
  const index = gallery.findIndex((image) => image.fileId === file.fileId);
  return <ImageViewer key={file.fileId} files={index < 0 ? [file] : gallery} initialIndex={Math.max(0, index)} close={close} />;
}
