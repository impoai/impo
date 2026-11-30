import { useState, type ReactNode } from "react";
import { useQueryClient } from "@tanstack/react-query";
import { ShieldCheck } from "lucide-react";
import { Button, Confirm, ErrorNotice, Eyebrow, HStack, VStack } from "./ui";
import { savePersonalProfile, usePersonalAPI, usePersonalProfile, useSession } from "./session";
import { ImpoMark } from "./ImpoMark";

/**
 * The AI data disclosure (contracts/client-protocol.md, AI data consent; the App Store's Guidelines
 * 5.1.1(i) and 5.1.2(i), shared by every client). The copy is the contract's `aiDisclosure`, word for word.
 */
export const aiDisclosure = {
  title: "Allow AI processing?",
  intro:
    "Impo is an AI agent. To answer you and to write your Moments posts, Rewind notes and memories, Impo sends your data to the AI services below. Nothing is sent until you allow it.",
  sent: [
    "Your messages, voice messages, photos and files",
    "Rewind recordings, their transcripts and places",
    "Your location, when a question depends on where you are",
    "Data you ask about from your connections, such as calendar events, Health records, reminders, contacts and email",
    "For Moments, about every four hours during the day: new email, events and other changes in the online apps you connect, such as Gmail and Google Calendar",
    "Your profile: name, languages, city, time zone, links and memories",
    "If you turn on Photo Recap: a text summary of what your photos show (counts, dates, cities, kinds of place, labels), never the photos",
    "In a group: your shared location and trail, and copies of the photos you share there, when someone in the group asks the group's agent",
  ],
  recipients: [
    ["Rebyte", "runs Impo's agent and passes each request to the model that answers it."],
    ["DeepSeek", "answers and writes your Moments posts and memories in Balanced mode."],
    ["Anthropic (Claude)", "does the same in Power mode."],
    [
      "Google (Gemini)",
      "turns voice and Rewinds into text, talks with you in Calls and Gadget Live, writes Rewind notes, makes images on Impo Pro, reads replies aloud and indexes memories for search.",
    ],
    ["ByteDance (Seedream)", "makes images on the Free plan, through Rebyte."],
    ["ByteDance (Doubao)", "turns voice into text when it is your voice input service (the default for Chinese)."],
    ["Other models", "only when an Impo Pro owner picks one in Power mode: OpenAI (GPT), Google (Gemini), xAI (Grok), Zhipu (GLM), Alibaba (Qwen) or Moonshot (Kimi), through Rebyte."],
  ] as const,
  closing:
    "Impo shares your data with them only to provide these features. You can withdraw in Settings > Privacy & AI data at any time; Impo then stops sending data.",
  privacyURL: "https://impo.ai/privacy/#ai",
};

export function AIDisclosureText() {
  return (
    <VStack gap={4} className="ai-disclosure">
      <ShieldCheck size={24} strokeWidth={1.5} aria-hidden />
      <h2>{aiDisclosure.title}</h2>
      <p>{aiDisclosure.intro}</p>
      <VStack gap={2}>
        <h3>What is sent</h3>
        <ul>
          {aiDisclosure.sent.map((item) => (
            <li key={item}>{item}</li>
          ))}
        </ul>
      </VStack>
      <VStack gap={2}>
        <h3>Who receives it</h3>
        <ul>
          {aiDisclosure.recipients.map(([name, role]) => (
            <li key={name}>
              <b>{name}</b> {role}
            </li>
          ))}
        </ul>
      </VStack>
      <p className="muted">{aiDisclosure.closing}</p>
      <a href={aiDisclosure.privacyURL} target="_blank" rel="noreferrer">
        Read the privacy policy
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
export function AIConsentGate({ deleteAccount }: { deleteAccount: (close: () => void) => ReactNode }) {
  const { signOut } = useSession();
  const setConsent = useSetAIConsent();
  const [reviewing, setReviewing] = useState(true);
  const [deleting, setDeleting] = useState(false);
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
  if (deleting) return <VStack className="onboarding">{deleteAccount(() => setDeleting(false))}</VStack>;
  if (reviewing)
    return (
      <VStack className="onboarding">
        <VStack className="welcome" gap={6}>
          <AIDisclosureText />
          {!!error && <ErrorNotice error={error} />}
          <Button
            label="Allow"
            variant="primary"
            width="100%"
            className="welcome-action"
            isLoading={busy}
            onClick={() => void allow()}
          />
          <Button label="Not now" variant="ghost" width="100%" isDisabled={busy} onClick={() => setReviewing(false)} />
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
          <h1>AI is off</h1>
          <p className="lede">
            Impo's chat, Rewind, Moments and memories need AI services to work, so they stay off until you allow AI
            processing. Your account and data are kept. You can also sign out or delete your account.
          </p>
        </VStack>
        <Button label="Review" variant="primary" width="100%" className="welcome-action" onClick={() => setReviewing(true)} />
        <HStack gap={2} hAlign="center">
          <Button label="Sign out" variant="secondary" onClick={() => void signOut()} />
          <Button label="Delete account" variant="ghost" onClick={() => setDeleting(true)} />
        </HStack>
      </VStack>
    </VStack>
  );
}

/** Settings > Privacy & AI data: the account's choice, the disclosure, and Allow or Withdraw. */
export function AIDataSharingSetting() {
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
      <Eyebrow>AI data sharing</Eyebrow>
      <p>
        {allowed
          ? "Allowed. Impo sends your data to the AI services below to provide its features."
          : "Not allowed. Impo sends nothing to AI services, and its AI features are off."}
      </p>
      <AIDisclosureText />
      {!!error && <ErrorNotice error={error} />}
      {allowed ? (
        <Confirm
          title="Withdraw AI processing?"
          description="Impo stops sending your data to AI services. Chat, Rewind, Moments and memories turn off, and an active Rewind stops. Your account and data are kept."
          label="Withdraw"
          triggerVariant="secondary"
          action={async () => {
            // Nothing more may go to an AI service, so a Mac Rewind stops first.
            await window.impoDesktop?.rewindStop().catch(() => undefined);
            await setConsent(false);
          }}
        />
      ) : (
        <Button label="Allow" variant="primary" isLoading={busy} onClick={() => void allow()} />
      )}
    </VStack>
  );
}
