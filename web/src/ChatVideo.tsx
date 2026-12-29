import { interfaceNumber, t } from "./i18n/runtime";
import { useEffect, useRef, useState } from "react";
import { CircleAlert, Download, FileVideo, Play, Share2, X } from "lucide-react";
import { Spinner } from "@astryxdesign/core/Spinner";
import { useQuery } from "@tanstack/react-query";
import type { ImpoClient } from "./api/client";
import type { Attachment } from "./attachments";
import { isComposerVideo } from "./composer-video";
import { keptDeliveredFile, loadDeliveredFile, saveDeliveredFile, shareDeliveredImage } from "./chat-image-actions";
import { playableBlob, streamsVideo } from "./file-stills";
import { useBlobURL, useDeliveredImage, type ViewableImage } from "./DeliveredImageGallery";
import { useMessageFileAccess } from "./message-sync-view";
import { useSession } from "./session";
import { Button, ErrorNotice, HStack, Loading, VStack } from "./ui";
import { freshStreamLink, parseStreamLink, videoDurationLabel, type VideoStreamLink } from "./video-rules";

const links = new Map<string, VideoStreamLink>();
const aborted = (error: unknown) => error instanceof DOMException && error.name === "AbortError";

export async function streamLink(api: ImpoClient, fileId: string, signal: AbortSignal, renew: boolean) {
  const key = `${api.scope}\n${fileId}`;
  const known = links.get(key);
  if (known && !renew && freshStreamLink(known)) return known;
  const link = parseStreamLink(await api.get<unknown>(`/files/${encodeURIComponent(fileId)}/stream`, signal));
  if (!link) throw new Error(t("video.couldNotPlay"));
  links.set(key, link);
  return link;
}

type VideoSource = { blob: Blob; url?: undefined } | { url: string; blob?: undefined };

async function videoSource(
  api: ImpoClient, file: Pick<ViewableImage, "fileId" | "sizeBytes" | "name" | "mediaType">, signal: AbortSignal, access: (() => Promise<boolean>) | undefined, renew: boolean,
): Promise<VideoSource> {
  api.controller.signal.throwIfAborted();
  if (access && !await access()) throw new DOMException("File access changed", "AbortError");
  const kept = await keptDeliveredFile(api, file);
  signal.throwIfAborted();
  if (kept) {
    if (access && !await access()) throw new DOMException("File access changed", "AbortError");
    return { blob: playableBlob(kept, file) };
  }
  if (!streamsVideo(file)) return { blob: playableBlob(await loadDeliveredFile(api, file, signal, access), file) };
  return { url: (await streamLink(api, file.fileId, signal, renew)).url };
}

export function VideoMark({ durationMs, compact = false }: { durationMs?: number; compact?: boolean }) {
  return <span className={`video-mark${compact ? " is-compact" : ""}`} aria-hidden="true">
    <Play />
    {durationMs !== undefined && <span>{videoDurationLabel(durationMs)}</span>}
  </span>;
}

export function VideoPage({ file }: { file: ViewableImage }) {
  const { api, account } = useSession();
  const guard = useMessageFileAccess(file.messageId);
  const player = useRef<HTMLVideoElement>(null);
  const resume = useRef<number | undefined>(undefined);
  const [renewals, setRenewals] = useState(0);
  const [failed, setFailed] = useState(false);
  const source = useQuery({
    queryKey: ["video-source", account, file.fileId, file.sizeBytes, renewals],
    staleTime: Infinity,
    gcTime: 0,
    retry: false,
    queryFn: ({ signal }) => videoSource(api, file, signal, guard(file.fileId), renewals > 0),
  });
  const blobURL = useBlobURL(source.data?.blob);
  const url = source.data?.url ?? blobURL;
  const poster = useDeliveredImage({ fileId: file.preview?.fileId ?? file.fileId, messageId: file.messageId }, !!file.preview);
  const posterURL = useBlobURL(file.preview ? poster.data : undefined);
  const posterWaiting = !!file.preview && !poster.isError && !posterURL;
  const renew = () => {
    resume.current = player.current?.currentTime || resume.current;
    setFailed(false);
    setRenewals((value) => value + 1);
  };
  if (source.error) return <VStack hAlign="center" gap={2}>
    {posterURL && <img src={posterURL} alt="" className="delivered-full-image" draggable={false} />}
    <ErrorNotice error={aborted(source.error) ? t("video.couldNotPlay") : source.error} retry={renew} />
  </VStack>;
  if (!url || posterWaiting) return posterURL
    ? <img src={posterURL} alt={file.alt ?? file.name} className="delivered-full-image" draggable={false} />
    : <Loading label={t("video.loading")} />;
  if (failed) return <VStack hAlign="center" gap={3}>
    {posterURL ? <img src={posterURL} alt="" className="delivered-full-image" draggable={false} /> : <FileVideo />}
    <p>{t("video.couldNotPlay")}</p>
    <Button label={t("app.tryAgain")} onClick={renew} />
    <small>{t("video.youCanStillDownload")}</small>
  </VStack>;
  return <video ref={player} key={url} className="delivered-full-video" src={url} poster={posterURL} controls autoPlay playsInline
    preload="metadata" aria-label={file.alt ?? file.name}
    onLoadedMetadata={(event) => {
      const at = resume.current;
      resume.current = undefined;
      if (at && Number.isFinite(at)) event.currentTarget.currentTime = at;
    }}
    onError={(event) => {
      const time = event.currentTarget.currentTime;
      if (time) resume.current = time;
      if (source.data?.url && renewals < 3) setRenewals((value) => value + 1);
      else setFailed(true);
    }} />;
}

