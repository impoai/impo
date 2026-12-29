import { mkdtemp, rm, writeFile } from "node:fs/promises";
import { extname, join } from "node:path";
import type { BrowserWindow } from "electron";
import { t } from "./language";

export class DrivePreview {
  private directory?: string;
  private generation = 0;

  constructor(private readonly temp: string, private readonly view: () => BrowserWindow) {}

  async show(input: unknown) {
    if (!input || typeof input !== "object") throw new Error(t("drive.previewFailed"));
    const { name, bytes } = input as { name?: unknown; bytes?: unknown };
    if (typeof name !== "string" || !name.trim() || [...name].length > 255 || /[\p{Cc}]/u.test(name) ||
      !(bytes instanceof ArrayBuffer) || !bytes.byteLength || bytes.byteLength > 10 * 1024 * 1024)
      throw new Error(t("drive.previewFailed"));
    const view = this.view();
    this.close();
    const generation = this.generation;
    const directory = await mkdtemp(join(this.temp, "impo-file-preview-"));
    const suffix = extname(name);
    const file = join(directory, /^[.][A-Za-z0-9]{1,12}$/.test(suffix) ? "preview" + suffix : "preview");
    try {
      await writeFile(file, new Uint8Array(bytes), { mode: 0o600, flag: "wx" });
      if (generation !== this.generation || view.isDestroyed()) return;
      view.previewFile(file, name);
      this.directory = directory;
    } finally {
      if (this.directory !== directory) void rm(directory, { recursive: true, force: true }).catch(() => undefined);
    }
  }

  close() {
    this.generation++;
    const directory = this.directory;
    this.directory = undefined;
    if (!directory) return;
    const view = this.view();
    if (!view.isDestroyed()) view.closeFilePreview();
    void rm(directory, { recursive: true, force: true }).catch(() => undefined);
  }
}
