import { t } from "./i18n/runtime";
/** Words for a failed Apple or Google sign-in; anything else is Clerk's own message. */
export function socialMessage(failure: unknown, clerkMessage: (failure: unknown) => string) {
  const code =
    (failure as { code?: string })?.code ??
    (failure as { errors?: { code?: string }[] })?.errors?.[0]?.code;
  const message = String((failure as { message?: string })?.message ?? "");
  if (/cancel/i.test(message) || code === "oauth_access_denied")
    return t("socialSignIn.signWasCancelledTryAgain");
  if (/timed out/i.test(message)) return t("socialSignIn.signTookTooLongTry");
  return clerkMessage(failure);
}
