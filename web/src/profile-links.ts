import type { Profile, ProfileLinks } from "./api/types";

/** Only the filled links, trimmed: the whole set `PATCH /profile` expects. */
export function filledLinks(links: ProfileLinks): ProfileLinks {
  return Object.fromEntries(
    Object.entries(links)
      .map(([kind, value]) => [kind, value?.trim()])
      .filter(([, value]) => value),
  );
}

/** The one-time ask: an onboarded account that never saved a link nor chose Not now. */
export function needsLinksPrompt(profile: Profile) {
  return (
    profile.onboarded &&
    profile.linksPrompted === false &&
    !Object.keys(filledLinks(profile.links ?? {})).length
  );
}
