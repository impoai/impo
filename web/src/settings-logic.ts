import { interfaceLanguage, t } from "./i18n/runtime";
import { languageName } from "./language-region";
import type { Plan, SpeechInput } from "./api/types";
import { planOtherStores } from "./billing";

export const spacePanels = [
  "agent",
  "instructions",
  "model",
  "boost",
  "usage",
  "language",
  "today",
  "memory",
  "logins",
  "shares",
] as const;
export const settingsPanels = [
  "account",
  "plan",
  "plan-usage",
  ...spacePanels,
  "notifications",
  "privacy",
  "voice",
  "family",
  "appearance",
  "device-language",
  "computer",
  "storage",
  "app-updates",
  "debug",
  "support",
  "about",
  "delete-account",
] as const;
export type SettingsPanel = (typeof settingsPanels)[number];
export function settingsPanel(
  hash: string,
  desktop: boolean,
  search = "",
): SettingsPanel | "" {
  const raw = hash.replace(/^#/, "");
  const billing = new URLSearchParams(search).get("billing");
  if ((!raw || raw === "account") && (billing === "success" || billing === "canceled" || billing === "returned"))
    return "plan";
  const aliases: Record<string, string> = {
    "about-you": "memory",
    general: "appearance",
    help: "about",
  };
  const id = aliases[raw] ?? raw;
  return settingsPanels.includes(id as SettingsPanel) &&
    (desktop || (id !== "computer" && id !== "app-updates"))
    ? (id as SettingsPanel)
    : "";
}

export function settingsParent(panel: SettingsPanel | "", _group: boolean): SettingsPanel | "" {
  if (panel === "plan-usage") return "plan";
  if (panel === "boost") return "family";
  if (panel === "debug") return "about";
  if (panel === "language" || panel === "instructions") return "agent";
  return "";
}

export function planTierLabel(plan: Plan | undefined): string | undefined {
  if (plan?.tier === "pro") return t("settings.planPro");
  if (plan?.tier === "free") return t("settings.free");
  return undefined;
}

export function planSummary(plan: Plan): string | undefined {
  if (plan.tier === "free") return t("settings.freeProAddsPowerMode");
  if (!plan.expiresAt) return undefined;
  const date = new Date(plan.expiresAt);
  if (Number.isNaN(date.getTime())) return undefined;
  return t("settings.planRenewal", { renewal: plan.willRenew === false ? "ends" : "renews", date });
}

export function planBillingProvider(plan: Plan): string | undefined {
  return plan.tier === "pro" && plan.store ? t("settings.planBillingProvider", { store: plan.store }) : undefined;
}
export function planDuplicateNotice(plan: Plan | undefined): string | undefined {
  const others = planOtherStores(plan);
  if (!others) return undefined;
  if (!others.length) return t("settings.planDuplicate");
  const places = new Intl.ListFormat(interfaceLanguage(), { type: "conjunction" })
    .format(others.map((store) => t("settings.planPlace", { store })));
  return t("settings.planDuplicateOn", { places });
}
export function deletionSubscriptionTexts(plan: Plan | undefined, loaded: boolean): string[] {
  if (!loaded) return [t("settings.deletionSubscriptionUnknown")];
  if (plan?.tier !== "pro") return [];
  const texts = [plan.store, ...(planOtherStores(plan) ?? [])].flatMap((store) =>
    store === "apple"
      ? [t("settings.deletionSubscriptionApple")]
      : store === "google"
        ? [t("settings.deletionSubscriptionGoogle")]
        : store === "stripe"
          ? [t("settings.deletionSubscriptionWebsite")]
          : [],
  );
  return texts.length ? [...new Set(texts)] : [t("settings.deletionSubscriptionUnknown")];
}
export function spaceHeading(family?: string): string {
  return family ? t("settingsLogic.groupSpaceFamily", { family }) : t("settingsLogic.yourSpace");
}
export const speechInputChoices: readonly { value: SpeechInput; label: string }[] = [
  { value: "doubao", get label() { return t("settingsLogic.doubaoBytedance"); } },
  { value: "gemini", get label() { return t("settingsLogic.geminiGoogle"); } },
];
export const speechInputFooter = () =>
  t(interfaceLanguage().startsWith("zh") ? "settingsLogic.voiceInputChinese" : "settingsLogic.voiceInputChoose");
export function speechInputSummary(value: SpeechInput | undefined): string | undefined {
  return speechInputChoices.find((choice) => choice.value === value)?.label;
}
export function languageSummary(languages?: string[]): string {
  return languages?.length ? new Intl.ListFormat(interfaceLanguage(), { type: "unit" }).format(languages.map(languageName)) : t("settingsLogic.notSet");
}
export function notificationSummary(
  settings: Record<string, boolean> | undefined,
  familyShown: boolean,
): string {
  if (!settings) return t("settings.loading");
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
  if (!values.length) return t("settings.unavailable");
  return values.every(Boolean)
    ? t("settingsLogic.all")
    : values.some(Boolean)
      ? t("settingsLogic.someOff")
      : t("settingsLogic.allOff");
}
export function weekdayTime(at: string, locale?: string, timeZone?: string) {
  const date = new Date(at);
  return {
    weekday: date.toLocaleDateString(locale ?? interfaceLanguage(), { weekday: "long", timeZone }),
    time: date.toLocaleTimeString(locale ?? interfaceLanguage(), { hour: "numeric", minute: "2-digit", timeZone }),
  };
}
export function usageResets(
  resetsAt: string,
  locale?: string,
  timeZone?: string,
): string {
  return t("settingsLogic.resetsWeekdayTime", weekdayTime(resetsAt, locale, timeZone));
}
export function usageSpent(percent: number): string | undefined {
  return percent < 100 ? undefined : t("settingsLogic.thisWeekSUsageUsed");
}

export function usageFooter(group = false): string {
  return t(group ? "usageSettings.groupFooter" : "usageSettings.personalFooter");
}
