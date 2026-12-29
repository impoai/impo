export type ImageSize = { width: number; height: number };
export type CropPoint = { x: number; y: number };
export type AvatarCrop = CropPoint & { zoom: number };

export const avatarJPEGQuality = 0.85;
export const cropFrameCenter = { x: 0.5, y: 0.5 };

const clamp = (value: number, min: number, max: number) => Math.min(max, Math.max(min, value));
const shortSide = ({ width, height }: ImageSize) => Math.min(width, height);

export function maxAvatarZoom(image: ImageSize, frameSize: number) {
  return frameSize > 0 ? clamp(shortSide(image) / frameSize, 1, 5) : 1;
}

export function initialAvatarCrop(image: ImageSize): AvatarCrop {
  return { x: image.width / 2, y: image.height / 2, zoom: 1 };
}

export function transformAvatarCrop(
  image: ImageSize,
  crop: AvatarCrop,
  targetZoom: number,
  maxZoom: number,
  from = cropFrameCenter,
  to = from,
): AvatarCrop {
  const zoom = clamp(targetZoom, 1, maxZoom);
  const before = shortSide(image) / crop.zoom;
  const side = shortSide(image) / zoom;
  const half = side / 2;
  return {
    zoom,
    x: clamp(crop.x + (from.x - 0.5) * before - (to.x - 0.5) * side, half, image.width - half),
    y: clamp(crop.y + (from.y - 0.5) * before - (to.y - 0.5) * side, half, image.height - half),
  };
}

export function avatarCropRect(image: ImageSize, crop: AvatarCrop) {
  const side = shortSide(image) / crop.zoom;
  return { x: crop.x - side / 2, y: crop.y - side / 2, side };
}

export function avatarOutputSize(sourceSide: number) {
  return Math.min(1024, Math.floor(sourceSide));
}

export async function encodeAvatarCrop(image: HTMLImageElement, crop: AvatarCrop, groupPicture = false): Promise<Blob> {
  const { x, y, side } = avatarCropRect({ width: image.naturalWidth, height: image.naturalHeight }, crop);
  const size = groupPicture ? Math.min(192, avatarOutputSize(side)) : avatarOutputSize(side);
  const canvas = document.createElement("canvas");
  canvas.width = canvas.height = size;
  const context = canvas.getContext("2d", { alpha: false });
  if (!context) throw new Error("Canvas unavailable");
  context.fillStyle = "white";
  context.fillRect(0, 0, size, size);
  context.drawImage(image, x, y, side, side, 0, 0, size, size);
  return new Promise((resolve, reject) => {
    canvas.toBlob((blob) => {
      if (blob?.type === "image/jpeg") resolve(blob);
      else reject(new Error("JPEG encoding failed"));
    }, "image/jpeg", groupPicture ? 0.78 : avatarJPEGQuality);
  });
}
