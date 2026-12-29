import { startNetworkDebug } from "./network-debug";
import { extensions } from "./extensions";
import { initializeLanguage } from "./i18n/runtime";
import { createRoot } from "react-dom/client";
import { startErrorReporting } from "./error-reporting";
import { startDesktopChrome } from "./desktop-chrome";
import App from "./App";
import { boostReturn } from "./boost-return";
import "@astryxdesign/core/reset.css";
import "@astryxdesign/core/astryx.css";
import "katex/dist/katex.min.css";
import "./generated/impo.css";
startDesktopChrome();
boostReturn.start(window.location.search);
const rootOptions = startErrorReporting();
void initializeLanguage(extensions.interfaceMessages).catch(() => undefined).then(() => {
  startNetworkDebug();
  createRoot(document.getElementById("root")!, rootOptions).render(<App />);
});
