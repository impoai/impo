import { useEffect, useRef, useState } from "react";
import { useQuery } from "@tanstack/react-query";
import { ChevronLeft, ChevronRight, Download, ImageOff, ImageIcon, ZoomIn, ZoomOut } from "lucide-react";
import type { DeliveredFile } from "./api/types";
import { thumbnailSource } from "./image-preview";
import { sentFile } from "./sent-files";
import { useSession } from "./session";
import { Button, Dialog, DialogHeader, ErrorNotice, HStack, Loading, VStack } from "./ui";

export type ViewableImage = { fileId: string; name: string; sizeBytes?: number; alt?: string; title?: string; preview?: { fileId: string } };

export function useDeliveredImage(file: Pick<ViewableImage, "fileId" | "sizeBytes">, enabled: boolean) {
  const { api, account } = useSession();
  return useQuery({
    queryKey: ["delivered-image", account, file.fileId, file.sizeBytes],
    enabled,
    staleTime: Infinity,
    gcTime: 60_000,
    retry: false,
    queryFn: async ({ signal }) => {
      const local = sentFile(account, file.fileId);
      if (local && (file.sizeBytes === undefined || local.size === file.sizeBytes)) return local;
      const blob = await (await api.response(`/files/${encodeURIComponent(file.fileId)}`, { signal })).blob();
      signal.throwIfAborted();
      api.controller.signal.throwIfAborted();
      if (file.sizeBytes !== undefined && blob.size !== file.sizeBytes) throw new Error("The image download was incomplete. Try again.");
      return blob;
    },
  });
}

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

function Thumbnail({ file, index, total, open }: {
  file: DeliveredFile; index: number; total: number; open: () => void;
}) {
  const element = useRef<HTMLDivElement>(null);
  const [visible, setVisible] = useState(false);
  const [failedURL, setFailedURL] = useState<string>();
  useEffect(() => {
    const observer = new IntersectionObserver(([entry]) => {
      if (entry.isIntersecting) { setVisible(true); observer.disconnect(); }
    }, { rootMargin: "200px" });
    if (element.current) observer.observe(element.current);
    return () => observer.disconnect();
  }, []);
  const image = useDeliveredImage(thumbnailSource(file), visible);
  const url = useBlobURL(image.data);
  const failed = !!image.error || (!!url && url === failedURL);
  return <div ref={element} className="delivered-thumbnail">
    <Button label={`Open image ${index + 1} of ${total}: ${file.name}`} variant="secondary"
      onClick={open} style={{ width: 104, height: 104, padding: 0, overflow: "hidden", borderRadius: 12 }}>
      {url && !failed
        ? <img src={url} alt="" className="delivered-thumbnail-image" onError={() => setFailedURL(url)} />
        : <VStack vAlign="center" hAlign="center" gap={1} className="delivered-thumbnail-placeholder">
          {failed ? <ImageOff /> : <ImageIcon />}
          <small>{failed ? "View image" : image.isFetching ? "Loading…" : "Image"}</small>
        </VStack>}
    </Button>
  </div>;
}

function ImagePage({ file, zoomed, retryLabel }: { file: ViewableImage; zoomed: boolean; retryLabel: string }) {
  const image = useDeliveredImage(file, true);
  const url = useBlobURL(image.data);
  const preview = useDeliveredImage({ fileId: file.preview?.fileId ?? file.fileId }, !!file.preview && !image.data);
  const previewURL = useBlobURL(file.preview ? preview.data : undefined);
  const [failedURL, setFailedURL] = useState<string>();
  if (image.error) return <ErrorNotice error={image.error} retry={() => void image.refetch()} />;
  if (!url) return previewURL
    ? <img src={previewURL} alt={file.alt ?? file.name} className="delivered-full-image" draggable={false} />
    : <Loading label="Loading image…" />;
  if (failedURL === url) return <VStack hAlign="center" gap={3}>
    <ImageOff />
    <p>This image format cannot be previewed here.</p>
    <Button label={retryLabel} onClick={() => { setFailedURL(undefined); void image.refetch(); }} />
    <small>You can still download the original image.</small>
  </VStack>;
  return <img src={url} alt={file.alt ?? file.name} className={`delivered-full-image${zoomed ? " is-zoomed" : ""}`}
    draggable={false} onError={() => setFailedURL(url)} />;
}

