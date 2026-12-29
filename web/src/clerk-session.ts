/**
 * Impo never uses a Clerk active organization; the context is the `Impo-Owner` header (contracts/family.md, "Why a
 * header, not Clerk's active organization"). Clerk still gives a new session one when the person signs in while in a
 * Family, and Clerk JS names the session's cached one in every token request. Once that Family is dissolved, or the
 * person leaves or is removed, Clerk answers each request 404 `organization_not_found_or_unauthorized` until the page
 * reloads. So a session that names an organization is set to none first, by one request per session, as on iOS.
 */
export type PersonalSessionClerk = {
  readonly session?: {
    readonly id: string;
    readonly lastActiveOrganizationId: string | null;
  } | null;
  setActive(params: { session: string; organization: null }): Promise<unknown>;
};

export function personalSessionToken(
  clerk: PersonalSessionClerk,
  getToken: (options: { skipCache: boolean }) => Promise<string | null>,
): (refresh: boolean) => Promise<string | null> {
  let clearing: { session: string; done: Promise<unknown> } | undefined;
  return async (refresh) => {
    const session = clerk.session;
    if (session?.lastActiveOrganizationId) {
      if (clearing?.session !== session.id) {
        const done = clerk
          .setActive({ session: session.id, organization: null })
          .finally(() => {
            if (clearing?.done === done) clearing = undefined;
          });
        clearing = { session: session.id, done };
      }
      await clearing.done;
    }
    return getToken({ skipCache: refresh });
  };
}

export type KeptLogin = { account: string; sessionId: string };
const keptLoginKey = "impo:kept-login";

export function readKeptLogin(storage: Pick<Storage, "getItem"> | undefined): KeptLogin | undefined {
  try {
    const value = JSON.parse(storage?.getItem(keptLoginKey) ?? "null");
    if (typeof value?.account === "string" && typeof value.sessionId === "string" &&
        /^[\w-]{1,128}$/.test(value.account) && /^[\w-]{1,128}$/.test(value.sessionId))
      return { account: value.account, sessionId: value.sessionId };
  } catch {}
}

export function writeKeptLogin(login: KeptLogin | undefined, storage: Pick<Storage, "setItem" | "removeItem"> | undefined) {
  try {
    if (login) storage?.setItem(keptLoginKey, JSON.stringify(login));
    else storage?.removeItem(keptLoginKey);
  } catch {}
}

export const matchesLogin = (a: KeptLogin, b: KeptLogin) => a.account === b.account && a.sessionId === b.sessionId;

export type PushRevocation = { installationId: string; registrationId: string };
export type PendingSignOut = KeptLogin & { push?: PushRevocation };
export const signOutKey = (sessionId: string) => `impo:sign-out:${sessionId}`;

export function readPendingSignOut(storage: Pick<Storage, "getItem"> | undefined, identity: KeptLogin): PendingSignOut | undefined {
  try {
    const value = JSON.parse(storage?.getItem(signOutKey(identity.sessionId)) ?? "null");
    if (value && matchesLogin(value, identity)) {
      const push = value.push;
      return typeof push?.installationId === "string" && typeof push.registrationId === "string"
        ? { ...identity, push: { installationId: push.installationId, registrationId: push.registrationId } }
        : identity;
    }
  } catch {}
}

export function keepPendingSignOut(storage: Pick<Storage, "setItem" | "removeItem"> | undefined, work: PendingSignOut, done = false) {
  try {
    const key = signOutKey(work.sessionId);
    if (done) storage?.removeItem(key);
    else storage?.setItem(key, JSON.stringify(work));
  } catch {}
}

export function clerkRestoreDecision(loaded: boolean, status: string, account?: string | null, sessionId?: string | null) {
  if (!loaded || status !== "ready") return "keep";
  return account && sessionId ? "signed-in" : "signed-out";
}
