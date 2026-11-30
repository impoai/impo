export const measurementId: string;
export const consentKey: string;
export function appScreen(path: string): string | null;
export function siteScreen(path: string): string | null;
export interface UsageAnalytics {
  enabled(): boolean;
  setEnabled(value: boolean): void;
  screen(name: string | null, surface: "web" | "desktop" | "site"): void;
  filmStarted(): void;
}
export function createUsageAnalytics(browser: Window, production?: boolean): UsageAnalytics;
