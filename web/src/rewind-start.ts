import { t } from "./i18n/runtime";
import { desktopRewindHours } from "../../contracts/desktop";
import type { RewindAudioChoice } from "./api/types";

export type RewindHours = (typeof desktopRewindHours)[number];

export interface RewindStartMemory {
  hours?: number;
  audio?: RewindAudioChoice;
  consent: boolean;
}

export interface RewindStartChoice {
  hours: RewindHours;
  audio: RewindAudioChoice;
}

export const freeRewindHours = 1;

export const rewindLengthAllowed = (hours: number, pro: boolean) =>
  pro || hours <= freeRewindHours;

export const rewindLengthLabel = (hours: number, pro: boolean) =>
  t("rewindStart.duration", { hours, plan: rewindLengthAllowed(hours, pro) ? 'free' : 'pro' });

export const rewindLengthCaption = (pro: boolean) =>
  pro
    ? t("rewindStart.rewindStopsByItselfAfter")
    : t("rewindStart.rewindStopsByItselfAfter2");

export function rewindStartDefaults(input: {
  lastHours?: number;
  pro: boolean;
  audio?: RewindAudioChoice | null;
}): RewindStartChoice {
  const last = desktopRewindHours.find((value) => value === input.lastHours);
  return {
    hours: last !== undefined && rewindLengthAllowed(last, input.pro) ? last : freeRewindHours,
    audio: input.audio ?? "keep",
  };
}

export const rewindStartKey = (account: string) =>
  `impo:rewind-start:${encodeURIComponent(account)}`;

export function readRewindStart(
  storage: Pick<Storage, "getItem"> | undefined,
  account: string,
): RewindStartMemory {
  try {
    const value: unknown = JSON.parse(storage?.getItem(rewindStartKey(account)) ?? "null");
    if (!value || typeof value !== "object") return { consent: false };
    const { hours, audio, consent } = value as Record<string, unknown>;
    return {
      hours: typeof hours === "number" ? hours : undefined,
      ...(audio === "keep" || audio === "delete" ? { audio } : {}),
      consent: consent === true,
    };
  } catch {
    return { consent: false };
  }
}

export function writeRewindStart(
  storage: Pick<Storage, "setItem"> | undefined,
  account: string,
  memory: RewindStartMemory,
) {
  try {
    storage?.setItem(rewindStartKey(account), JSON.stringify(memory));
  } catch {
    return;
  }
}

export function rewindStartStorage(): Storage | undefined {
  try {
    return window.localStorage;
  } catch {
    return undefined;
  }
}
