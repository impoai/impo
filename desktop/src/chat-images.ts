import { app, clipboard, ClipboardItem, nativeImage, ShareMenu, type BrowserWindow } from "electron";
import { mkdtemp, rm, writeFile } from "node:fs/promises";
import { join } from "node:path";

const types = new Map([
  ["image/png", ".png"], ["image/jpeg", ".jpg"], ["image/gif", ".gif"],
  ["image/webp", ".webp"], ["image/tiff", ".tiff"], ["image/heic", ".heic"],
  ["image/heif", ".heif"], ["image/avif", ".avif"],
  ["image/bmp", ".bmp"], ["image/svg+xml", ".svg"],
]);

function imageBytes(value: unknown) {
  if (!(value instanceof ArrayBuffer) || !value.byteLength || value.byteLength > 104_857_600)
    throw new Error("Invalid chat image");
  return Buffer.from(value);
}

export function copyChatImage(value: unknown) {
  const image = nativeImage.createFromBuffer(imageBytes(value));
  if (image.isEmpty()) throw new Error("Could not open chat image");
  return clipboard.write([new ClipboardItem({ "image/png": new Blob([Uint8Array.from(image.toPNG())], { type: "image/png" }) })]);
}

export async function shareChatImage(window: BrowserWindow, value: unknown) {
  const input = value as { bytes?: unknown; name?: unknown; mediaType?: unknown } | null;
  const extension = typeof input?.mediaType === "string" && types.get(input.mediaType.split(";")[0].toLowerCase());
  if (process.platform !== "darwin" || !extension || typeof input?.name !== "string")
    throw new Error("Invalid chat image");
  const bytes = imageBytes(input.bytes);
  const name = input.name.replace(/[^\p{L}\p{N} _.-]/gu, "_").slice(0, 120).replace(/^[. ]+|[. ]+$/g, "") || "Image";
  const filename = name.toLowerCase().endsWith(extension) ? name : name + extension;
  const directory = await mkdtemp(join(app.getPath("temp"), "impo-chat-image-"));
  try {
    const path = join(directory, filename);
    await writeFile(path, bytes, { mode: 0o600, flag: "wx" });
    new ShareMenu({ filePaths: [path] }).popup({ window });
    setTimeout(() => void rm(directory, { recursive: true, force: true }).catch(() => {}), 10 * 60_000).unref();
  } catch (error) {
    await rm(directory, { recursive: true, force: true });
    throw error;
  }
}
