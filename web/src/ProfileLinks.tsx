import { t } from "./i18n/runtime";
import { useState } from "react";
import { useQueryClient } from "@tanstack/react-query";
import {
  Briefcase,
  Code,
  Globe,
  Image,
  MessageCircle,
  Smartphone,
} from "lucide-react";
import type { LucideIcon } from "lucide-react";
import {
  Button,
  Dialog,
  DialogBody,
  DialogFooter,
  DialogHeader,
  ErrorNotice,
  TextInput,
  VStack,
} from "./ui";
import { savePersonalProfile, saveProfile, usePersonalAPI, useSession } from "./session";
import type { Profile, ProfileLinks } from "./api/types";
import { filledLinks } from "./profile-links";

export { filledLinks, needsLinksPrompt } from "./profile-links";

/** The same kinds, order and hints as iOS and Android (contracts/client-protocol.md, Profile links and research). */
export const profileLinkKinds: {
  kind: keyof ProfileLinks;
  title: string;
  placeholder: string;
  icon: LucideIcon;
}[] = [
  { kind: "github", title: "GitHub", get placeholder() { return t("profileLinks.username"); }, icon: Code },
  { kind: "x", title: "X", get placeholder() { return t("profileLinks.username2"); }, icon: MessageCircle },
  {
    kind: "linkedin",
    title: "LinkedIn",
    placeholder: "linkedin.com/in/name",
    icon: Briefcase,
  },
  {
    kind: "instagram",
    title: "Instagram",
    get placeholder() { return t("profileLinks.username2"); },
    icon: Image,
  },
  {
    kind: "website",
    get title() { return t("profileLinks.website"); },
    placeholder: "yourname.com",
    icon: Globe,
  },
  {
    kind: "phone",
    get title() { return t("profileLinks.phone"); },
    placeholder: "+1 415 555 2671",
    icon: Smartphone,
  },
];

export function ProfileLinksForm({
  links,
  onChange,
}: {
  links: ProfileLinks;
  onChange(links: ProfileLinks): void;
}) {
  return (
    <VStack gap={3} className="profile-links">
      {profileLinkKinds.map(({ kind, title, placeholder }) => (
        <TextInput key={kind} label={title} type="text" placeholder={placeholder} value={links[kind] ?? ""} onChange={(value) => onChange({ ...links, [kind]: value })} width="100%" />
      ))}
    </VStack>
  );
}

/**
 * Saves the user's name to Brief settings, then the links to the profile. The order matters:
 * research reads the name when the links are saved, and phone sign-ups have no other name.
 */
export function useSaveAboutYou(profile: Profile, personal = false) {
  const { api } = useSession();
  const personalApi = usePersonalAPI();
  const cache = useQueryClient();
  return async (
    name: string,
    links: ProfileLinks,
    patch: Record<string, unknown> = {},
  ) => {
    const trimmed = name.trim().slice(0, 100);
    const change = {
      ...patch,
      ...(trimmed && trimmed !== (profile.displayName ?? "").trim()
        ? { displayName: trimmed }
        : {}),
      links: filledLinks(links),
      linksPrompted: true,
    };
    if (personal) await savePersonalProfile(personalApi, cache, change);
    else await saveProfile(api, cache, change);
  };
}

/** "Help me get to know you.": the last onboarding step and the one-time prompt share these fields. */
export function AboutYouFields({
  name,
  onName,
  links,
  onLinks,
}: {
  name: string;
  onName(name: string): void;
  links: ProfileLinks;
  onLinks(links: ProfileLinks): void;
}) {
  return (
    <VStack gap={4} width="100%">
      <TextInput
        label={t("settings.yourName")}
        placeholder={t("settings.yourName")}
        width="100%"
        value={name}
        onChange={(value) => onName(value.slice(0, 100))}
      />
      <ProfileLinksForm links={links} onChange={onLinks} />
    </VStack>
  );
}

const aboutYouLede = () =>
  t("profileLinks.sharePublicProfileOrTwo");

/** The one-time sheet over Main Chat for accounts that onboarded before this step existed. */
export function ProfileLinksPrompt({
  profile,
  suggestedName,
}: {
  profile: Profile;
  suggestedName: string;
}) {
  const { api } = useSession();
  const cache = useQueryClient();
  const save = useSaveAboutYou(profile);
  const [name, setName] = useState(profile.displayName || suggestedName);
  const [links, setLinks] = useState<ProfileLinks>({});
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>();
  const [closed, setClosed] = useState(false);
  if (closed) return null;
  async function skip() {
    setClosed(true);
    try {
      // Not now keeps a typed name: skipping is about the links.
      if (name.trim() && name.trim() !== (profile.displayName ?? "").trim())
        await api.mutate(
          "/today/settings",
          { displayName: name.trim() },
          "PUT",
        );
      await api.mutate("/profile", { linksPrompted: true }, "PATCH");
      await cache.invalidateQueries({ queryKey: ["/profile"] });
    } catch {}
  }
  async function finish() {
    setBusy(true);
    setError(undefined);
    try {
      await save(name, links);
      setClosed(true);
    } catch (e) {
      setError(e);
    } finally {
      setBusy(false);
    }
  }
  const ready = !!name.trim() || !!Object.keys(filledLinks(links)).length;
  return (
    <Dialog
      isOpen
      onOpenChange={(open) => !open && !busy && void skip()}
      purpose="form"
      width="calc(var(--spacing-10) * 11)"
    >
      <DialogHeader
        title={t("profileLinks.helpMeGetKnowYou")}
        onOpenChange={(open) => !open && !busy && void skip()}
      />
      <DialogBody gap={4}>
        <p className="muted">{aboutYouLede()}</p>
        <AboutYouFields
          name={name}
          onName={setName}
          links={links}
          onLinks={setLinks}
        />
        {!!error && <ErrorNotice error={error} />}
      </DialogBody>
      <DialogFooter>
        <Button
          label={t("aIConsent.notNow")}
          variant="ghost"
          isDisabled={busy}
          onClick={() => void skip()}
        />
        <Button
          label={t("settings.save")}
          variant="primary"
          isLoading={busy}
          isDisabled={!ready}
          onClick={() => void finish()}
        />
      </DialogFooter>
    </Dialog>
  );
}

/** Settings → Your links: editing runs research again when the links change. */
export function ProfileLinksEditor({ profile, includeName = true }: { profile: Profile; includeName?: boolean }) {
  const save = useSaveAboutYou(profile, true);
  const [name, setName] = useState(profile.displayName ?? "");
  const [links, setLinks] = useState<ProfileLinks>(profile.links ?? {});
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>();
  const [saved, setSaved] = useState(false);
  return (
    <VStack gap={4}>
      {includeName ? <AboutYouFields name={name} onName={setName} links={links} onLinks={setLinks} /> : <ProfileLinksForm links={links} onChange={setLinks} />}
      <p className="muted settings-help">
        {t("profileLinks.leaveFieldEmptyRemoveI")}
      </p>
      {!!error && <ErrorNotice error={error} />}
      <Button
        label={t("settings.save")}
        variant="primary"
        width="100%"
        isLoading={busy}
        onClick={async () => {
          setBusy(true);
          setError(undefined);
          setSaved(false);
          try {
            await save(includeName ? name : profile.displayName ?? "", links);
            setSaved(true);
          } catch (e) {
            setError(e);
          } finally {
            setBusy(false);
          }
        }}
      />
      {saved && (
        <p role="status" className="muted settings-help">
          {t("settings.saved")}
        </p>
      )}
    </VStack>
  );
}
