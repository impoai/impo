import { useEffect, useId, useRef, useState, type KeyboardEvent, type PointerEvent, type ReactNode } from "react";
import { Slider } from "@astryxdesign/core/Slider";
import { Theme } from "@astryxdesign/core/theme";
import { impoTheme } from "./generated/impo";
import { t } from "./i18n/runtime";
import { ImageIcon } from "lucide-react";
import { Button, Dialog, EditBadge, HStack, VStack } from "./ui";
import {
  avatarCropRect,
  cropFrameCenter,
  encodeAvatarCrop,
  initialAvatarCrop,
  maxAvatarZoom,
  transformAvatarCrop,
  type AvatarCrop,
  type CropPoint,
  type ImageSize,
} from "./avatar-crop";

export function AvatarPhotoPicker({ disabled, onSave, picture, groupPicture = false }: {
  groupPicture?: boolean;
  disabled?: boolean;
  onSave: (jpeg: Blob) => Promise<void>;
  picture?: ReactNode;
}) {
  const input = useRef<HTMLInputElement>(null);
  const trigger = useRef<HTMLButtonElement>(null);
  const [photo, setPhoto] = useState<File>();
  const close = () => {
    setPhoto(undefined);
    requestAnimationFrame(() => trigger.current?.focus());
  };
  return (
    <>
      {picture && <Button label={t("avatarCrop.choosePhoto")} variant="ghost" className="edit-picture" isDisabled={disabled || !!photo}
        onClick={() => input.current?.click()}>
        <span className="edit-picture-frame">{picture}<EditBadge /></span>
      </Button>}
      <Button ref={trigger} label={t(groupPicture ? "groupPicture.chooseImage" : "avatarCrop.choosePhoto")} variant="ghost" icon={<ImageIcon />} isDisabled={disabled || !!photo}
        onClick={() => input.current?.click()} />
      <input ref={input} hidden type="file" accept="image/*" onChange={(event) => {
        const chosen = event.currentTarget.files?.[0];
        if (chosen) setPhoto(chosen);
        event.currentTarget.value = "";
      }} />
      {photo && <AvatarCropDialog groupPicture={groupPicture} photo={photo} onSave={onSave} onClose={close} />}
    </>
  );
}

const distance = (a: CropPoint, b: CropPoint) => Math.hypot(a.x - b.x, a.y - b.y);
const pointerPoint = ({ clientX, clientY }: { clientX: number; clientY: number }) => ({ x: clientX, y: clientY });
function gesture(points: Map<number, CropPoint>) {
  const [a, b] = points.values();
  if (!b) return { center: a!, spread: 1 };
  return {
    center: { x: (a!.x + b.x) / 2, y: (a!.y + b.y) / 2 },
    spread: Math.max(1, distance(a!, b)),
  };
}

