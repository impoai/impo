import { useEffect, useRef, useState, type RefObject } from "react";
import { AudioLines, Camera, CircleAlert, FileText, Image, Phone, SwitchCamera, X } from "lucide-react";
import { Banner } from "@astryxdesign/core/Banner";
import { Spinner } from "@astryxdesign/core/Spinner";
import { useQuery } from "@tanstack/react-query";
import { Button, Dialog, DialogBody, DialogHeader, HStack, VStack } from "./ui";
import { cameraProblem, photoFileName, type CameraProblem } from "./camera";
import type { Attachment } from "./attachments";
import { composerThumbnail, isComposerImage } from "./composer-thumbnails";
import { useBlobURL } from "./DeliveredImageGallery";

/**
 * The composer's camera (docs/composer.md). A browser with getUserMedia shows a
 * live preview with a shutter; a touch browser without it hands over to the
 * system camera through a capture file input. Either way the photo becomes an
 * attachment that is sent only with the message.
 */
export function useComposerCamera(onPhoto: (file: File) => void) {
  const [open, setOpen] = useState(false);
  const capture = useRef<HTMLInputElement>(null);
  const start = () => {
    if (typeof navigator.mediaDevices?.getUserMedia === "function" && !window.matchMedia?.("(pointer: coarse)").matches)
      setOpen(true);
    else capture.current?.click();
  };
  const element = (
    <>
      <input
        ref={capture}
        hidden
        type="file"
        accept="image/*"
        capture="environment"
        onChange={(event) => {
          const file = event.target.files?.[0];
          if (file) onPhoto(file);
          event.target.value = "";
        }}
      />
      {open && (
        <CameraDialog
          onClose={() => setOpen(false)}
          onPhoto={(file) => {
            setOpen(false);
            onPhoto(file);
          }}
        />
      )}
    </>
  );
  return { start, element };
}

function CameraDialog({ onClose, onPhoto }: { onClose: () => void; onPhoto: (file: File) => void }) {
  const video = useRef<HTMLVideoElement>(null);
  const [problem, setProblem] = useState<CameraProblem>();
  const [ready, setReady] = useState(false);
  const [cameras, setCameras] = useState(0);
  const [facing, setFacing] = useState<"environment" | "user">("environment");
  const [attempt, setAttempt] = useState(0);

  useEffect(() => {
    let stream: MediaStream | undefined;
    let cancelled = false;
    setReady(false);
    setProblem(undefined);
    navigator.mediaDevices
      .getUserMedia({ video: { facingMode: facing }, audio: false })
      .then(async (media) => {
        if (cancelled) return media.getTracks().forEach((track) => track.stop());
        stream = media;
        if (video.current) {
          video.current.srcObject = media;
          await video.current.play().catch(() => {});
        }
        setReady(true);
        const devices = await navigator.mediaDevices.enumerateDevices().catch(() => []);
        if (!cancelled) setCameras(devices.filter((device) => device.kind === "videoinput").length);
      })
      .catch((error) => { if (!cancelled) setProblem(cameraProblem(error, !!window.impoDesktop)); });
    return () => {
      cancelled = true;
      stream?.getTracks().forEach((track) => track.stop());
    };
  }, [facing, attempt]);

  const shoot = () => {
    const source = video.current;
    if (!source || !source.videoWidth) return;
    const canvas = document.createElement("canvas");
    canvas.width = source.videoWidth;
    canvas.height = source.videoHeight;
    canvas.getContext("2d")?.drawImage(source, 0, 0);
    canvas.toBlob(
      (blob) => {
        if (blob) onPhoto(new File([blob], photoFileName(new Date()), { type: "image/jpeg" }));
      },
      "image/jpeg",
      0.9,
    );
  };

  return (
    <Dialog isOpen width={560} onOpenChange={(value) => !value && onClose()} purpose="info">
      <DialogHeader title="Take a photo" onOpenChange={(value) => !value && onClose()} />
      <DialogBody className="camera-dialog">
        {problem ? (
          <Banner status="warning" title={problem.title} description={problem.description} collapsible={false}>
            {problem.retry && (
              <Button label="Try camera again" variant="secondary" onClick={() => setAttempt((value) => value + 1)} />
            )}
          </Banner>
        ) : (
          <video ref={video} className="camera-preview" data-facing={facing} playsInline muted aria-label="Camera preview" />
        )}
        <HStack gap={2} hAlign="center" vAlign="center">
          {cameras > 1 && !problem && (
            <Button
              label="Switch camera"
              isIconOnly
              icon={<SwitchCamera />}
              variant="secondary"
              onClick={() => setFacing((value) => (value === "user" ? "environment" : "user"))}
            />
          )}
          <Button
            label="Take photo"
            icon={<Camera />}
            variant="primary"
            isDisabled={!ready || !!problem}
            onClick={shoot}
          />
        </HStack>
      </DialogBody>
    </Dialog>
  );
}

