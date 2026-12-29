import { t } from "./i18n/runtime";
import { personalAgentName } from "./personal-agent";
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
      <VStack gap={4} className="settings-group language-choices">
        <Select
          label={t("settings.agentLanguage")}
          description={t("settings.agentLanguage.description", { agent: personalAgentName() })}
          width="100%"
          placeholder={t("languageRegionForm.chooseLanguage")}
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
          label={t("languageRegionForm.alsoSpeak")}
          description={t("languageRegionForm.voiceInputRecognizesTheseLanguages")}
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
          label={t("languageRegionForm.regionFormat")}
          placeholder={t("languageRegionForm.chooseRegion")}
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
                    label: t("languageRegionForm.automaticValue", { value: localeName(device.locale) }),
                  },
                ]
              : []),
            ...regions,
          ]}
        />
        <VStack gap={2}>
          <p className="settings-choice-label">{t("languageRegionForm.timeZone")}</p>
          {!inFamily && (
            <Switch
              label={t("languageRegionForm.automatic")}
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
              label={t("languageRegionForm.timeZone")}
              placeholder={t("languageRegionForm.chooseTimeZone")}
              isLabelHidden
              width="100%"
              hasSearch
              searchPlaceholder={t("languageRegionForm.searchTimeZones")}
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
          {t("languageRegionForm.saving")}
        </p>
      )}
      {!!error && (
        <VStack ref={errorRegion} gap={0}>
          <ErrorNotice error={error} />
        </VStack>
      )}
      <p className="muted settings-help">
        {inFamily
          ? t("languageRegionForm.theseAreGroupSEveryone")
          : t("languageRegionForm.languageSetsHowImpoReplies")}
      </p>
    </VStack>
  );
}