export function canShareVideo(file: Pick<ViewableImage, "name" | "mediaType">) {
  return typeof navigator.share === "function" &&
    !!navigator.canShare?.({ files: [new File([], file.name, { type: file.mediaType || "video/mp4" })] });
}

export function VideoActions({ file }: { file: ViewableImage }) {
  const { api } = useSession();
  const guard = useMessageFileAccess(file.messageId);
  const [busy, setBusy] = useState<"save" | "share">();
  const [error, setError] = useState<unknown>();
  const work = useRef<AbortController | undefined>(undefined);
  useEffect(() => () => work.current?.abort(), []);
  const run = async (share: boolean) => {
    if (work.current) return;
    const controller = new AbortController();
    work.current = controller;
    setBusy(share ? "share" : "save");
    setError(undefined);
    try {
      const blob = await loadDeliveredFile(api, file, controller.signal, guard(file.fileId));
      if (share) await shareDeliveredImage(blob, file.name, file.mediaType);
      else saveDeliveredFile(blob, file.name);
    } catch (error) {
      if (!controller.signal.aborted && !aborted(error)) setError(error);
    } finally {
      if (work.current === controller) work.current = undefined;
      if (!controller.signal.aborted) setBusy(undefined);
    }
  };
  return <>
    {canShareVideo(file) && <Button label={t("messageActionSurface.share")} icon={<Share2 />} variant="secondary"
      isLoading={busy === "share"} isDisabled={!!busy} onClick={() => void run(true)} />}
    <Button label={t("content.download")} icon={<Download />} variant="secondary"
      isLoading={busy === "save"} isDisabled={!!busy} onClick={() => void run(false)} />
    {!!error && <ErrorNotice error={t("video.downloadFailed")} />}
  </>;
}

const percent = (share: number) => interfaceNumber(share, { style: "percent", maximumFractionDigits: 0 });

export function ComposerVideoStatus({ files }: { files: readonly Attachment[] }) {
  const videos = files.filter((attachment) => isComposerVideo(attachment.file));
  const stopped = videos.find((attachment) => attachment.status === "failed");
  if (stopped) return <VStack className="notice error" gap={1} role="alert">
    <strong>{t("video.cannotSend")}</strong>
    <p>{stopped.error}</p>
    <p>{t("video.removeToSend")}</p>
  </VStack>;
  const preparing = videos.find((attachment) => attachment.status === "preparing" && attachment.progress !== undefined) ??
    videos.find((attachment) => attachment.status === "preparing");
  if (!preparing && !videos.some((attachment) => attachment.status === "uploading")) return null;
  return <small className="muted composer-video-status">
    {!preparing ? t("video.uploading") : preparing.progress === undefined ? t("video.reading")
      : t("video.preparingProgress", { percent: percent(preparing.progress) })}
  </small>;
}

export function ComposerVideoTile({ attachment, removeDisabled, onRetry, onRemove }: {
  attachment: Attachment;
  removeDisabled: boolean;
  onRetry: () => void;
  onRemove: () => void;
}) {
  const { file, status, poster, video, progress, refused } = attachment;
  const url = useBlobURL(poster?.blob);
  const root = useRef<HTMLElement>(null);
  useEffect(() => {
    const row = root.current?.parentElement;
    if (row) row.scrollLeft = getComputedStyle(row).direction === "rtl" ? -row.scrollWidth : row.scrollWidth;
  }, []);
  const label = t("video.videoName", { name: file.name });
  return <HStack ref={root} className="composer-image" gap={1} vAlign="center">
    <VStack className="composer-thumbnail" data-state={status} hAlign="center" vAlign="center">
      {url ? <img src={url} alt={label} /> : <FileVideo role="img" aria-label={label} />}
      {video && status === "ready" && <VideoMark durationMs={video.durationMs} compact />}
      {status !== "ready" && <VStack className="composer-thumbnail-state" hAlign="center" vAlign="center" gap={1}>
        {status === "failed" ? <CircleAlert role="img" aria-label={refused ? t("video.cannotSend") : t("composerAttachments.uploadFailed")} />
          : <Spinner size="sm" shade="onMedia" aria-label={status === "preparing" ? t("video.preparing") : t("composerAttachments.uploading")} />}
        {status === "preparing" && progress !== undefined && <small className="composer-video-progress">{percent(progress)}</small>}
      </VStack>}
      <Button label={t("composerAttachments.removeName", { name: file.name })} isIconOnly icon={<X />} variant="ghost" size="sm"
        className="composer-thumbnail-remove" isDisabled={removeDisabled} onClick={onRemove} />
    </VStack>
    {status === "failed" && !refused && <Button label={t("app.retry")} aria-label={t("composerAttachments.retryName", { name: file.name })}
      tooltip={attachment.error} size="sm" onClick={onRetry} />}
  </HStack>;
}
