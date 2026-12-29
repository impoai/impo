import { useMessageFileAccess } from "./message-sync-view";
import { t } from "./i18n/runtime";
import { createContext, useContext, useEffect, useRef, useState, type ReactNode } from "react";
import { Spinner } from "@astryxdesign/core/Spinner";
import { useQuery } from "@tanstack/react-query";
import { ChevronLeft, ChevronRight, Download, FileVideo, Folder, MessageCircle, Maximize, Share2, ImageOff, ImageIcon, ZoomIn, ZoomOut } from "lucide-react";
import type { DeliveredFile } from "./api/types";
import { driveUploadId } from "./api/drive";
import { thumbnailSource } from "./image-preview";
import { canShareDeliveredImage, loadDeliveredFile, saveDeliveredFile, shareDeliveredImage } from "./chat-image-actions";
import { useSession } from "./session";
import { useNearScreen } from "./near-screen";
import { Button, Dialog, DialogHeader, ErrorNotice, HStack, Loading, VStack } from "./ui";
import { isDeliveredVideo } from "./delivered-images";
import { isVideoFile, videoDurationLabel } from "./video-rules";
import { streamLink, VideoActions, VideoMark, VideoPage } from "./ChatVideo";
import { loadFileStill, streamsVideo } from "./file-stills";
import { imageCodes, useImageCode } from "./image-code-scanner";
import { useImageCodeOpener } from "./ImageCodeDialog";

export type ViewableImage = { fileId: string; name: string; sizeBytes?: number; mediaType?: string; alt?: string; title?: string; detail?: string; entryKey?: string; messageId?: string; preview?: { fileId: string } };
type ViewableAnimation = { name: string; title?: string; render: (zoomed: boolean) => ReactNode };

export function useDeliveredImage(file: Pick<ViewableImage, "fileId" | "sizeBytes" | "messageId">, enabled: boolean) {
  const { api, account } = useSession();
  const guard = useMessageFileAccess(file.messageId);
  return useQuery({
    queryKey: ["delivered-image", account, file.fileId, file.sizeBytes],
    enabled,
    staleTime: Infinity,
    gcTime: 60_000,
    retry: false,
    queryFn: ({ signal }) => loadDeliveredFile(api, file, signal, guard(file.fileId)),
  });
}

export function useFileStill(file: DeliveredFile | undefined, enabled: boolean) {
  const { api, account } = useSession();
  const guard = useMessageFileAccess();
  const streams = !!file && streamsVideo(file);
  const preview = useDeliveredImage({ fileId: file?.preview?.fileId ?? "" }, enabled && !!file?.preview);
  const made = useQuery({
    queryKey: ["delivered-image", account, file?.fileId ?? "", "still"],
    enabled: enabled && !!file && (!file.preview || preview.isError),
    staleTime: Infinity,
    gcTime: 60_000,
    retry: false,
    queryFn: async ({ signal }) => {
      const access = guard(file!.fileId);
      try {
        return await loadFileStill(api, file!, signal, access);
      } catch (error) {
        if (!streams || signal.aborted || api.controller.signal.aborted) throw error;
        if (access && !await access()) throw error;
        return { stream: (await streamLink(api, file!.fileId, signal, false)).url };
      }
    },
  });
  const still = made.data;
  const image = useBlobURL(preview.data ?? (still && "image" in still ? still.image : undefined));
  const local = useBlobURL(still && "video" in still ? still.video : undefined);
  return { image, video: local ?? (still && "stream" in still ? still.stream : undefined), failed: made.isError };
}

export const ImageActionProgress = createContext<string | undefined>(undefined);

export function useBlobURL(blob: Blob | undefined) {
  const [url, setURL] = useState<string>();
  useEffect(() => {
    if (!blob) { setURL(undefined); return; }
    const next = URL.createObjectURL(blob);
    setURL(next);
    return () => URL.revokeObjectURL(next);
  }, [blob]);
  return url;
}

