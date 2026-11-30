import { languageName } from "./language-region";
import { familyText } from "./family";
import type { SpeechInput } from "./api/types";

export const spacePanels = [
  "agent",
  "model",
  "usage",
  "language",
  "today",
  "memory",
  "logins",
  "shares",
] as const;
export const settingsPanels = [
  "account",
  ...spacePanels,
  "notifications",
  "privacy",
  "voice",
  "family",
  "appearance",
  "computer",
  "debug",
  "support",
  "about",
  "delete-account",
] as const;
export type SettingsPanel = (typeof settingsPanels)[number];
export function settingsPanel(
  hash: string,
  desktop: boolean,
  debug: boolean,
): SettingsPanel | "" {
  const raw = hash.replace(/^#/, "");
  const aliases: Record<string, string> = {
    "about-you": "memory",
    general: "appearance",
    help: "about",
  };
  const id = aliases[raw] ?? raw;
  return settingsPanels.includes(id as SettingsPanel) &&
    (id !== "computer" || desktop) &&
    (id !== "debug" || debug)
    ? (id as SettingsPanel)
    : "";
}
export function spaceHeading(family?: string): string {
  return family ? `Group space · ${family}` : "Your space";
}
export function spaceFooter(family?: string, members?: number): string {
  return family
    ? `Everyone in ${family}${members === undefined ? "" : ` (${members} people)`} sees and changes these.`
    : "Only you see and change these. Switch spaces in the sidebar.";
}
export function countSummary(
  count: number | undefined,
  memories = false,
): string {
  if (count === undefined) return "Loading…";
  if (count === 0) return memories ? "No memories" : "None";
  return memories
    ? `${count} ${count === 1 ? "memory" : "memories"}`
    : String(count);
}
export const speechInputChoices: readonly { value: SpeechInput; label: string }[] = [
  { value: "doubao", label: "Doubao (ByteDance)" },
  { value: "gemini", label: "Gemini (Google)" },
];
export const speechInputFooter = "Doubao is best for Chinese. Gemini is best for other languages.";
export function speechInputSummary(value: SpeechInput | undefined): string | undefined {
  return speechInputChoices.find((choice) => choice.value === value)?.label;
}
export function languageSummary(languages?: string[]): string {
  return languages?.length ? languages.map(languageName).join(", ") : "Not set";
}
export function notificationSummary(
  settings: Record<string, boolean> | undefined,
  familyShown: boolean,
): string {
  if (!settings) return "Loading…";
  const keys = [
    "chat",
    "tasks",
    "brief",
    "scheduledTasks",
    "reminders",
    "gadgets",
    ...(familyShown ? ["family"] : []),
  ];
  const values = keys
    .map((key) => settings[key])
    .filter((value) => typeof value === "boolean");
  if (!values.length) return "Unavailable";
  return values.every(Boolean)
    ? "All on"
    : values.some(Boolean)
      ? "Some off"
      : "All off";
}
export function usageSummary(
  percent: number | undefined,
  failed: boolean,
): string {
  if (percent !== undefined) return `${percent}% used`;
  return failed ? "Unavailable" : "Loading…";
}
export function usageResets(
  resetsAt: string,
  locale?: string,
  timeZone?: string,
): string {
  const at = new Date(resetsAt);
  const weekday = at.toLocaleDateString(locale, { weekday: "long", timeZone });
  const time = at.toLocaleTimeString(locale, {
    hour: "numeric",
    minute: "2-digit",
    timeZone,
  });
  return `Resets ${weekday} ${time}`;
}
export function usageSpent(percent: number, group = false): string | undefined {
  if (percent < 100) return undefined;
  return group ? "The group owner's weekly allowance is used up. Impo uses a lighter model until it resets."
    : "This week's usage is used up. Impo uses a lighter model until it resets.";
}

export function usageFooter(pro: boolean, group = false): string {
  if (group) return "The group owner's Personal space and all their groups share this subscription and weekly allowance.";
  return `${familyText.sharedBilling}${pro ? "" : " Impo Pro includes more every week."}`;
}
