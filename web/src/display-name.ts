import type { Profile } from "./api/types";

export const DISPLAY_NAME_LIMIT = 100;

export const needsDisplayName = (profile: Pick<Profile, "displayName"> | undefined) =>
  profile !== undefined && !profile.displayName?.trim();

export function validDisplayName(raw: string): string | undefined {
  const name = raw.trim();
  return name && name.length <= DISPLAY_NAME_LIMIT && !name.includes("\0") ? name : undefined;
}

export const signInDisplayName = (...parts: (string | null | undefined)[]) =>
  parts.map((part) => part?.trim()).filter(Boolean).join(" ");