export function ImageViewer({ files, initialIndex, close }: {
  files: ViewableImage[]; initialIndex: number; close: () => void;
}) {
  const [index, setIndex] = useState(initialIndex);
  const [zoomed, setZoomed] = useState(false);
  const touch = useRef<{ x: number; y: number } | null>(null);
  const file = files[Math.min(index, files.length - 1)];
  const image = useDeliveredImage(file, true);
  const go = (next: number) => { setIndex(Math.max(0, Math.min(files.length - 1, next))); setZoomed(false); };
  return <Dialog isOpen onOpenChange={(open) => !open && close()} variant="fullscreen"
    aria-label="Image viewer" onKeyDown={(event) => {
      if (event.key === "ArrowLeft") { event.preventDefault(); go(index - 1); }
      if (event.key === "ArrowRight") { event.preventDefault(); go(index + 1); }
    }}>
    <DialogHeader title={file.title ?? file.name} subtitle={`Image ${index + 1} of ${files.length}`} onOpenChange={(open) => !open && close()} />
    <div className={`delivered-image-stage${zoomed ? " is-zoomed" : ""}`} onTouchStart={(event) => {
      if (event.touches.length === 1 && !zoomed) touch.current = { x: event.touches[0].clientX, y: event.touches[0].clientY };
      else touch.current = null;
    }} onTouchEnd={(event) => {
      const start = touch.current; touch.current = null;
      const end = event.changedTouches[0];
      if (start && end && Math.abs(end.clientX - start.x) > 50 && Math.abs(end.clientY - start.y) < 80)
        go(index + (end.clientX < start.x ? 1 : -1));
    }}>
      <ImagePage key={file.fileId} file={file} zoomed={zoomed} retryLabel="Try again" />
    </div>
    <HStack padding={3} gap={3} hAlign="center" vAlign="center" wrap="wrap">
      <Button label="Previous image" icon={<ChevronLeft />} isIconOnly variant="ghost"
        isDisabled={index === 0} onClick={() => go(index - 1)} />
      <span aria-live="polite">{index + 1} / {files.length}</span>
      <Button label="Next image" icon={<ChevronRight />} isIconOnly variant="ghost"
        isDisabled={index === files.length - 1} onClick={() => go(index + 1)} />
      <Button label={zoomed ? "Fit image" : "Zoom in"} icon={zoomed ? <ZoomOut /> : <ZoomIn />}
        isIconOnly variant="ghost" onClick={() => setZoomed(!zoomed)} />
      <Button label="Download image" icon={<Download />} variant="secondary" isDisabled={!image.data}
        onClick={() => {
          if (!image.data) return;
          const url = URL.createObjectURL(image.data);
          const link = document.createElement("a"); link.href = url; link.download = file.name; link.click();
          setTimeout(() => URL.revokeObjectURL(url), 60_000);
        }} />
    </HStack>
  </Dialog>;
}

export function DeliveredImageGallery({ files }: { files: DeliveredFile[] }) {
  const [selected, setSelected] = useState<number | null>(null);
  if (!files.length) return null;
  return <>
    <div className="delivered-image-grid" role="group" aria-label={`${files.length} attached images`}>
      {files.map((file, index) => <Thumbnail key={file.fileId} file={file} index={index} total={files.length}
        open={() => setSelected(index)} />)}
    </div>
    {selected !== null && <ImageViewer files={files} initialIndex={selected} close={() => setSelected(null)} />}
  </>;
}
