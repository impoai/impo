import { t } from "./i18n/runtime";
import { useState } from "react";
import { useClerk } from "@clerk/react";
import type { SignInResource, SignUpResource } from "@clerk/shared/types";
import { Button, HStack, VStack } from "./ui";
import { CodeField, PhoneNumberField } from "./PhoneNumberField";
import { clerkMessage } from "./PhoneBinding";
import { defaultCountry, displayPhone, e164 } from "./phone-number";
import { ChinaSmsUnavailable, chinaSignInTicket, isChinaMobile, sendChinaSignInCode } from "./china-sms";

type Pending =
  | { kind: "signIn"; attempt: SignInResource; number: string }
  | { kind: "signUp"; attempt: SignUpResource; number: string }
  | { kind: "china"; number: string };

/**
 * The phone step of Web and Desktop sign-in, the same field and code screen as iOS and Android:
 * a known number signs in with an SMS code, an unknown one signs up with it.
 */
export function PhoneSignIn({ onSignedIn }: { onSignedIn(): void }) {
  const clerk = useClerk();
  const [country, setCountry] = useState(() =>
    defaultCountry(navigator.languages),
  );
  const [phone, setPhone] = useState("");
  const [code, setCode] = useState("");
  const [pending, setPending] = useState<Pending>();
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string>();
  const number = e164(country, phone);
  async function run(step: () => Promise<void>) {
    if (busy) return;
    setBusy(true);
    setError(undefined);
    try {
      await step();
    } catch (failure) {
      setError(clerkMessage(failure));
    } finally {
      setBusy(false);
    }
  }
  const send = (target = pending?.number ?? number) =>
    run(async () => {
      if (!target || !clerk.client) return;
      if (isChinaMobile(target)) {
        try {
          await sendChinaSignInCode(target);
          setPending({ kind: "china", number: target });
          setCode("");
          return;
        } catch (failure) {
          if (!(failure instanceof ChinaSmsUnavailable)) throw failure;
        }
      }
      try {
        const attempt = await clerk.client.signIn.create({
          identifier: target,
        });
        const factor = attempt.supportedFirstFactors?.find(
          (entry) => entry.strategy === "phone_code",
        );
        if (!factor || factor.strategy !== "phone_code")
          throw new Error(t("phoneSignIn.signWithAppleGoogleOr"));
        await attempt.prepareFirstFactor({
          strategy: "phone_code",
          phoneNumberId: factor.phoneNumberId,
        });
        setPending({ kind: "signIn", attempt, number: target });
      } catch (failure) {
        if (!isUnknownIdentifier(failure)) throw failure;
        const attempt = await clerk.client.signUp.create({
          phoneNumber: target,
        });
        await attempt.preparePhoneNumberVerification({
          strategy: "phone_code",
        });
        setPending({ kind: "signUp", attempt, number: target });
      }
      setCode("");
    });
  const verify = (value = code) =>
    run(async () => {
      if (!pending) return;
      const result =
        pending.kind === "china"
          ? await clerk.client!.signIn.create({
              strategy: "ticket",
              ticket: await chinaSignInTicket(pending.number, value),
            })
          : pending.kind === "signIn"
          ? await pending.attempt.attemptFirstFactor({
              strategy: "phone_code",
              code: value,
            })
          : await pending.attempt.attemptPhoneNumberVerification({
              code: value,
            });
      if (result.status !== "complete" || !result.createdSessionId) {
        setCode("");
        throw new Error(
          t("phoneSignIn.thisAccountNeedsAnotherStep"),
        );
      }
      await clerk.setActive({ session: result.createdSessionId });
      onSignedIn();
    });
  return (
    <VStack gap={3} width="100%">
      {pending ? (
        <>
          <p className="muted">
            {t("phoneSignIn.enterCodeSent")} {displayPhone(pending.number)}.
          </p>
          <CodeField
            value={code}
            onChange={setCode}
            onComplete={(value) => void verify(value)}
          />
          <Button
            label={t("phoneSignIn.verify")}
            variant="primary"
            width="100%"
            isLoading={busy}
            isDisabled={code.length < 6}
            onClick={() => void verify()}
          />
          <HStack gap={2} hAlign="center">
            <Button
              label={t("phoneBinding.resendCode")}
              variant="ghost"
              isDisabled={busy}
              onClick={() => void send()}
            />
            <Button
              label={t("phoneBinding.changeNumber")}
              variant="ghost"
              isDisabled={busy}
              onClick={() => {
                setPending(undefined);
                setError(undefined);
              }}
            />
          </HStack>
        </>
      ) : (
        <>
          <PhoneNumberField
            country={country}
            text={phone}
            autoFocus
            onChange={(nextCountry, text) => {
              setCountry(nextCountry);
              setPhone(text);
            }}
            onEnter={() => number && void send(number)}
          />
          <Button
            label={t("settings.continue")}
            variant="primary"
            width="100%"
            isLoading={busy}
            isDisabled={!number}
            onClick={() => void send(number!)}
          />
        </>
      )}
      {error && (
        <p className="error" role="alert">
          {error}
        </p>
      )}
      {/* Clerk runs its Cloudflare Turnstile bot check for sign-ups here. */}
      <div id="clerk-captcha" />
    </VStack>
  );
}

function isUnknownIdentifier(error: unknown) {
  return (
    (error as { errors?: { code?: string }[] })?.errors?.[0]?.code ===
    "form_identifier_not_found"
  );
}