/** The + panel under the composer: Camera, Photos, Files, and Call and Live in Main Chat. */
export function AttachmentPanel({
  panelRef,
  disabled,
  onCamera,
  onPhotos,
  onFiles,
  onCall,
  onLive,
  onEscape,
}: {
  panelRef?: RefObject<HTMLDivElement | null>;
  disabled: boolean;
  onCamera: () => void;
  onPhotos: () => void;
  onFiles: () => void;
  onCall?: () => void;
  onLive?: () => void;
  onEscape: () => void;
}) {
  return (
    <div
      ref={panelRef}
      className="attachment-panel"
      role="group"
      aria-label="Add to message"
      onKeyDown={(event) => {
        if (event.key === "Escape") onEscape();
      }}
    >
      <Button label="Camera" icon={<Camera />} variant="secondary" isDisabled={disabled} onClick={onCamera} />
      <Button label="Photos" icon={<Image />} variant="secondary" isDisabled={disabled} onClick={onPhotos} />
      <Button label="Files" icon={<FileText />} variant="secondary" isDisabled={disabled} onClick={onFiles} />
      {onCall && <Button label="Call" icon={<Phone />} variant="secondary" onClick={onCall} />}
      {onLive && <Button label="Live" icon={<AudioLines />} variant="secondary" onClick={onLive} />}
    </div>
  );
}

export function ComposerAttachment({
  attachment,
  removeDisabled,
  onRetry,
  onRemove,
}: {
  attachment: Attachment;
  removeDisabled: boolean;
  onRetry: () => void;
  onRemove: () => void;
}) {
  const { file, status } = attachment;
  const image = isComposerImage(file);
  const pixelRatio = Math.min(Math.max(window.devicePixelRatio || 1, 1), 3);
  const thumbnail = useQuery({
    queryKey: ["composer-thumbnail", attachment.id, pixelRatio],
    enabled: image,
    staleTime: Infinity,
    gcTime: 60_000,
    retry: false,
    queryFn: () => composerThumbnail(file, pixelRatio),
  });
  const url = useBlobURL(thumbnail.data);
  const root = useRef<HTMLElement>(null);
  useEffect(() => {
    const row = root.current?.parentElement;
    if (row) row.scrollLeft = getComputedStyle(row).direction === "rtl" ? -row.scrollWidth : row.scrollWidth;
  }, []);
  const remove = (
    <Button
      label={`Remove ${file.name}`}
      isIconOnly
      icon={<X />}
      variant="ghost"
      size="sm"
      className={image && !thumbnail.error ? "composer-thumbnail-remove" : undefined}
      isDisabled={removeDisabled}
      onClick={onRemove}
    />
  );
  const retry = status === "failed" && (
    <Button
      label={image && !thumbnail.error ? "Retry" : "Retry upload"}
      aria-label={image && !thumbnail.error ? `Retry ${file.name}` : undefined}
      tooltip={image && !thumbnail.error ? attachment.error : undefined}
      size="sm"
      onClick={onRetry}
    />
  );
  if (image && !thumbnail.error)
    return (
      <HStack ref={root} className="composer-image" gap={1} vAlign="center">
        <VStack className="composer-thumbnail" data-state={status} hAlign="center" vAlign="center">
          {url ? <img src={url} alt={`Image, ${file.name}`} /> : <Image role="img" aria-label={`Image, ${file.name}`} />}
          {status !== "ready" && (
            <VStack className="composer-thumbnail-state" hAlign="center" vAlign="center">
              {status === "failed" ? (
                <CircleAlert role="img" aria-label="Upload failed" />
              ) : (
                <Spinner size="sm" shade="onMedia" aria-label="Uploading" />
              )}
            </VStack>
          )}
          {remove}
        </VStack>
        {retry}
      </HStack>
    );
  return (
    <HStack ref={root} className="attachment" gap={1} vAlign="center">
      <FileText />
      <small>
        {file.name} · {status === "uploading" ? "Uploading…" : status === "failed" ? attachment.error : "Ready"}
      </small>
      {retry}
      {remove}
    </HStack>
  );
}
