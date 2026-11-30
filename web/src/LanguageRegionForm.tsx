import { useInFamily } from "./FamilyContext";
import { useState, useRef, useEffect } from "react";
import { useQueryClient } from "@tanstack/react-query";
import {
  CheckboxList,
  CheckboxListItem,
  ErrorNotice,
  Select,
  Switch,
  VStack,
} from "./ui";
import { saveProfile, useSession } from "./session";
import type { Profile, ProfileRegion } from "./api/types";
import {
  accountLanguages,
  deviceRegion,
  localeName,
  withAlso,
  withPrimary,
} from "./language-region";

/** The account's languages and region (contracts/client-protocol.md); each choice saves at once. */
export function LanguageRegionForm({ profile }: { profile: Profile }) {
  const { api } = useSession();
  const inFamily = useInFamily();
  const cache = useQueryClient();
  const [draft, setDraft] = useState<Partial<ProfileRegion>>();
  const [error, setError] = useState<unknown>();
  const errorRegion = useRef<HTMLDivElement>(null);
  useEffect(() => {
    if (error)
      errorRegion.current?.scrollIntoView({
        block: "center",
        behavior: "instant",
      });
  }, [error]);
  const device = deviceRegion();
  const v = {
    languages: profile.languages ?? [],
    locale: profile.locale,
    localeAuto: !inFamily && (profile.localeAuto ?? true),
    timeZone: profile.timeZone,
    timeZoneAuto: !inFamily && (profile.timeZoneAuto ?? true),
  };
  const primary = v.languages[0] ?? "";
  const also = v.languages.slice(1);
  async function save(patch: Partial<ProfileRegion>) {
    setError(undefined);
    setDraft(patch);
    try {
      await saveProfile(api, cache, patch);
    } catch (e) {
      setError(e);
    } finally {
      setDraft(undefined);
    }
  }
  const regions: { value: string; label: string }[] = accountLanguages.map(
    ({ tag }) => ({
      value: tag,
      label: localeName(tag),
    }),
  );
  if (!v.localeAuto && v.locale && !regions.some((r) => r.value === v.locale))
    regions.push({ value: v.locale, label: localeName(v.locale) });
  const zones = Intl.supportedValuesOf("timeZone");
  if (v.timeZone && !zones.includes(v.timeZone)) zones.unshift(v.timeZone);
  return (
    <VStack gap={6}>
      <VStack gap={4} className="settings-group">
        <Select
          label="Language"
          width="100%"
          placeholder="Choose a language"
          value={primary}
          isDisabled={!!draft}
          onChange={(tag) =>
            void save({ languages: withPrimary(v.languages, tag) })
          }
          options={accountLanguages.map(({ tag, name }) => ({
            value: tag,
            label: name,
          }))}
        />
        <CheckboxList
          label="Also speak"
          description="Voice input recognizes these languages."
          value={also}
          onChange={(values) =>
            void save({ languages: withAlso(v.languages, values) })
          }
        >
          {accountLanguages
            .filter(({ tag }) => tag !== primary)
            .map(({ tag, name }) => (
              <CheckboxListItem
                key={tag}
                value={tag}
                label={name}
                isDisabled={
                  !!draft ||
                  !primary ||
                  (also.length >= 2 && !also.includes(tag))
                }
              />
            ))}
        </CheckboxList>
      </VStack>
      <hr className="rule" />
      <VStack gap={4} className="settings-group">
        <Select
          label="Region format"
          placeholder="Choose a region"
          width="100%"
          value={v.localeAuto ? "auto" : (v.locale ?? (inFamily ? "" : "auto"))}
          isDisabled={!!draft}
          onChange={(value) =>
            void save(
              value === "auto"
                ? { localeAuto: true, locale: device.locale }
                : { locale: value, localeAuto: false },
            )
          }
          options={[
            ...(!inFamily
              ? [
                  {
                    value: "auto",
                    label: `Automatic · ${localeName(device.locale)}`,
                  },
                ]
              : []),
            ...regions,
          ]}
        />
        <VStack gap={2}>
          <p className="settings-choice-label">Time zone</p>
          {!inFamily && (
            <Switch
              label="Automatic"
              labelPosition="start"
              labelSpacing="spread"
              width="100%"
              value={v.timeZoneAuto}
              isDisabled={!!draft}
              onChange={(auto) =>
                void save(
                  auto
                    ? { timeZoneAuto: true, timeZone: device.timeZone }
                    : {
                        timeZoneAuto: false,
                        timeZone: v.timeZone ?? device.timeZone,
                      },
                )
              }
            />
          )}
          {v.timeZoneAuto ? (
            <p className="muted settings-help">
              {v.timeZone ?? device.timeZone}
            </p>
          ) : (
            <Select
              label="Time zone"
              placeholder="Choose a time zone"
              isLabelHidden
              width="100%"
              hasSearch
              searchPlaceholder="Search time zones"
              value={v.timeZone ?? (inFamily ? "" : device.timeZone)}
              isDisabled={!!draft}
              onChange={(timeZone) =>
                void save({ timeZone, timeZoneAuto: false })
              }
              options={zones.map((zone) => ({
                value: zone,
                label: zone.replaceAll("_", " "),
              }))}
            />
          )}
        </VStack>
      </VStack>
      {!!draft && (
        <p role="status" className="muted">
          Saving…
        </p>
      )}
      {!!error && (
        <VStack ref={errorRegion} gap={0}>
          <ErrorNotice error={error} />
        </VStack>
      )}
      <p className="muted settings-help">
        Language sets how Impo replies, transcribes your voice and writes Briefs
        and memories. Region sets date and number formats and the time zone for
        Briefs. The app's own text follows your device.
      </p>
    </VStack>
  );
}
