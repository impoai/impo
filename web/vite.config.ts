import { defineConfig } from "vite";
import react from "@vitejs/plugin-react";
import { execSync } from "node:child_process";
import { readFileSync } from "node:fs";
import { descendantSelectors } from "./descendant-selectors";

// Settings names the Web package version and the commit it was built from.
const webVersion = JSON.parse(
  readFileSync(new URL("./package.json", import.meta.url), "utf8"),
).version as string;
function webBuild() {
  try {
    return execSync("git rev-parse --short=8 HEAD", {
      encoding: "utf8",
    }).trim();
  } catch {
    return "dev";
  }
}

export default defineConfig({
  base: "/app/",
  define: {
    __IMPO_WEB_BUILD__: JSON.stringify(webBuild()),
    __IMPO_WEB_VERSION__: JSON.stringify(webVersion),
  },
  plugins: [
    react(),
    descendantSelectors(),
    {
      name: "impo-app-redirect",
      configureServer(server) {
        server.middlewares.use((req, res, next) => {
          if (req.url?.split("?")[0] === "/app") {
            res.writeHead(308, { Location: req.url.replace("/app", "/app/") });
            res.end();
          } else next();
        });
      },
    },
  ],
  server: {
    port: 5178,
    strictPort: true,
    proxy: {
      ...(process.env.VITE_IMPO_STORY_PREVIEW === "1" ? {
        "^/__impo_story_preview(?:/voice/[a-f0-9]{64}\\?[-a-zA-Z0-9._~%&=]+)?$": {
          target: "https://impo-story-internal-26.cctools.workers.dev",
          changeOrigin: true,
          followRedirects: false,
          bypass: req => req.method === (req.url === "/__impo_story_preview" ? "POST" : "GET") ? undefined : false,
          rewrite: path => path === "/__impo_story_preview" ? "/v1/story" : path.replace("/__impo_story_preview", "/v1"),
          configure(proxy) {
            proxy.on("proxyReq", req => {
              req.removeHeader("cookie");
              req.removeHeader("referer");
            });
          },
        },
      } : {}),
      "/api/v1": {
        target: process.env.IMPO_WEB_API_ORIGIN || "https://api.impo.ai",
        changeOrigin: true,
        ws: true,
      },
    },
  },
  build: {
    // Release builds upload hidden source maps to Sentry, then delete them (scripts/sentry.mjs).
    sourcemap: process.env.IMPO_SENTRY_SOURCEMAPS === "1" ? "hidden" : false,
    chunkSizeWarningLimit: 1100,
  },
});