function Thumbnail({ file, index, total, open, scanCodes }: {
  file: DeliveredFile; index: number; total: number; open: () => void; scanCodes?: boolean;
}) {
  const element = useRef<HTMLDivElement>(null);
  const near = useNearScreen(element, 200);
  const [failedURL, setFailedURL] = useState<string>();
  const video = isDeliveredVideo(file);
  const source = video ? undefined : thumbnailSource(file);
  const still = useFileStill(video ? file : undefined, near);
  const image = useDeliveredImage(source || { fileId: "" }, near && !!source);
  const sourceId = source ? source.fileId : undefined;
  useEffect(() => {
    if (scanCodes && !video && sourceId && image.data) imageCodes.scan(file.fileId, sourceId, image.data);
  }, [scanCodes, video, image.data, file.fileId, sourceId]);
  const [kept, setKept] = useState<{ source?: string; blob: Blob }>();
  if (image.data && (kept?.blob !== image.data || kept?.source !== sourceId)) setKept({ source: sourceId, blob: image.data });
  const imageURL = useBlobURL(image.data ?? (kept && kept.source === sourceId ? kept.blob : undefined));
  const url = video ? still.image : imageURL;
  const [failedVideo, setFailedVideo] = useState<string>();
  const failed = !!image.error || (!!url && url === failedURL);
  const working = useContext(ImageActionProgress) === file.fileId;
  const label = video
    ? t("video.openVideoValueTotalName", { value: index + 1, total, duration: file.video ? videoDurationLabel(file.video.durationMs) : t("video.video"), name: file.name })
    : t("deliveredImageGallery.openImageValueTotalName", { value: index + 1, total, name: file.name });
  return <div ref={element} className="delivered-thumbnail" data-chat-image={video ? undefined : file.fileId}
    data-chat-file={video ? file.fileId : undefined} data-working={working || undefined}>
    <Button label={label} variant="secondary"
      onClick={open} style={{ width: 104, height: 104, padding: 0, overflow: "hidden", borderRadius: 12 }}>
      {url && !failed
        ? <img src={url} alt="" className="delivered-thumbnail-image" onError={() => setFailedURL(url)} />
        : still.video && still.video !== failedVideo
        ? <video src={`${still.video}#t=0.001`} className="delivered-thumbnail-image" muted playsInline preload="metadata" tabIndex={-1} aria-hidden="true"
          onError={() => setFailedVideo(still.video)} />
        : <VStack vAlign="center" hAlign="center" gap={1} className="delivered-thumbnail-placeholder">
          {video ? <FileVideo /> : failed ? <ImageOff /> : <ImageIcon />}
          <small>{video ? t("video.video") : failed ? t("momentsMedia.viewImage") : image.isFetching ? t("settings.loading") : t("momentsMedia.image")}</small>
        </VStack>}
    </Button>
    {video && <VideoMark durationMs={file.video?.durationMs} />}
    {working && <span className="delivered-thumbnail-progress"><Spinner size="sm" label={t("deliveredImageGallery.loadingImage")} /></span>}
  </div>;
}

function ImagePage({ file, zoomed, retryLabel, scanCodes }: { file: ViewableImage; zoomed: boolean; retryLabel: string; scanCodes?: boolean }) {
  const image = useDeliveredImage(file, true);
  useEffect(() => {
    if (scanCodes && image.data) imageCodes.scan(file.fileId, file.fileId, image.data, true);
  }, [scanCodes, image.data, file.fileId]);
  const url = useBlobURL(image.data);
  const [failedURL, setFailedURL] = useState<string>();
  const originalUndecodable = !!url && failedURL === url;
  const preview = useDeliveredImage({ fileId: file.preview?.fileId ?? file.fileId, messageId: file.messageId },
    !!file.preview && (!image.data || originalUndecodable));
  const previewURL = useBlobURL(file.preview ? preview.data : undefined);
  const [failedPreview, setFailedPreview] = useState<string>();
  const shownPreview = previewURL && previewURL !== failedPreview && <img src={previewURL} alt={file.alt ?? file.name}
    className="delivered-full-image" draggable={false} onError={() => setFailedPreview(previewURL)} />;
  if (image.error) return <VStack hAlign="center" gap={2}>
    {shownPreview}
    <ErrorNotice error={image.error} retry={() => void image.refetch()} />
  </VStack>;
  if (!url) return shownPreview
    ? shownPreview
    : <Loading label={t("deliveredImageGallery.loadingImage")} />;
  if (originalUndecodable) return <VStack hAlign="center" gap={3}>
    {shownPreview || <ImageOff />}
    <p>{t("deliveredImageGallery.thisImageFormatCannotBe")}</p>
    <Button label={retryLabel} onClick={() => { setFailedURL(undefined); void image.refetch(); }} />
    <small>{t("deliveredImageGallery.youCanStillDownloadOriginal")}</small>
  </VStack>;
  return <img src={url} alt={file.alt ?? file.name} className={`delivered-full-image${zoomed ? " is-zoomed" : ""}`}
    draggable={false} onError={() => setFailedURL(url)} />;
}

function OriginalAction({ file }: { file: ViewableImage }) {
  const image = useDeliveredImage(file, true);
  const guard = useMessageFileAccess(file.messageId);
  const [error, setError] = useState<unknown>();
  const sharing = !!image.data && canShareDeliveredImage(image.data, file.name, file.mediaType);
  return <>
    <Button label={sharing ? t("messageActionSurface.share") : t("groupInvite.downloadImage")}
      icon={sharing ? <Share2 /> : <Download />} variant="secondary" isDisabled={!image.data}
      clickAction={async () => {
        if (!image.data) return;
        setError(undefined);
        try {
          const access = guard(file.fileId);
          if (access && !await access()) return;
          if (sharing) await shareDeliveredImage(image.data, file.name, file.mediaType);
          else saveDeliveredFile(image.data, file.name);
        } catch (error) { setError(error); }
      }} />
    {!!error && <ErrorNotice error={error} />}
  </>;
}

