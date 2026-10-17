import { createRoot } from "react-dom/client";
import "@astryxdesign/core/reset.css";
import "@astryxdesign/core/astryx.css";
import "../../src/generated/impo.css";
import App from "./App";

createRoot(document.getElementById("root")!).render(<App />);
