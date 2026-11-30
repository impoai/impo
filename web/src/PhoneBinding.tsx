import { useState } from "react";
import { useUser } from "@clerk/react";
import type { PhoneNumberResource } from "@clerk/shared/types";
import { Button, Dialog, DialogBody, DialogFooter, DialogHeader } from "./ui";
import { defaultCountry, displayPhone, e164 } from "./phone-number";
import { CodeField, PhoneNumberField } from "./PhoneNumberField";

/** Shared with iOS and Android: one "Not now" counts on every device. */
export const phonePromptSkippedKey = "phonePromptSkipped";

export function clerkMessage(error: unknown) {
  const first = (
    error as {
      errors?: { code?: string; longMessage?: string; message?: string }[];
    }
  )?.errors?.[0];
  if (first?.code === "form_identifier_exists")
    return "This number already belongs to another Impo account.";
  if (first?.code === "form_code_incorrect")
    return "That code isn't right. Check it and try again.";
  if (first?.code === "form_param_format_invalid")
    return "Check the number and try again.";
  if (first?.code === "too_many_requests")
    return "Too many tries. Wait a minute and try again.";
  return (
    first?.longMessage ||
    first?.message ||
    (error instanceof Error && error.message) ||
    "Something went wrong. Try again."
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
  const [country, setCountry] = useState(() =>
    defaultCountry(navigator.languages),
  );
  const [phone, setPhone] = useState("");
  const number = e164(country, phone);
  const [code, setCode] = useState("");
  const [pending, setPending] = useState<PhoneNumberResource>();
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string>();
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
      const unverified = user.phoneNumbers.find(
        (entry) =>
          entry.phoneNumber === number &&
          entry.verification.status !== "verified",
      );
      const entry =
        unverified ?? (await user.createPhoneNumber({ phoneNumber: number }));
      setPending(await entry.prepareVerification());
      setCode("");
    });
  const verify = (value = code) =>
    run(async () => {
      if (!user || !pending || busy) return;
      await pending.attemptVerification({ code: value });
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
        title="Add your phone number"
        onOpenChange={(open) => !open && !busy && void skip()}
      />
      <DialogBody gap={4}>
        <p className="muted">
          {pending
            ? `Enter the code sent to ${displayPhone(pending.phoneNumber)}.`
            : "Sign in with it next time. We'll text you a code to confirm it."}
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
              label="Change number"
              variant="ghost"
              isDisabled={busy}
              onClick={() => {
                setPending(undefined);
                setError(undefined);
              }}
            />
            <Button
              label="Resend code"
              variant="secondary"
              isDisabled={busy}
              onClick={() => void send()}
            />
            <Button
              label="Confirm"
              variant="primary"
              isLoading={busy}
              isDisabled={code.length < 6}
              onClick={() => void verify()}
            />
          </>
        ) : (
          <>
            <Button
              label={prompt ? "Not now" : "Cancel"}
              variant="ghost"
              isDisabled={busy}
              onClick={() => void skip()}
            />
            <Button
              label="Send code"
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