type ViewerFile = ViewableImage | ViewableAnimation;
const fileKey = (file: ViewerFile | undefined) => file && ("fileId" in file ? file.entryKey ?? file.fileId : file.name);

function NearbyPreview({ file }: { file: ViewableImage }) {
  const fileId = file.preview?.fileId;
  useDeliveredImage({ fileId: fileId ?? file.fileId, messageId: file.messageId }, !!fileId);
  return null;
}

export function ImageViewer({ files, initialIndex, close, onShowInChat, onShowInFiles, older, gapAt, readsCodes }: {
  files: ViewerFile[];
  initialIndex: number;
  close: () => void;
  readsCodes?: boolean;
  onShowInChat?: (file: ViewableImage) => void;
  onShowInFiles?: (id: string) => void;
  older?: { available: boolean; loading: boolean; firstRow?: string; error?: Error; load: () => void };
  gapAt?: (from: number, to: number) => { loading: boolean; failed: boolean; load: () => void } | undefined;
}) {
  const [selected, setSelected] = useState(() => fileKey(files[initialIndex]));
  const previousIndex = useRef(initialIndex);
  const found = files.findIndex((file) => fileKey(file) === selected);
  const index = found < 0 ? Math.min(previousIndex.current, files.length - 1) : found;
  const file = files[index];
  const key = fileKey(file);
  const playing = !!file && "fileId" in file && isVideoFile(file);
  const code = useImageCode(readsCodes && !playing && file && "fileId" in file ? file.fileId : undefined);
  const codes = useImageCodeOpener();
  const [zoomed, setZoomed] = useState(false);
  const touch = useRef<{ x: number; y: number } | null>(null);
  const requestedOlder = useRef<{ image: string; firstRow?: string; tries: number } | undefined>(undefined);
  const previousGap = gapAt?.(index, index - 1);
  const nextGap = gapAt?.(index, index + 1);
  const failedGap = [previousGap, nextGap].find((gap) => gap?.failed);
  useEffect(() => {
    if (!file) { close(); return; }
    previousIndex.current = index;
    if (found < 0) {
      setSelected(key);
      setZoomed(false);
    }
  }, [file, index, key, found, close]);
  useEffect(() => {
    if (index !== 0 || !key || !older?.available || older.loading || older.error || previousGap) return;
    const previous = requestedOlder.current;
    const tries = previous?.image === key ? previous.tries : 0;
    if (tries >= 3 || (previous?.image === key && previous.firstRow === older.firstRow)) return;
    requestedOlder.current = { image: key, firstRow: older.firstRow, tries: tries + 1 };
    older.load();
  }, [index, key, older, previousGap]);
  if (!file) return null;
  const go = (next: number) => {
    const gap = next < index ? previousGap : nextGap;
    if (gap) {
      if (!older?.loading) gap.load();
      return;
    }
    if (next < 0 && older?.available && !older.loading) {
      if (key) requestedOlder.current = { image: key, firstRow: older.firstRow, tries: 0 };
      older.load();
      return;
    }
    const target = files[Math.max(0, Math.min(files.length - 1, next))];
    setSelected(fileKey(target));
    setZoomed(false);
  };
  return <><Dialog isOpen onOpenChange={(open) => !open && close()} variant="fullscreen"
    aria-label={t("deliveredImageGallery.imageViewer")} onKeyDown={(event) => {
      if (event.target instanceof HTMLVideoElement) return;
      if (event.key === "ArrowLeft") { event.preventDefault(); go(index - 1); }
      if (event.key === "ArrowRight") { event.preventDefault(); go(index + 1); }
    }}>
    <DialogHeader title={file.title ?? file.name} subtitle={("detail" in file && file.detail) || (onShowInChat ? undefined : t("deliveredImageGallery.imageValueLength", { value: index + 1, length: files.length }))} onOpenChange={(open) => !open && close()} />
    <div className={`delivered-image-stage${zoomed ? " is-zoomed" : ""}`} onTouchStart={(event) => {
      if (event.touches.length === 1 && !zoomed && !(event.target instanceof HTMLVideoElement)) touch.current = { x: event.touches[0].clientX, y: event.touches[0].clientY };
      else touch.current = null;
    }} onTouchEnd={(event) => {
      const start = touch.current; touch.current = null;
      const end = event.changedTouches[0];
      if (start && end && Math.abs(end.clientX - start.x) > 50 && Math.abs(end.clientY - start.y) < 80)
        go(index + (end.clientX < start.x ? 1 : -1));
    }}>
      {"fileId" in file
        ? playing ? <VideoPage key={file.fileId} file={file} />
          : <ImagePage key={file.fileId} file={file} zoomed={zoomed} retryLabel={t("app.tryAgain")} scanCodes={readsCodes} />
        : file.render(zoomed)}
    </div>
    {onShowInChat && files.slice(Math.max(0, index - 2), index + 3).map((near) =>
      "fileId" in near && near !== file ? <NearbyPreview key={fileKey(near)} file={near} /> : null)}
    <HStack padding={3} gap={3} hAlign="center" vAlign="center" wrap="wrap">
      <Button label={t("deliveredImageGallery.previousImage")} icon={<ChevronLeft />} isIconOnly variant="ghost"
        isDisabled={index === 0 && !older?.available && !previousGap}
        isLoading={previousGap?.loading ?? (index === 0 && older?.loading)} onClick={() => go(index - 1)} />
      {!onShowInChat && <span aria-live="polite">{index + 1} / {files.length}</span>}
      <Button label={t("deliveredImageGallery.nextImage")} icon={<ChevronRight />} isIconOnly variant="ghost"
        isDisabled={index === files.length - 1 && !nextGap} isLoading={nextGap?.loading} onClick={() => go(index + 1)} />
      {!playing && <Button label={zoomed ? t("deliveredImageGallery.fitImage") : t("deliveredImageGallery.zoom")} icon={zoomed ? <ZoomOut /> : <ZoomIn />}
        isIconOnly variant="ghost" onClick={() => setZoomed(!zoomed)} />}
      {"fileId" in file && (playing ? <VideoActions key={key} file={file} /> : <OriginalAction key={key} file={file} />)}
      {code && <Button label={t("messageActionSurface.openQrCode")} icon={<Maximize />} variant="secondary"
        onClick={() => codes.open(code, close)} />}
      {"fileId" in file && onShowInChat && <Button label={t("deliveredImageGallery.showInChat")} icon={<MessageCircle />}
        variant="ghost" onClick={() => onShowInChat(file)} />}
      {"fileId" in file && onShowInFiles && driveUploadId(file.fileId) &&
        <Button label={t("drive.showInFiles")} tooltip={t("drive.showInFiles")} icon={<Folder />} isIconOnly variant="ghost" onClick={() => { close(); onShowInFiles(file.fileId); }} />}
      {index === 0 && older?.error && <ErrorNotice error={older.error} retry={older.load} />}
      {failedGap && <ErrorNotice error={t("deliveredImageGallery.photosCouldNotLoad")} retry={failedGap.load} />}
    </HStack>
  </Dialog>{codes.dialog}</>;
}

