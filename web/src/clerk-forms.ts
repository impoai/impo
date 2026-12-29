import type { EnvironmentResource } from "@clerk/shared/types";

type Attempt = { identifier?: unknown; supported_first_factors?: { strategy: string }[] | null } | null;
type Answer = {
  payload?: {
    response?: (Attempt & { sign_in?: Attempt }) | null;
    client?: { sign_in?: Attempt } | null;
    meta?: { client?: { sign_in?: Attempt } | null };
  } | null;
};
type ClerkCore = { __internal_onAfterResponse?: (hook: (request: unknown, response?: Answer) => void) => void };

const emailOnly = new WeakSet<ClerkCore>();

function withoutPhoneCodes(core: ClerkCore | null | undefined) {
  if (!core?.__internal_onAfterResponse || emailOnly.has(core)) return;
  emailOnly.add(core);
  core.__internal_onAfterResponse((_request, answer) => {
    const { response, client, meta } = answer?.payload ?? {};
    for (const attempt of [response, response?.sign_in, client?.sign_in, meta?.client?.sign_in]) {
      if (!attempt?.supported_first_factors || typeof attempt.identifier !== "string" || attempt.identifier.startsWith("+")) continue;
      attempt.supported_first_factors = attempt.supported_first_factors.filter((factor) => factor.strategy !== "phone_code");
    }
  });
}

const settings = (clerk: unknown) =>
  (clerk as { __internal_environment?: EnvironmentResource | null }).__internal_environment?.userSettings;

export function withoutGoogle(clerk: unknown): () => void {
  const google = settings(clerk)?.social?.oauth_google;
  if (!google) return () => {};
  const { enabled } = google;
  google.enabled = false;
  return () => {
    google.enabled = enabled;
  };
}

export function withoutPhone(clerk: unknown): () => void {
  withoutPhoneCodes((clerk as { clerkjs?: ClerkCore | null }).clerkjs);
  const phone = settings(clerk)?.attributes.phone_number;
  if (!phone) return () => {};
  const { enabled, used_for_first_factor } = phone;
  Object.assign(phone, { enabled: false, used_for_first_factor: false });
  return () => {
    Object.assign(phone, { enabled, used_for_first_factor });
  };
}
