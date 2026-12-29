import { t } from "./i18n/runtime";
import { useCallback, useEffect, useRef, useState } from "react";
import { useQueryClient } from "@tanstack/react-query";
import { RadioList, RadioListItem } from "@astryxdesign/core/RadioList";
import { ErrorNotice, Eyebrow, Loading, VStack } from "./ui";
import { savePersonalProfile, usePersonalAPI, usePersonalProfile } from "./session";
import type { RewindAudioChoice } from "./api/types";

export const rewindAudioCopy = {
  get body() { return t("rewindAudioChoice.eachRewindBecomesTranscriptNote"); },
  get setting() { return t("rewindAudioChoice.rewindAudio"); },
  get footnote() { return t("rewindAudioChoice.appliesNewRewindsRewindsYou"); },
  get notKept() { return t("rewindAudioChoice.audioNotKeptThisRewind"); },
  choices: [
    { value: "keep", get label() { return t("rewindAudioChoice.keepAudio"); }, get detail() { return t("rewindAudioChoice.playBackWithTranscript"); } },
    {
      value: "delete",
      get label() { return t("rewindAudioChoice.transcriptOnly"); },
      get detail() { return t("rewindAudioChoice.audioDeletedOnceTranscriptNote"); },
    },
  ],
} as const;

export function useSaveRewindAudio() {
  const api = usePersonalAPI();
  const cache = useQueryClient();
  return useCallback(
    (rewindAudio: RewindAudioChoice) => savePersonalProfile(api, cache, { rewindAudio }),
    [api, cache],
  );
}

export function RewindAudioOptions({
  value,
  onChange,
  isDisabled,
}: {
  value: RewindAudioChoice | undefined;
  onChange: (value: RewindAudioChoice) => void;
  isDisabled?: boolean;
}) {
  return (
    <RadioList
      label={rewindAudioCopy.setting}
      isLabelHidden
      value={value ?? ""}
      onChange={(choice) => onChange(choice as RewindAudioChoice)}
      isDisabled={isDisabled}
      width="100%"
    >
      {rewindAudioCopy.choices.map((choice) => (
        <RadioListItem
          key={choice.value}
          value={choice.value}
          label={choice.label}
          description={choice.detail}
        />
      ))}
    </RadioList>
  );
}

export function RewindAudioSetting() {
  const personal = usePersonalProfile();
  const save = useSaveRewindAudio();
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>();
  const mounted = useRef(true);
  useEffect(() => {
    mounted.current = true;
    return () => {
      mounted.current = false;
    };
  }, []);
  async function choose(value: RewindAudioChoice) {
    if (busy || value === personal.data?.rewindAudio) return;
    setBusy(true);
    setError(undefined);
    try {
      await save(value);
    } catch (failure) {
      if (mounted.current) setError(failure);
    } finally {
      if (mounted.current) setBusy(false);
    }
  }
  return (
    <VStack gap={3}>
      <Eyebrow>{rewindAudioCopy.setting}</Eyebrow>
      {personal.isPending ? (
        <Loading />
      ) : !personal.data ? (
        <ErrorNotice
          error={personal.error ?? new Error(t("rewindAudioChoice.rewindAudioSettingsAreUnavailable"))}
          retry={() => void personal.refetch()}
        />
      ) : (
        <VStack className="surface" gap={3}>
          <RewindAudioOptions
            value={personal.data.rewindAudio ?? undefined}
            onChange={(value) => void choose(value)}
            isDisabled={busy}
          />
        </VStack>
      )}
      {!!error && <ErrorNotice error={error} />}
      <p className="muted settings-help">{rewindAudioCopy.footnote}</p>
    </VStack>
  );
}
