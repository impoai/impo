/** Words for a failed Apple or Google sign-in; anything else is Clerk's own message. */
export function socialMessage(failure: unknown, clerkMessage: (failure: unknown) => string) {
  const code =
    (failure as { code?: string })?.code ??
    (failure as { errors?: { code?: string }[] })?.errors?.[0]?.code;
  const message = String((failure as { message?: string })?.message ?? "");
  if (/cancel/i.test(message) || code === "oauth_access_denied")
    return "Sign-in was cancelled. Try again when you're ready.";
  if (/timed out/i.test(message)) return "Sign-in took too long. Try again.";
  return clerkMessage(failure);
}