function AvatarCropDialog({ photo, groupPicture, onSave, onClose }: {
  groupPicture: boolean;
  photo: File;
  onSave: (jpeg: Blob) => Promise<void>;
  onClose: () => void;
}) {
  const heading = useId();
  const instructions = useId();
  const frame = useRef<HTMLSpanElement>(null);
  const stage = useRef<HTMLDivElement>(null);
  const photoElement = useRef<HTMLImageElement>(null);
  const pointers = useRef(new Map<number, CropPoint>());
  const pointerType = useRef<string | undefined>(undefined);
  const tapStart = useRef<CropPoint | null>(null);
  const lastTap = useRef<{ point: CropPoint; at: number } | null>(null);
  const saving = useRef(false);
  const mounted = useRef(false);
  const [busy, setBusy] = useState(false);
  const [url, setURL] = useState<string>();
  const [image, setImage] = useState<ImageSize>();
  const [crop, setCrop] = useState<AvatarCrop>();
  const [frameSize, setFrameSize] = useState(0);
  const [error, setError] = useState<"load" | "save">();
  const maxZoom = image ? maxAvatarZoom(image, frameSize) : 1;

  useEffect(() => {
    mounted.current = true;
    const url = URL.createObjectURL(photo);
    setURL(url);
    return () => {
      mounted.current = false;
      URL.revokeObjectURL(url);
    };
  }, [photo]);
  useEffect(() => {
    const element = frame.current!;
    const observe = new ResizeObserver(([entry]) => setFrameSize(entry!.contentRect.width));
    observe.observe(element);
    return () => observe.disconnect();
  }, []);
  useEffect(() => {
    if (!image) return;
    setCrop((current) => current && current.zoom > maxZoom ? transformAvatarCrop(image, current, maxZoom, maxZoom) : current);
  }, [image, maxZoom]);

  useEffect(() => {
    const element = stage.current!;
    const wheel = (event: WheelEvent) => {
      event.preventDefault();
      if (!image || saving.current) return;
      const anchor = framePoint(pointerPoint(event));
      const delta = event.deltaY * (event.deltaMode === 1 ? 16 : event.deltaMode === 2 ? 120 : 1);
      const factor = Math.exp(-Math.max(-120, Math.min(delta, 120)) * 0.004);
      setCrop((current) => current && transformAvatarCrop(image, current, current.zoom * factor, maxZoom, anchor));
    };
    let pinchScale = 1;
    const beginPinch = (event: Event) => {
      event.preventDefault();
      pinchScale = 1;
    };
    const pinch = (event: Event) => {
      event.preventDefault();
      if (!image || saving.current) return;
      const { scale, clientX, clientY } = event as MouseEvent & { scale: number };
      if (!(scale > 0)) return;
      const anchor = Number.isFinite(clientX) && Number.isFinite(clientY) ? framePoint({ x: clientX, y: clientY }) : cropFrameCenter;
      const factor = scale / pinchScale;
      pinchScale = scale;
      setCrop((current) => current && transformAvatarCrop(image, current, current.zoom * factor, maxZoom, anchor));
    };
    element.addEventListener("wheel", wheel, { passive: false });
    element.addEventListener("gesturestart", beginPinch, { passive: false });
    element.addEventListener("gesturechange", pinch, { passive: false });
    return () => {
      element.removeEventListener("wheel", wheel);
      element.removeEventListener("gesturestart", beginPinch);
      element.removeEventListener("gesturechange", pinch);
    };
  }, [image, maxZoom]);

  function framePoint(point: CropPoint) {
    const rect = frame.current!.getBoundingClientRect();
    return rect.width ? { x: (point.x - rect.left) / rect.width, y: (point.y - rect.top) / rect.width } : cropFrameCenter;
  }
  function adjust(zoom: (value: number) => number, from = cropFrameCenter, to = from) {
    if (!image || saving.current) return;
    setCrop((current) => current && transformAvatarCrop(image, current, zoom(current.zoom), maxZoom, from, to));
  }
  function toggleZoom(point: CropPoint) {
    adjust((zoom) => zoom > 1 ? 1 : 2, framePoint(point));
  }
  function pointerDown(event: PointerEvent<HTMLDivElement>) {
    const points = pointers.current;
    if (event.button !== 0 || !crop || saving.current || points.size >= 2) return;
    pointerType.current = event.pointerType;
    const point = pointerPoint(event);
    event.currentTarget.setPointerCapture(event.pointerId);
    points.set(event.pointerId, point);
    tapStart.current = event.pointerType === "touch" && points.size === 1 ? point : null;
    if (points.size === 2) lastTap.current = null;
  }
  function pointerMove(event: PointerEvent<HTMLDivElement>) {
    const points = pointers.current;
    if (!points.has(event.pointerId)) return;
    const before = gesture(points);
    const point = pointerPoint(event);
    points.set(event.pointerId, point);
    const after = gesture(points);
    if (tapStart.current && distance(tapStart.current, point) > 12) tapStart.current = null;
    const factor = after.spread / before.spread;
    adjust((zoom) => zoom * factor, framePoint(before.center), framePoint(after.center));
  }
  function releasePointer(event: PointerEvent<HTMLDivElement>) {
    if (!pointers.current.delete(event.pointerId)) return;
    const point = pointerPoint(event);
    if (event.type === "pointerup" && tapStart.current && distance(tapStart.current, point) <= 12) {
      const at = performance.now();
      const previous = lastTap.current;
      if (previous && at - previous.at < 325 && distance(previous.point, point) < 24) {
        toggleZoom(point);
        lastTap.current = null;
      } else lastTap.current = { point, at };
    } else lastTap.current = null;
    tapStart.current = null;
  }

  async function confirm() {
    const element = photoElement.current;
    if (saving.current || !element || !crop) return;
    saving.current = true;
    setBusy(true);
    setError(undefined);
    try {
      const jpeg = await encodeAvatarCrop(element, crop, groupPicture);
      if (!mounted.current) return;
      await onSave(jpeg);
      if (mounted.current) onClose();
    } catch {
      if (mounted.current) setError("save");
    } finally {
      saving.current = false;
      if (mounted.current) setBusy(false);
    }
  }
  function keyboard(event: KeyboardEvent<HTMLDialogElement>) {
    if (event.altKey || event.metaKey || event.ctrlKey || event.nativeEvent.isComposing) return;
    const direction = ["ArrowLeft", "ArrowRight", "ArrowUp", "ArrowDown"].indexOf(event.key);
    if (direction >= 0 && (event.target as HTMLElement).closest('[role="slider"], input')) return;
    const target = event.target as HTMLElement;
    if (direction >= 0 && !target.closest('[role="slider"], input')) {
      event.preventDefault();
      const step = event.shiftKey ? 0.16 : 0.04;
      const x = direction === 0 ? -step : direction === 1 ? step : 0;
      const y = direction === 2 ? -step : direction === 3 ? step : 0;
      adjust((zoom) => zoom, cropFrameCenter, { x: 0.5 + x, y: 0.5 + y });
    } else if (["+", "=", "-"].includes(event.key)) {
      event.preventDefault();
      adjust((zoom) => zoom * (event.key === "-" ? 1 / 1.12 : 1.12));
    } else if (event.key === "Enter" && !event.repeat && !target.closest("button")) {
      event.preventDefault();
      void confirm();
    }
  }

  const rect = crop && image ? avatarCropRect(image, crop) : undefined;
  const imageStyle = rect && image ? {
    width: `${100 * image.width / rect.side}%`,
    height: `${100 * image.height / rect.side}%`,
    left: `${-100 * rect.x / rect.side}%`,
    top: `${-100 * rect.y / rect.side}%`,
  } : undefined;
  return (
    <Theme theme={impoTheme} mode="dark">
      <Dialog isOpen variant="fullscreen" purpose="form" padding={0} className="avatar-crop-dialog"
        aria-labelledby={heading} onOpenChange={(open) => { if (!open && !saving.current) onClose(); }} onKeyDown={keyboard}>
        <VStack className="avatar-crop-layout" gap={0}>
          <h2 id={heading} className="avatar-crop-title">{t("avatarCrop.title")}</h2>
          <p id={instructions} className="visually-hidden">{t("avatarCrop.instructions")}</p>
          <VStack ref={stage} className="avatar-crop-stage" tabIndex={0} data-autofocus
            role="group" aria-label={t("avatarCrop.frame")} aria-describedby={instructions}
            onPointerDown={pointerDown} onPointerMove={pointerMove} onPointerUp={releasePointer}
            onPointerCancel={releasePointer} onLostPointerCapture={releasePointer}
            onDoubleClick={(event) => { if (pointerType.current !== "touch") toggleZoom(pointerPoint(event)); }}>
            <span ref={frame} className="avatar-crop-frame">
              {url && <img ref={photoElement} src={url} style={imageStyle} hidden={!rect} alt="" draggable={false}
                onLoad={({ currentTarget }) => {
                  const next = { width: currentTarget.naturalWidth, height: currentTarget.naturalHeight };
                  if (!next.width || !next.height) { setError("load"); return; }
                  setImage(next);
                  setCrop(initialAvatarCrop(next));
                }} onError={() => setError("load")} />}
              <span className="avatar-crop-guide" data-group={groupPicture || undefined} aria-hidden="true" />
            </span>
          </VStack>
          <VStack className="avatar-crop-toolbar" gap={3}>
            {error && <p className="avatar-crop-error" role="alert">{t(groupPicture ? "groupPicture.invalid" : error === "load" ? "avatarCrop.couldNotOpen" : "avatarCrop.couldNotSave")}</p>}
            <Slider label={t("deliveredImageGallery.zoom")} isLabelHidden min={1} max={maxZoom > 1 ? maxZoom : 2}
              step={0.01} value={crop?.zoom ?? 1} valueDisplay="none" width="100%"
              isDisabled={!crop || busy || maxZoom <= 1} onChange={(zoom: number) => adjust(() => zoom)} />
            <HStack className="avatar-crop-actions" width="100%" gap={3}>
              <Button label={t("settings.cancel")} variant="secondary" isDisabled={busy} onClick={onClose} />
              <Button label={t("aboutYou.done")} variant="primary" isLoading={busy} isDisabled={!crop || busy} onClick={() => void confirm()} />
            </HStack>
          </VStack>
        </VStack>
      </Dialog>
    </Theme>
  );
}
