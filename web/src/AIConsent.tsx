import { t } from "./i18n/runtime";
import { useInterfaceLanguage } from "./i18n/react";
import { useState, type ReactNode } from "react";
import { useQueryClient } from "@tanstack/react-query";
import { useLocation, useNavigate } from "react-router";
import { ShieldCheck } from "lucide-react";
import { Button, Confirm, ErrorNotice, Eyebrow, HStack, VStack } from "./ui";
import { savePersonalProfile, usePersonalAPI, usePersonalProfile, useSession } from "./session";
import { ImpoMark } from "./ImpoMark";
import { aiDisclosure, disclosureRecipients } from "./ai-disclosure";

export function AIDisclosureText() {
  const { language } = useInterfaceLanguage();
  return (
    <VStack gap={4} className="ai-disclosure">
      <ShieldCheck size={24} strokeWidth={1.5} aria-hidden />
      <h2>{aiDisclosure.title}</h2>
      <p>{aiDisclosure.intro}</p>
      <VStack gap={2}>
        <h3>{t("aIConsent.whatSent")}</h3>
        <ul>
          {aiDisclosure.sent.map((item) => (
            <li key={item}>{item}</li>
          ))}
        </ul>
      </VStack>
      <VStack gap={2}>
        <h3>{t("aIConsent.whoReceives")}</h3>
        <ul>
          {disclosureRecipients(language).map(([name, role]) => (
            <li key={name}>
              <b>{t(name)}</b> {t(role)}
            </li>
          ))}
        </ul>
      </VStack>
      <p className="muted">{aiDisclosure.closing}</p>
      <a href={aiDisclosure.privacyURL} target="_blank" rel="noreferrer">
        {t("aIConsent.readPrivacyPolicy")}
      </a>
    </VStack>
  );
}

/** Records the account's choice; the server refuses AI work without it. */
function useSetAIConsent() {
  const api = usePersonalAPI();
  const cache = useQueryClient();
  return (allow: boolean) => savePersonalProfile(api, cache, { aiConsent: allow });
}

/**
 * In place of the app while the account has not agreed: the disclosure with Allow and Not now,
 * then what is off and why. A new account sees it before onboarding.
 */
export function AIConsentGate({ settings }: { settings: (close: () => void) => ReactNode }) {
  const { signOut, api } = useSession();
  const setConsent = useSetAIConsent();
  const [reviewing, setReviewing] = useState(true);
  const location = useLocation();
  const navigate = useNavigate();
  const [showSettings, setShowSettings] = useState(location.pathname === "/settings");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>();
  async function allow() {
    setBusy(true);
    setError(undefined);
    try {
      await setConsent(true);
    } catch (e) {
      setError(e);
    } finally {
      setBusy(false);
    }
  }
  if (showSettings) return settings(() => {
    setShowSettings(false);
    setReviewing(false);
  });
  if (reviewing)
    return (
      <VStack className="onboarding">
        <VStack className="welcome" gap={6}>
          <AIDisclosureText />
          {!!error && <ErrorNotice error={t("aIConsent.couldNotSaveChoice")} />}
          <Button
            label={t("desktop.main.allow")}
            variant="primary"
            width="100%"
            className="welcome-action"
            isLoading={busy}
            onClick={() => void allow()}
          />
          <Button label={t("aIConsent.notNow")} variant="ghost" width="100%" isDisabled={busy} onClick={() => setReviewing(false)} />
        </VStack>
      </VStack>
    );
  return (
    <VStack className="onboarding">
      <VStack className="welcome" gap={6}>
        <span className="welcome-mark" aria-hidden="true">
          <ImpoMark />
        </span>
        <VStack gap={2}>
          <h1>{t("aIConsent.aiOff")}</h1>
          <p className="lede">
            {t("aIConsent.impoSChatRewindMoments")}
          </p>
        </VStack>
        {!api.owner && <Button label={t("app.rewind")} variant="secondary" width="100%" onClick={() => navigate("/rewind")} />}
        <Button label={t("aIConsent.review")} variant="primary" width="100%" className="welcome-action" onClick={() => setReviewing(true)} />
        <Button label={t("app.settings")} variant="secondary" width="100%" onClick={() => setShowSettings(true)} />
        <HStack gap={2} hAlign="center">
          <Button label={t("settings.signOut")} variant="secondary" onClick={() => void signOut()} />
          <Button label={t("settings.deleteAccount")} variant="ghost" onClick={() => {
            navigate({ pathname: location.pathname, hash: "#delete-account" }, { replace: true });
            setShowSettings(true);
          }} />
        </HStack>
      </VStack>
    </VStack>
  );
}

/** Settings > Privacy & AI data: the account's choice, the disclosure, and Allow or Withdraw. */
export function AIDataSharingSetting() {
  const { account } = useSession();
  const profile = usePersonalProfile();
  const setConsent = useSetAIConsent();
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>();
  const allowed = profile.data?.aiConsent === true;
  async function allow() {
    setBusy(true);
    setError(undefined);
    try {
      await setConsent(true);
    } catch (e) {
      setError(e);
    } finally {
      setBusy(false);
    }
  }
  return (
    <VStack gap={4}>
      <Eyebrow>{t("aIConsent.aiDataSharing")}</Eyebrow>
      <p>
        {allowed
          ? t("aIConsent.allowedImpoSendsYourData")
          : t("aIConsent.notAllowedImpoSendsNothing")}
      </p>
      <AIDisclosureText />
      {!!error && <ErrorNotice error={t("aIConsent.couldNotSaveChoice")} />}
      {allowed ? (
        <Confirm
          native={false}
          title={t("aIConsent.withdrawAiProcessing")}
          description={t("aIConsent.impoStopsSendingYourData")}
          label={t("aIConsent.withdraw")}
          triggerVariant="secondary"
          action={async () => {
            if (!window.impoDesktop?.rewindHistory) await window.impoDesktop?.rewindStop().catch(() => undefined);
            else await window.impoDesktop.rewindNotes?.({ account, action: "disable" }).catch(() => undefined);
            await setConsent(false);
          }}
        />
      ) : (
        <Button label={t("desktop.main.allow")} variant="primary" isLoading={busy} onClick={() => void allow()} />
      )}
    </VStack>
  );
}
