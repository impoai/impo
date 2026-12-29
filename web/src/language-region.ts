// Account language and region (contracts/client-protocol.md, "Language and region").
import { useEffect, useRef } from "react";
import { useQueryClient, type UseQueryResult } from "@tanstack/react-query";
import { saveProfile, useSession } from "./session";
import type { Profile, ProfileRegion } from "./api/types";

import { interfaceLanguages, matchInterfaceLanguage } from "./i18n/languages";
import { interfaceLanguage } from "./i18n/runtime";

export const accountLanguages = interfaceLanguages;

export const languageName = (tag: string) =>
  accountLanguages.find((language) => language.tag === tag)?.name ?? tag;

export const matchLanguage = (tag: string | undefined) =>
  matchInterfaceLanguage(tag ? [tag] : []);

export interface DeviceRegion {
  language: string | undefined;
  locale: string;
  timeZone: string;
}

export function deviceRegion(): DeviceRegion {
  const options = Intl.DateTimeFormat().resolvedOptions();
  return {
    language: navigator.languages?.[0] ?? navigator.language,
    locale: options.locale,
    timeZone: options.timeZone,
  };
}

/** The one PATCH a successful profile load needs to follow this device, or undefined. */
export function regionSync(
  profile: Pick<Profile, keyof ProfileRegion>,
  device: DeviceRegion,
  family = false,
): Partial<ProfileRegion> | undefined {
  const patch: Partial<ProfileRegion> = {};
  if (!profile.languages?.length)
    patch.languages = [matchLanguage(device.language)];
  if (family) {
    // A legacy Family may need initial values once; existing shared values never follow a member's device.
    if (!profile.locale)
      Object.assign(patch, { locale: device.locale, localeAuto: false });
    if (!profile.timeZone)
      Object.assign(patch, { timeZone: device.timeZone, timeZoneAuto: false });
    return Object.keys(patch).length ? patch : undefined;
  }
  if ((profile.localeAuto ?? true) && profile.locale !== device.locale)
    patch.locale = device.locale;
  if ((profile.timeZoneAuto ?? true) && profile.timeZone !== device.timeZone)
    patch.timeZone = device.timeZone;
  return Object.keys(patch).length ? patch : undefined;
}

/** A new primary keeps the other chosen languages, without itself. */
export function withPrimary(languages: readonly string[], primary: string) {
  return [primary, ...languages.slice(1).filter((tag) => tag !== primary)];
}

/** Up to two more languages after the primary. */
export function withAlso(
  languages: readonly string[],
  also: readonly string[],
) {
  const primary = languages[0] ?? "en-US";
  return [primary, ...also.filter((tag) => tag !== primary).slice(0, 2)];
}

/** A region format's name, such as "English (United States)". */
export function localeName(tag: string, displayLocale: string = interfaceLanguage()) {
  try {
    return (
      new Intl.DisplayNames(displayLocale, {
        type: "language",
        languageDisplay: "standard",
      }).of(tag) ?? tag
    );
  } catch {
    return tag;
  }
}

/**
 * Follows the device after each successful profile load: the first one in this
 * login session and the next one after the window returns to the foreground.
 * A failed load never syncs, so a lookup error cannot overwrite the account.
 */
export function useRegionSync(profile: UseQueryResult<Profile>, enabled = true) {
  const { api } = useSession();
  const cache = useQueryClient();
  // 0 asks for the next successful load; undefined means nothing is due.
  const due = useRef<number | undefined>(0);
  const mounted = useRef(true);
  useEffect(() => {
    mounted.current = true;
    return () => {
      mounted.current = false;
    };
  }, []);
  useEffect(() => {
    const foreground = () => {
      if (document.visibilityState === "visible" && due.current === undefined)
        due.current = Date.now();
    };
    window.addEventListener("focus", foreground);
    document.addEventListener("visibilitychange", foreground);
    return () => {
      window.removeEventListener("focus", foreground);
      document.removeEventListener("visibilitychange", foreground);
    };
  }, []);
  useEffect(() => {
    if (
      !enabled ||
      !profile.data ||
      !profile.isSuccess ||
      due.current === undefined ||
      profile.dataUpdatedAt < due.current
    )
      return;
    due.current = undefined;
    const patch = regionSync(profile.data, deviceRegion(), !!api.owner);
    if (!patch) return;
    // A later profile read must not drop the answer, so only unmounting does.
    saveProfile(api, cache, patch, () => mounted.current).catch((error) =>
      console.warn("Language and region sync failed", error),
    );
  }, [api, cache, enabled, profile.data, profile.isSuccess, profile.dataUpdatedAt]);
}
