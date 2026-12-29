import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { defineConfig } from "vite";
import react from "@vitejs/plugin-react";

const browserKey = process.env.IMPO_MAP_BROWSER_KEY;
const mapID = process.env.IMPO_MAP_ID;
if (!browserKey || !mapID) throw new Error("Set the Maps website key and the JavaScript map ID for the viewer.");

const labels = Object.fromEntries(["en", "zh-CN", "zh-TW", "ja", "ko", "es"].map(language => {
  const path = new URL(`../src/i18n/${language}.json`, import.meta.url);
  const all = JSON.parse(readFileSync(path, "utf8")) as Record<string, string>;
  return [language, {
    fit: all["replyMap.fit"], open: all["replyMap.open"], loading: all["familyLocation.loadingMap"],
    unavailable: all["replyMap.detailError"], focus: all["replyMap.focus"], title: all["replyMap.title"],
  }];
}));

export default defineConfig({
  root: fileURLToPath(new URL(".", import.meta.url)),
  plugins: [react()],
  define: {
    __MAP_BROWSER_KEY__: JSON.stringify(browserKey),
    __MAP_ID__: JSON.stringify(mapID),
    __MAP_LABELS__: JSON.stringify(labels),
  },
  build: { target: ["safari16", "chrome111"], sourcemap: false },
});
