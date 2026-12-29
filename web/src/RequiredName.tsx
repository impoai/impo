import { t } from "./i18n/runtime";
import { useRef, useState } from "react";
import { useQueryClient } from "@tanstack/react-query";
import { needsDisplayName, validDisplayName } from "./display-name";
import { saveProfile, useSession } from "./session";
import { Button, ErrorNotice, TextInput, VStack } from "./ui";

export function RequiredName({ agent, onSaved }: { agent: string; onSaved?: () => void }) {
  const { api, signInName, firstName } = useSession();
  const cache = useQueryClient();
  const [draft, setDraft] = useState<string>();
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>();
  const saving = useRef(false);
  const value = draft ?? signInName ?? firstName;
  const name = validDisplayName(value);
  const save = async () => {
    if (!name || saving.current) return;
    saving.current = true;
    setBusy(true);
    setError(undefined);
    try {
      const profile = await saveProfile(api, cache, { displayName: name });
      if (needsDisplayName(profile)) throw new Error(t("requiredName.couldnTSaveYourName"));
      if (!api.controller.signal.aborted) onSaved?.();
    } catch (cause) {
      setError(cause);
    } finally {
      saving.current = false;
      setBusy(false);
    }
  };
  return (
    <VStack as="main" className="onboarding" hAlign="center" vAlign="center">
      <VStack className="welcome" gap={5}>
        <VStack gap={2}>
          <h1>{t("requiredName.whatShouldPeopleCallYou")}</h1>
          <p className="lede">{t("requiredName.description", { agent })}</p>
        </VStack>
        <TextInput
          label={t("requiredName.name")}
          autoComplete="name"
          hasAutoFocus
          isDisabled={busy}
          width="100%"
          value={value}
          onChange={(next) => { setDraft(next); setError(undefined); }}
          onEnter={() => void save()}
          status={value.trim() && !name ? { type: "error", message: t("requiredName.enterName1100Characters") } : undefined}
        />
        {!!error && <ErrorNotice error={error} />}
        <Button label={busy ? t("languageRegionForm.saving") : error ? t("app.tryAgain") : t("settings.continue")}
          variant="primary" width="100%" isDisabled={!name} isLoading={busy} onClick={() => void save()} />
      </VStack>
    </VStack>
  );
}
