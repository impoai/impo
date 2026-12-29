import { t } from "./i18n/runtime";
import { useState } from "react";
import { useClerk } from "@clerk/react";
import { chineseInterface } from "./i18n/languages";
import { useInterfaceLanguage } from "./i18n/react";
import { Button, VStack } from "./ui";
import { clerkMessage } from "./PhoneBinding";
import { socialMessage } from "./social-sign-in";

export type SocialStrategy = "oauth_apple" | "oauth_google";

/** Where the browser returns from Apple or Google; App renders Clerk's callback there. */
export const ssoCallbackPath = "/sso-callback";

/**
 * Apple and Google sign-in under the phone step, as Astryx buttons. Clerk carries the flow:
 * the browser leaves for the provider and comes back to `/app/sso-callback`; in Desktop the
 * `@clerk/electron` transport opens the system browser and returns through `impo-desktop://app/`.
 * A new account is transferred to sign-up by the same callback.
 */
export function SocialSignIn() {
  const clerk = useClerk();
  const chinese = chineseInterface(useInterfaceLanguage().language);
  const [pending, setPending] = useState<SocialStrategy>();
  const [error, setError] = useState<string>();
  async function start(strategy: SocialStrategy) {
    if (pending || !clerk.client) return;
    setPending(strategy);
    setError(undefined);
    try {
      await clerk.client.signIn.authenticateWithRedirect({
        strategy,
        redirectUrl: `/app${ssoCallbackPath}`,
        redirectUrlComplete: "/app/",
      });
    } catch (failure) {
      setError(socialMessage(failure, clerkMessage));
    } finally {
      // The browser has left for the provider, or Desktop finished or gave up.
      setPending(undefined);
    }
  }
  return (
    <VStack gap={3} width="100%">
      <Button
        label={pending === "oauth_apple" ? t("app.openingSign") : t("socialSignIn.continueWithApple")}
        variant="secondary"
        className="apple-sign-in"
        width="100%"
        icon={<AppleMark />}
        isLoading={pending === "oauth_apple"}
        isDisabled={!!pending && pending !== "oauth_apple"}
        onClick={() => void start("oauth_apple")}
      />
      {!chinese && (
        <Button
          label={pending === "oauth_google" ? t("app.openingSign") : t("socialSignIn.continueWithGoogle")}
          variant="secondary"
          width="100%"
          icon={<GoogleMark />}
          isLoading={pending === "oauth_google"}
          isDisabled={!!pending && pending !== "oauth_google"}
          onClick={() => void start("oauth_google")}
        />
      )}
      {error && (
        <p className="error" role="alert">
          {error}
        </p>
      )}
    </VStack>
  );
}

/** Google's four-colour "G"; brand marks keep their own colours in both appearances. */
function GoogleMark() {
  return (
    <svg width="18" height="18" viewBox="0 0 48 48" aria-hidden="true">
      <path fill="#EA4335" d="M24 9.5c3.54 0 6.71 1.22 9.21 3.6l6.85-6.85C35.9 2.38 30.47 0 24 0 14.62 0 6.51 5.38 2.56 13.22l7.98 6.19C12.43 13.72 17.74 9.5 24 9.5z" />
      <path fill="#4285F4" d="M46.98 24.55c0-1.57-.15-3.09-.38-4.55H24v9.02h12.94c-.58 2.96-2.26 5.48-4.78 7.18l7.73 6c4.51-4.18 7.09-10.36 7.09-17.65z" />
      <path fill="#FBBC05" d="M10.53 28.59c-.48-1.45-.76-2.99-.76-4.59s.27-3.14.76-4.59l-7.98-6.19C.92 16.46 0 20.12 0 24c0 3.88.92 7.54 2.56 10.78l7.97-6.19z" />
      <path fill="#34A853" d="M24 48c6.48 0 11.93-2.13 15.89-5.81l-7.73-6c-2.15 1.45-4.92 2.3-8.16 2.3-6.26 0-11.57-4.22-13.47-9.91l-7.98 6.19C6.51 42.62 14.62 48 24 48z" />
    </svg>
  );
}

/** Apple's mark follows the text colour, as Apple's guidelines ask. */
function AppleMark() {
  return (
    <svg width="18" height="18" viewBox="0 0 384 512" aria-hidden="true" fill="currentColor">
      <path d="M318.7 268.7c-.2-36.7 16.4-64.4 50-84.8-18.8-26.9-47.2-41.7-84.7-44.6-35.5-2.8-74.3 20.7-88.5 20.7-15 0-49.4-19.7-76.4-19.7C63.3 141.2 4 184.8 4 273.5q0 39.3 14.4 81.2c12.8 36.7 59 126.7 107.2 125.2 25.2-.6 43-17.9 75.8-17.9 31.8 0 48.3 17.9 76.4 17.9 48.6-.7 90.4-82.5 102.6-119.3-65.2-30.7-61.7-90-61.7-91.9zm-56.6-164.2c27.3-32.4 24.8-61.9 24-72.5-24.1 1.4-52 16.4-67.9 34.9-17.5 19.8-27.8 44.3-25.6 71.9 26.1 2 49.9-11.4 69.5-34.3z" />
    </svg>
  );
}
