import type { ComponentType } from "react";

/** Pages and Settings rows a deployment adds (web/src/extensions.tsx). */
export interface WebExtensions {
  pages: { to: string; label: string; component: ComponentType }[];
  settingsRows: ComponentType[];
  usageActions: ComponentType[];
}
