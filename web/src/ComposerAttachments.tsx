import { t } from "./i18n/runtime";
import { useEffect, useRef, useState, type RefObject } from "react";
import { AudioLines, Camera, CircleAlert, Image, Paperclip, Phone, Plus, SwitchCamera, X } from "lucide-react";
import type { LucideIcon } from "lucide-react";
import { Banner } from "@astryxdesign/core/Banner";
import { DropdownMenu, type DropdownMenuOption } from "@astryxdesign/core/DropdownMenu";
import { Spinner } from "@astryxdesign/core/Spinner";
import { useQuery } from "@tanstack/react-query";
import { Button, Dialog, DialogBody, DialogHeader, HStack, VStack } from "./ui";
import { cameraProblem, photoFileName, type CameraProblem } from "./camera";
import type { Attachment } from "./attachments";
import { composerThumbnail, isComposerImage } from "./composer-thumbnails";
import { isComposerVideo } from "./composer-video";
import { ComposerVideoTile } from "./ChatVideo";
import { useBlobURL } from "./DeliveredImageGallery";
import { FileTypeTile } from "./FileTypeTile";
import { macDesktop } from "./desktop-chrome";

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
      <DialogHeader title={t("chat.takePhoto")} onOpenChange={(value) => !value && onClose()} />
      <DialogBody className="camera-dialog">
        {problem ? (
          <Banner status="warning" title={problem.title} description={problem.description} collapsible={false}>
            {problem.retry && (
              <Button label={t("composerAttachments.tryCameraAgain")} variant="secondary" onClick={() => setAttempt((value) => value + 1)} />
            )}
          </Banner>
        ) : (
          <video ref={video} className="camera-preview" data-facing={facing} playsInline muted aria-label={t("composerAttachments.cameraPreview")} />
        )}
        <HStack gap={2} hAlign="center" vAlign="center">
          {cameras > 1 && !problem && (
            <Button
              label={t("composerAttachments.switchCamera")}
              isIconOnly
              icon={<SwitchCamera />}
              variant="secondary"
              onClick={() => setFacing((value) => (value === "user" ? "environment" : "user"))}
            />
          )}
          <Button
            label={t("composerAttachments.takePhoto")}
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
  const tiles: { label: string; Icon: LucideIcon; onClick: () => void; disabled?: boolean }[] = [
    { label: t("composerAttachments.camera"), Icon: Camera, onClick: onCamera, disabled },
    { label: t("composerAttachments.photos"), Icon: Image, onClick: onPhotos, disabled },
    { label: t("composerAttachments.files"), Icon: Paperclip, onClick: onFiles, disabled },
  ];
  if (onCall) tiles.push({ label: t("composerAttachments.call"), Icon: Phone, onClick: onCall });
  if (onLive) tiles.push({ label: t("composerAttachments.live"), Icon: AudioLines, onClick: onLive });
  return (
    <HStack
      ref={panelRef}
      className="attachment-panel"
      gap={2}
      role="group"
      aria-label={t("composerAttachments.addMessage")}
      onKeyDown={(event) => {
        if (event.key === "Escape") onEscape();
      }}
    >
      {tiles.map(({ label, Icon, onClick, disabled }) => (
        <Button key={label} className="attachment-panel-tile" label={label} variant="secondary" isDisabled={disabled} onClick={onClick}>
          <span className="attachment-panel-tile-content">
            <Icon aria-hidden="true" />
            {label}
          </span>
        </Button>
      ))}
    </HStack>
  );
}

export function AttachmentMenu({
  open,
  onOpenChange,
  isDisabled,
  attachDisabled,
  onCamera,
  onPhotos,
  onFiles,
  onCall,
  onLive,
}: {
  open: boolean;
  onOpenChange: (open: boolean) => void;
  isDisabled: boolean;
  attachDisabled: boolean;
  onCamera: () => void;
  onPhotos: () => void;
  onFiles: () => void;
  onCall?: () => void;
  onLive?: () => void;
}) {
  const label = t("chat.attach");
  const items: DropdownMenuOption[] = [
    { id: "camera", label: t("composerAttachments.camera"), icon: <Camera />, isDisabled: attachDisabled, onClick: onCamera },
    { id: "photos", label: t("composerAttachments.photos"), icon: <Image />, isDisabled: attachDisabled, onClick: onPhotos },
    { id: "files", label: t("composerAttachments.files"), icon: <Paperclip />, isDisabled: attachDisabled, onClick: onFiles },
  ];
  if (onCall || onLive) items.push({ type: "divider" });
  if (onCall) items.push({ id: "call", label: t("composerAttachments.call"), icon: <Phone />, onClick: onCall });
  if (onLive) items.push({ id: "live", label: t("composerAttachments.live"), icon: <AudioLines />, onClick: onLive });
  return (
    <DropdownMenu
      button={{
        label,
        isIconOnly: true,
        icon: <Plus className="composer-icon composer-attach-icon" strokeWidth={1.5} />,
        variant: "composer-attach",
        className: "composer-attach",
        isDisabled,
        ...(macDesktop ? ({ title: label } as object) : { tooltip: label }),
      }}
      hasChevron={false}
      placement="above"
      alignment="start"
      isMenuOpen={open}
      onOpenChange={onOpenChange}
      items={items}
    />
  );
}

type ComposerAttachmentProps = {
  attachment: Attachment;
  removeDisabled: boolean;
  onRetry: () => void;
  onRemove: () => void;
};

export function ComposerAttachment(props: ComposerAttachmentProps) {
  return isComposerVideo(props.attachment.file) ? <ComposerVideoTile {...props} /> : <ComposerFileTile {...props} />;
}

function ComposerFileTile({ attachment, removeDisabled, onRetry, onRemove }: ComposerAttachmentProps) {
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
      label={t("composerAttachments.removeName", { name: file.name })}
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
      label={t("app.retry")}
      aria-label={t("composerAttachments.retryName", { name: file.name })}
      tooltip={attachment.error}
      size="sm"
      onClick={onRetry}
    />
  );
  if (image && !thumbnail.error)
    return (
      <HStack ref={root} className="composer-image" gap={1} vAlign="center">
        <VStack className="composer-thumbnail" data-state={status} hAlign="center" vAlign="center">
          {url ? <img src={url} alt={t("composerAttachments.imageName", { name: file.name })} /> : <Image role="img" aria-label={t("composerAttachments.imageName", { name: file.name })} />}
          {status !== "ready" && (
            <VStack className="composer-thumbnail-state" hAlign="center" vAlign="center">
              {status === "failed" ? (
                <CircleAlert role="img" aria-label={t("composerAttachments.uploadFailed")} />
              ) : (
                <Spinner size="sm" shade="onMedia" aria-label={t("composerAttachments.uploading")} />
              )}
            </VStack>
          )}
          {remove}
        </VStack>
        {retry}
      </HStack>
    );
  return (
    <HStack ref={root} className="attachment" gap={1} vAlign="center" data-state={status}>
      <FileTypeTile name={file.name} mediaType={file.type} />
      <small title={status === "failed" ? attachment.error : undefined}>{file.name}</small>
      {status === "uploading" && <Spinner size="sm" aria-label={t("composerAttachments.uploading")} />}
      {status === "failed" && <CircleAlert className="attachment-failed" role="img" aria-label={t("composerAttachments.uploadFailed")} />}
      {retry}
      {remove}
    </HStack>
  );
}
