import { t } from "./i18n/runtime";
import { useState } from "react";
import { useClerk, useUser } from "@clerk/react";
import type { PhoneNumberResource } from "@clerk/shared/types";
import { Button, Dialog, DialogBody, DialogFooter, DialogHeader } from "./ui";
import { defaultCountry, displayPhone, e164 } from "./phone-number";
import { CodeField, PhoneNumberField } from "./PhoneNumberField";
import { ChinaSmsUnavailable, addChinaPhone, isChinaMobile, sendChinaPhoneCode } from "./china-sms";

/** Shared with iOS and Android: one "Not now" counts on every device. */
export const phonePromptSkippedKey = "phonePromptSkipped";

export function clerkMessage(error: unknown) {
  const first = (
    error as {
      errors?: { code?: string; longMessage?: string; message?: string }[];
    }
  )?.errors?.[0];
  if (first?.code === "form_identifier_exists")
    return t("phoneBinding.thisNumberAlreadyBelongsAnother");
  if (first?.code === "form_code_incorrect")
    return t("phoneBinding.thatCodeIsnTRight");
  if (first?.code === "form_param_format_invalid")
    return t("phoneBinding.checkNumberTryAgain");
  if (first?.code === "too_many_requests")
    return t("phoneBinding.tooManyTriesWaitMinute");
  if (first?.code === "unsupported_country_code")
    return t("phoneBinding.textCodesArenTAvailable");
  return (
    first?.longMessage ||
    first?.message ||
    (error instanceof Error && error.message) ||
    t("phoneBinding.somethingWentWrongTryAgain")
  );
}

/** Adds a verified phone number to the signed-in Clerk user so they can sign in with it next time. */
export function PhoneBindingDialog({
  prompt,
  onClose,
}: {
  /** The one-time prompt after sign-in: closing it saves the skip. From Settings it just closes. */
  prompt: boolean;
  onClose(): void;
}) {
  const { user } = useUser();
  const clerk = useClerk();
  const [country, setCountry] = useState(() =>
    defaultCountry(navigator.languages),
  );
  const [phone, setPhone] = useState("");
  const number = e164(country, phone);
  const [code, setCode] = useState("");
  const [pending, setPending] = useState<{ phoneNumber: string; resource?: PhoneNumberResource }>();
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string>();
  async function sessionToken() {
    const token = await clerk.session?.getToken();
    if (!token) throw new Error(t("phoneBinding.signAgainAddPhoneNumber"));
    return token;
  }
  async function run(step: () => Promise<void>) {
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
  const send = () =>
    run(async () => {
      if (!user || !number) return;
      if (isChinaMobile(number)) {
        try {
          await sendChinaPhoneCode(number, await sessionToken());
          setPending({ phoneNumber: number });
          setCode("");
          return;
        } catch (failure) {
          if (!(failure instanceof ChinaSmsUnavailable)) throw failure;
        }
      }
      const unverified = user.phoneNumbers.find(
        (entry) =>
          entry.phoneNumber === number &&
          entry.verification.status !== "verified",
      );
      const entry =
        unverified ?? (await user.createPhoneNumber({ phoneNumber: number }));
      const resource = await entry.prepareVerification();
      setPending({ phoneNumber: resource.phoneNumber, resource });
      setCode("");
    });
  const verify = (value = code) =>
    run(async () => {
      if (!user || !pending || busy) return;
      if (pending.resource) await pending.resource.attemptVerification({ code: value });
      else await addChinaPhone(pending.phoneNumber, value, await sessionToken());
      await user.reload();
      onClose();
    });
  // A skip that can't be saved still closes for now; the prompt returns on a later visit, as on iOS and Android.
  const skip = async () => {
    if (prompt && user) {
      setBusy(true);
      await user
        .update({
          unsafeMetadata: {
            ...user.unsafeMetadata,
            [phonePromptSkippedKey]: true,
          },
        })
        .catch(() => undefined);
    }
    onClose();
  };
  return (
    <Dialog
      isOpen
      onOpenChange={(open) => !open && !busy && void skip()}
      purpose="form"
      width="calc(var(--spacing-10) * 11)"
    >
      <DialogHeader
        title={t("phoneBinding.addYourPhoneNumber")}
        onOpenChange={(open) => !open && !busy && void skip()}
      />
      <DialogBody gap={4}>
        <p className="muted">
          {pending
            ? t("phoneBinding.enterCodeSentValue", { value: displayPhone(pending.phoneNumber) })
            : t("phoneBinding.signWithNextTimeWe")}
        </p>
        {pending ? (
          <CodeField
            value={code}
            onChange={setCode}
            onComplete={(value) => void verify(value)}
          />
        ) : (
          <PhoneNumberField
            country={country}
            text={phone}
            autoFocus
            onChange={(nextCountry, text) => {
              setCountry(nextCountry);
              setPhone(text);
            }}
            onEnter={() => number && void send()}
          />
        )}
        {error && (
          <p className="error" role="alert">
            {error}
          </p>
        )}
      </DialogBody>
      <DialogFooter>
        {pending ? (
          <>
            <Button
              label={t("phoneBinding.changeNumber")}
              variant="ghost"
              isDisabled={busy}
              onClick={() => {
                setPending(undefined);
                setError(undefined);
              }}
            />
            <Button
              label={t("phoneBinding.resendCode")}
              variant="secondary"
              isDisabled={busy}
              onClick={() => void send()}
            />
            <Button
              label={t("phoneBinding.confirm")}
              variant="primary"
              isLoading={busy}
              isDisabled={code.length < 6}
              onClick={() => void verify()}
            />
          </>
        ) : (
          <>
            <Button
              label={prompt ? t("aIConsent.notNow") : t("settings.cancel")}
              variant="ghost"
              isDisabled={busy}
              onClick={() => void skip()}
            />
            <Button
              label={t("phoneBinding.sendCode")}
              variant="primary"
              isLoading={busy}
              isDisabled={!number}
              onClick={() => void send()}
            />
          </>
        )}
      </DialogFooter>
    </Dialog>
  );
}
