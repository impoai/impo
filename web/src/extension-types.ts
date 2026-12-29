import type { InterfaceLanguage } from "./i18n/languages";
import type { Bounds, FamilyMemberLocation } from "./family-places";
import type { ComponentType } from "react";

/** Pages and Settings rows a deployment adds (web/src/extensions.tsx). */
export interface WebExtensions {
  pages: { to: string; label: string; component: ComponentType }[];
  settingsRows: ComponentType[];
  usageActions: ComponentType<{ personal: boolean }>[];
  locationAction?: ComponentType<{ member: FamilyMemberLocation; focus: (bounds: Bounds) => void }>;
  interfaceMessages?: (language: InterfaceLanguage) => Promise<Record<string, string>>;
}
