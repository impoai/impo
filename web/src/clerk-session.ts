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