export type PersonPhoto = { name: string; url: string };

function PersonPhotoPage({ photo, zoomed }: { photo: PersonPhoto; zoomed: boolean }) {
  const [state, setState] = useState<"loading" | "shown" | "failed">("loading");
  if (state === "failed") return <VStack hAlign="center" gap={2}>
    <ImageOff />
    <ErrorNotice error={t("deliveredImageGallery.couldNotOpen")} retry={() => setState("loading")} />
  </VStack>;
  return <>
    {state === "loading" && <Loading label={t("deliveredImageGallery.loadingImage")} />}
    <img src={photo.url} alt={photo.name} className={`delivered-full-image${zoomed ? " is-zoomed" : ""}`} draggable={false}
      style={state === "loading" ? { display: "none" } : undefined}
      onLoad={() => setState("shown")} onError={() => setState("failed")} />
  </>;
}

export function PersonPhotoViewer({ photo, close }: { photo: PersonPhoto; close: () => void }) {
  return <ImageViewer key={photo.url} initialIndex={0} close={close} files={[{ name: photo.name,
    render: (zoomed) => <PersonPhotoPage photo={photo} zoomed={zoomed} /> }]} />;
}

export function DeliveredImageGallery({ files, onOpen, onShowInFiles, scanCodes }: {
  files: DeliveredFile[];
  onOpen?: (file: DeliveredFile) => void;
  onShowInFiles?: (id: string) => void;
  scanCodes?: boolean;
}) {
  const [selected, setSelected] = useState<number | null>(null);
  if (!files.length) return null;
  return <>
    <div className="delivered-image-grid" role="group" aria-label={t("deliveredImageGallery.count", { count: files.length })}>
      {files.map((file, index) => <Thumbnail key={file.fileId} file={file} index={index} total={files.length}
        open={() => onOpen ? onOpen(file) : setSelected(index)} scanCodes={scanCodes} />)}
    </div>
    {selected !== null && <ImageViewer files={files} initialIndex={selected} close={() => setSelected(null)} onShowInFiles={onShowInFiles} />}
  </>;
}
