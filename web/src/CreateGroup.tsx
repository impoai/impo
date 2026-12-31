import { useQuery } from "@tanstack/react-query";
import { useRef, useState } from "react";
import { applyScene, circleName, sceneName, usesSceneName, type CircleDraft } from "./circle-scenes";
import { CircleSceneChoices } from "./CircleScenes";
import { CircleSceneTile } from "./CircleSceneTile";
import { NAME_LIMIT, familyErrorMessage, familyText, type Family, type FamilyMember, type FamilyPerson } from "./family";
import { useRefreshFamily } from "./FamilyContext";
import { inviteContact, invitePhone } from "./group-invite";
import { defaultCountry } from "./phone-number";
import { CountryPicker } from "./PhoneNumberField";
import { t } from "./i18n/runtime";
import { useAccountRequests, useSession } from "./session";
import { Button, ErrorNotice, HStack, Select, TextInput, VStack } from "./ui";

export function CreateGroup({ onCreated, onCancel }: {
  onCreated: (family: Family) => void;
  onCancel?: () => void;
}) {
  const { account, email, phone, api: { controller: { signal } } } = useSession();
  const { api, cache } = useAccountRequests();
  const refresh = useRefreshFamily();
  const { data } = useQuery({
    queryKey: ["family", "people", account],
    queryFn: ({ signal }) => api.get<{ people: { person: FamilyPerson; groups: string[] }[] }>("/family/people", signal),
  }, cache);
  const people = (data?.people ?? []).filter(({ person }) => !person.self && person.userId && person.userId !== account);
  const [personId, setPersonId] = useState("");
  const [contactText, setContactText] = useState("");
  const [country, setCountry] = useState(() => defaultCountry(navigator.languages));
  const contact = inviteContact(contactText, country);
  const isSelf = contact && ("email" in contact ? contact.email.toLowerCase() === email.toLowerCase() : contact.phone === phone);
  const known = people.find(({ person }) => person.userId === personId);
  const typed = !contact || isSelf ? undefined : "phone" in contact ? { ...contact, awaitAccount: true } : contact;
  const initialInvite = known ? { userId: known.person.userId } : !personId ? typed : undefined;
  const [invited, setInvited] = useState(false);
  const [draft, setDraft] = useState<CircleDraft>({ scene: "blank", typedName: "" });
  const [created, setCreated] = useState<Family>();
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string>();
  const [requestId] = useState(() => crypto.randomUUID());
  const pending = useRef(false);
  const automatic = usesSceneName(draft);
  const name = circleName(draft);

  async function create() {
    if (!name || pending.current || (!invited && !initialInvite)) return;
    pending.current = true;
    setBusy(true);
    setError(undefined);
    let made = created;
    let sent = invited;
    try {
      let member: FamilyMember | undefined;
      if (!made) {
        const result = await api.mutate<{ family: Family; initialInvite?: FamilyMember }>("/family", { name, initialInvite }, "POST", signal);
        signal.throwIfAborted();
        made = result.family;
        member = result.initialInvite;
        setCreated(made);
        void refresh();
      }
      if (!sent && initialInvite) {
        if (!member && !made.pending) {
          member = (await api.forOwner(made.id).mutate<{ member: FamilyMember }>("/family/members", initialInvite, "POST", signal)).member;
          signal.throwIfAborted();
        }
        if (member?.status === "pending" && "phone" in initialInvite) invitePhone(signal, made.id, member.id, initialInvite.phone);
        sent = true;
        setInvited(true);
      }
      if (draft.scene !== "blank" || name !== made.name) {
        made = await applyScene(api, made.id, {
          scene: draft.scene, name: name === made.name ? undefined : name, requestId, signal,
        });
        signal.throwIfAborted();
      }
      onCreated(made);
    } catch (cause) {
      if (!signal.aborted) setError(sent ? t("circleScene.setupFailed") : familyErrorMessage(cause));
    } finally {
      pending.current = false;
      setBusy(false);
    }
  }

  return (
    <VStack gap={4} as="section" className="circle-create" aria-labelledby="family-create-title" data-testid="family-create">
      <VStack gap={2}>
        <h2 className="page-title" id="family-create-title">{t("circleScene.createTitle")}</h2>
        <p className="muted">{t("circleScene.createDetail")}</p>
      </VStack>
      <fieldset disabled={busy} className="circle-create-fields">
        <VStack gap={2} padding={3} className="surface">
          {people.length > 0 && <Select label={t("groupInvite.invitePeople")} value={personId || "contact"}
            width="100%" hasSearch={people.length > 8} isDisabled={busy || invited}
            options={[{ value: "contact", label: t("groupInvite.contact") },
              ...people.map(({ person, groups }) => ({ value: person.userId, label: person.name, description: groups.join(", ") }))]}
            onChange={value => setPersonId(!value || value === "contact" ? "" : value)} />}
          {!personId && <HStack gap={2} vAlign="end">
            {!busy && !invited && /^[\d().\-\s]+$/.test(contactText.trim()) && <CountryPicker country={country} onSelect={setCountry} />}
            <TextInput label={t("groupInvite.emailOrPhone")} autoComplete="off" value={contactText} isDisabled={busy || invited}
              onChange={value => setContactText(value.slice(0, 254))} width="100%" />
          </HStack>}
          {!personId && isSelf && <small role="alert">{t("circleScene.inviteSelf")}</small>}
        </VStack>
        <HStack className="surface circle-name-card" gap={3} vAlign="start">
          <CircleSceneTile scene={draft.scene} size={64} />
          <VStack gap={1} className="grow">
            <HStack gap={2} vAlign="center">
              <b className="grow" aria-hidden="true">{t("familySettings.groupName")}</b>
              {automatic && <small className="circle-auto-name">{t("circleScene.autoName")}</small>}
            </HStack>
            <TextInput label={t("familySettings.groupName")} isLabelHidden placeholder={sceneName(draft.scene)} width="100%" hasClear
              value={draft.typedName} isDisabled={busy} data-testid="family.name.field"
              onChange={(typed) => setDraft((current) => ({ ...current, typedName: [...typed].slice(0, NAME_LIMIT).join("") }))} />
            <small role={name ? undefined : "alert"}>{automatic ? t("circleScene.leaveEmpty", { name: sceneName(draft.scene) })
              : name ? t("circleScene.ownNameStays") : familyText.invalidName}</small>
          </VStack>
        </HStack>
        <CircleSceneChoices chosen={draft.scene} choose={(scene) => setDraft((current) => ({ ...current, scene }))} />
      </fieldset>
      <VStack className="circle-create-dock" gap={2}>
        {error && !busy && <ErrorNotice error={error} />}
        <HStack className="circle-create-bar" gap={2} vAlign="center">
          <CircleSceneTile scene={draft.scene} size={40} />
          <b className="grow">{name ?? draft.typedName}</b>
          {created && invited ? <Button label={t("circleScene.skipSetup")} variant="ghost" isDisabled={busy} onClick={() => onCreated(created)}
            data-testid="family.setup.skip" />
            : onCancel && <Button label={t("settings.cancel")} variant="ghost" isDisabled={busy} onClick={onCancel} data-testid="family.create.cancel" />}
          <Button label={t(busy ? "familySettings.creating" : "circle.create")} variant="primary" isLoading={busy} isDisabled={busy || !name || (!invited && !initialInvite)}
            onClick={() => void create()} data-testid="family-create-submit" />
        </HStack>
      </VStack>
    </VStack>
  );
}
