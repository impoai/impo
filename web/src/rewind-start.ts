import { t } from "./i18n/runtime";
import { desktopRewindHours } from "../../contracts/desktop";
import type { RewindAudioChoice } from "./api/types";

export type RewindHours = (typeof desktopRewindHours)[number];

export interface RewindStartMemory {
  hours?: number;
  locale?: string;
  consent: boolean;
  audio?: RewindAudioChoice;
}

export const rewindLengthAllowed = (hours: number, _pro?: boolean) =>
  desktopRewindHours.some(value => hours === value);

export const rewindLengthLabel = (hours: number, _pro?: boolean) =>
  hours === 0 ? t("localRewind.untilStop") : t("rewindStart.duration", { hours, plan: "free" });

export const rewindLengthCaption = (_pro?: boolean) => t("localRewind.length");

export function rewindStartDefaults(input: {
  lastHours?: number;
  pro?: boolean;
  audio?: RewindAudioChoice | null;
}): RewindStartMemory & { hours: RewindHours } {
  return { hours: desktopRewindHours.find(value => value === input.lastHours) ?? 1, consent: false };
}

export const rewindStartKey = (account: string) =>
  `impo:local-rewind-start:${encodeURIComponent(account)}`;

export function readRewindStart(storage: Pick<Storage, "getItem"> | undefined, account: string): RewindStartMemory {
  try {
    const { hours, locale, consent } = JSON.parse(storage?.getItem(rewindStartKey(account)) ?? "{}");
    return {
      hours: rewindLengthAllowed(hours) ? hours : undefined,
      locale: typeof locale === "string" ? locale : undefined,
      consent: consent === true,
    };
  } catch { return { consent: false }; }
}

export function writeRewindStart(
  storage: Pick<Storage, "setItem"> | undefined, account: string, { hours, locale, consent }: RewindStartMemory,
) {
  try { storage?.setItem(rewindStartKey(account), JSON.stringify({ hours, locale, consent })); }
  catch { return; }
}

export function rewindStartStorage(): Storage | undefined {
  try { return window.localStorage; }
  catch { return undefined; }
}
