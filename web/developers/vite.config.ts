import { defineConfig } from "vite";
import react from "@vitejs/plugin-react";
import { fileURLToPath } from "node:url";

export default defineConfig({
  root: fileURLToPath(new URL(".", import.meta.url)),
  base: "/developers/",
  plugins: [react()],
  server: {
    host: "127.0.0.1",
    port: 5182,
    strictPort: true,
    proxy: {
      "/api/v1": {
        target:
          process.env.IMPO_DEVELOPER_API_ORIGIN || "https://api.impo.ai",
        changeOrigin: true,
      },
    },
  },
  build: { outDir: "dist", sourcemap: false, chunkSizeWarningLimit: 1100 },
});
