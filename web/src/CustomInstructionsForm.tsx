import { t } from "./i18n/runtime";
import { useEffect, useRef, useState } from "react";
import { useQueryClient } from "@tanstack/react-query";
import { TextArea } from "@astryxdesign/core/TextArea";
import { ToggleButton } from "@astryxdesign/core/ToggleButton";
import { Button, ErrorNotice, HStack, VStack } from "./ui";
import { useSession } from "./session";
import type { Profile } from "./api/types";
import { useSavedFeedback } from "./use-saved-feedback";
import { personalAgentName } from "./personal-agent";
import { togglePersonalityChoice } from "./personality";

const choices = [
  ["personality.warm", "personality.warmSentence"],
  ["personality.funny", "personality.funnySentence"],
  ["personality.direct", "personality.directSentence"],
  ["personality.professional", "personality.professionalSentence"],
] as const;

export function CustomInstructionsForm({ profile, editable }: { profile: Profile; editable: boolean }) {
  const { api } = useSession();
  const cache = useQueryClient();
  const [draft, setDraft] = useState(profile.customInstructions ?? "");
  const [dirty, setDirty] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>();
  const [saved, setSaved] = useSavedFeedback();
  const mounted = useRef(true);
  useEffect(() => {
    mounted.current = true;
    return () => {
      mounted.current = false;
    };
  }, []);
  useEffect(() => {
    if (!dirty) setDraft(profile.customInstructions ?? "");
  }, [profile.customInstructions, dirty]);
  const value = draft.trim();
  const valid = value.length <= 4000 && !value.includes("\0");
  const changed = value !== (profile.customInstructions ?? "").trim();
  function edit(value: string) {
    setDraft(value);
    setDirty(true);
    setSaved(false);
    setError(undefined);
  }
  async function save() {
    if (!editable || busy || !valid || !changed) return;
    setBusy(true);
    setError(undefined);
    setSaved(false);
    try {
      await cache.cancelQueries({ queryKey: ["/profile"] });
      const result = await api.mutate<Profile>(
        "/profile",
        { customInstructions: value },
        "PATCH",
      );
      if (!mounted.current) return;
      if (result.customInstructions !== value)
        throw new Error(t("personality.saveFailed"));
      await cache.cancelQueries({ queryKey: ["/profile"] });
      if (!mounted.current) return;
      cache.setQueryData(["/profile"], result);
      setDraft(value);
      setDirty(false);
      setSaved(true);
    } catch (error) {
      if (mounted.current) setError(error);
    } finally {
      if (mounted.current) setBusy(false);
    }
  }
  const text = editable ? draft : (profile.customInstructions ?? "");
  return (
    <VStack gap={4}>
      <p className="lede">
        {editable
          ? t("personality.question", { name: personalAgentName() })
          : t("personality.ownerOnly")}
      </p>
      {profile.customInstructions === undefined ? <p>{t("personality.unavailable")}</p> : <>
        <HStack gap={2} wrap="wrap">
          {choices.map(([label, message]) => {
            const sentence = t(message);
            return <ToggleButton key={label} label={t(label)} isPressed={text.includes(sentence)}
              isDisabled={!editable || busy} onPressedChange={() => edit(togglePersonalityChoice(draft, sentence))} />;
          })}
        </HStack>
        {editable ? <>
          <TextArea
            label={t("personality.title")}
            isLabelHidden
            value={draft}
            onChange={edit}
            rows={8}
            width="100%"
            isDisabled={busy}
            placeholder={t("personality.placeholder")}
            status={!valid ? { type: "error", message: t(value.length > 4000 ? "personality.limit" : "personality.nullCharacters") } : undefined}
          />
          {error != null && <ErrorNotice error={error} />}
          <HStack>
            <Button
              label={busy ? t("languageRegionForm.saving") : t("settings.save")}
              isDisabled={busy || !valid || !changed}
              onClick={() => void save()}
            />
          </HStack>
          {saved && <p key={saved} role="status" className="saved-feedback">{t("settings.saved")}</p>}
        </> : <p className="user-text">{text.trim() ? text : t("personality.empty")}</p>}
      </>}
    </VStack>
  );
}
