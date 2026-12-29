import { t } from "./i18n/runtime";
import { useEffect, useState, type ReactNode } from "react";
import { useQueryClient } from "@tanstack/react-query";
import { useLocation, useNavigate, useSearchParams } from "react-router";
import { Banner } from "@astryxdesign/core/Banner";
import { CircleX, Crown, MessageCircle, Pencil, Plus, Share, ShieldCheck, User, UserRoundMinus } from "lucide-react";
import { DropdownMenu } from "@astryxdesign/core/DropdownMenu";
import { GroupInvite, GroupInviteButton, GroupInviteDialog } from "./GroupInvite";
import { CreateGroup } from "./CreateGroup";
import { ContentReportDialog } from "./ContentReport";
import { GroupMuteNotice, GroupMuteSwitch } from "./GroupMute";
import { useProfile, useSession } from "./session";
import {
  PersonAvatar,
  GroupInvitationDot,
  useActiveOwner,
  useFamily,
  useFamilyShown,
  useFamilyInvites,
  useFamilyMembers,
  useGroupBoosted,
  useRefreshFamily,
  useSwitchSpace,
} from "./FamilyContext";
import { BoostBadge, BoosterMark } from "./BoostBadge";
import { BoostPill } from "./BoostControls";
import { boostsOf, leaveBoostLine } from "./boosts";
import {
  activeMembers,
  canChangeRole,
  canDissolve,
  canInvite,
  canRemove,
  canTransferTo,
  confirmingFamilyGate,
  familyErrorMessage,
  familyText,
  invitedBy,
  isDissolveFinished,
  isManager,
  joinedOffer,
  MEMBER_LIMIT,
  memberDetail,
  memberTitle,
  open,
  pendingMembers,
  pendingTitle,
  people,
  sameOwner,
  validName,
  withMemberRole,
  type Family,
  type FamilyMember,
  type FamilyRead,
} from "./family";
import { drawnLook, keepFamily, type LookPerson } from "./spaces";
import { parseGroupPicture, setGroupPicture, type GroupPicture } from "./group-picture";
import { GroupPicturePicker } from "./GroupPicture";
import { SpaceRowPicture } from "./SpacesPage";
import { inSpaceSettings } from "./wide-navigation";
import { ApiError } from "./api/client";
import { deliverInvite, inviteActionLabel, inviteDelivery, invitePhone, keepGroupCode, keptGroupCode } from "./group-invite";
import {
  Button,
  Confirm,
  ConfirmDialog,
  Dialog,
  DialogBody,
  DialogHeader,
  EditBadge,
  ErrorNotice,
  Eyebrow,
  HStack,
  Loading,
  TextInput,
  VStack,
} from "./ui";

export function FamilySettings({ accountOnly = false, openBoost }: {
  accountOnly?: boolean;
  openBoost?: () => void;
} = {}) {
  const enabled = useFamilyShown();
  const family = useFamily(enabled);
  const profile = useProfile();
  const cache = useQueryClient();
  const [params] = useSearchParams();
  const { hash } = useLocation();
  const navigate = useNavigate();
  const { owner, spaces, joinFamily, setNewCircle } = useActiveOwner();
  const refresh = useRefreshFamily();
  const invitesOnly = params.get("invites") === "1";
  const receivedOnly = params.get("received") === "1";
  const createRequested = !accountOnly && params.get("create") === "1";
  const closeCreate = () => {
    const next = new URLSearchParams(params);
    next.delete("create");
    navigate({ search: next.toString(), hash }, { replace: true });
  };
  const [offered, setOffered] = useState<Family>();
  // A 404 may mean the gate closed (a leave here or elsewhere): the profile decides before any Try again.
  const confirming = confirmingFamilyGate(family.error, family.errorUpdatedAt, profile);
  const askProfile = confirming && !profile.isFetching;
  useEffect(() => {
    if (askProfile) void cache.invalidateQueries({ queryKey: ["/profile"] });
  }, [askProfile, cache]);
  const created = (family: Family) => {
    joinFamily(family);
    setNewCircle(family);
    navigate("/", { replace: true });
    void refresh();
  };
  if (createRequested) return <CreateGroup onCancel={closeCreate} onCreated={created} />;
  if (!enabled)
    return (
      <VStack gap={6}>
        <p className="muted" data-testid="family-unavailable">
          {familyText.notInFamily}
        </p>
      </VStack>
    );
  if (receivedOnly) return (
    <VStack gap={8}>
      {offered && <OpenOffer family={offered} onDone={() => setOffered(undefined)} />}
      <ReceivedInvites onJoined={setOffered} dedicated preferredId={params.get("invite") ?? undefined} />
    </VStack>
  );
  const readError = family.error && !confirming
    ? <ErrorNotice error={familyErrorMessage(family.error)} retry={() => void family.refetch()} />
    : null;
  const current = family.data?.family;
  const kept = owner ? spaces.families[owner.toLowerCase()] : undefined;
  const keptGroup = owner ? { id: owner, name: kept?.name ?? t("settings.group"), role: kept?.role } : undefined;
  if (invitesOnly && keptGroup && !current) {
    return (
      isManager(kept?.role) ? <GroupInvite family={keptGroup} /> : readError
    );
  }
  if (!family.data && !keptGroup) return readError ?? <Loading label={t("familySettings.loadingYourGroup")} />;
  if (invitesOnly) {
    return current && sameOwner(owner, current.id) && canInvite(current)
      ? (
        <VStack gap={4}>
          <h3>{t("smartGroup.inviteTitle")}</h3>
          <GroupInvite key={current.id} family={current} />
        </VStack>
      )
      : <p className="muted">{t("familySettings.groupOwnerCanManageInvites")}</p>;
  }
  const namedGroup = current ?? keptGroup;
  return (
    <VStack gap={8}>
      {readError}
      {offered && <OpenOffer family={offered} onDone={() => setOffered(undefined)} />}
      {namedGroup && !current && <FamilyName key={`name:${namedGroup.id.toLowerCase()}`} family={namedGroup} canRename={!!namedGroup.role} />}
      {current ? (
        <FamilyDetail key={`detail:${current.id.toLowerCase()}`} family={current}
          name={<FamilyName key={`name:${current.id.toLowerCase()}`} family={current} canRename={!!current.role}
            openBoost={openBoost} />} />
      ) : keptGroup ? (
        <VStack gap={2}>
          <Eyebrow>{kept?.count === undefined ? t("familySettings.members") : people(kept.count)}</Eyebrow>
          {!!kept?.people.length && <KeptMembers people={kept.people} />}
          {isManager(kept?.role) && <GroupInviteButton family={keptGroup} />}
        </VStack>
      ) : !accountOnly && <CreateGroup onCreated={created} />}
      <ReceivedInvites onJoined={setOffered} />
    </VStack>
  );
}

function OpenOffer({ family, onDone }: { family: Family; onDone: () => void }) {
  const { owner } = useActiveOwner();
  const switchSpace = useSwitchSpace();
  const navigate = useNavigate();
  if (sameOwner(owner, family.id)) return null;
  return (
    <Banner
      status="success"
      title={joinedOffer(family.name)}
      collapsible={false}
      endContent={
        <HStack gap={2}>
          <Button label={t("aIConsent.notNow")} variant="ghost" onClick={onDone} />
          <Button
            label={open(family.name)}
            variant="primary"
            onClick={() => void switchSpace(family.id, () => {
              navigate("/");
              onDone();
            })}
            data-testid="family-open-offer"
          />
        </HStack>
      }
      data-testid="family-switch-offer"
    />
  );
}

/** Invites to someone else's Family, for the invitee to accept or decline. */
function ReceivedInvites({ onJoined, dedicated, preferredId }: {
  onJoined: (family: Family) => void;
  dedicated?: boolean;
  preferredId?: string;
}) {
  const { api } = useSession();
  const refresh = useRefreshFamily();
  const query = useFamilyInvites();
  const [answering, setAnswering] = useState<{ id: string; accept: boolean }>();
  const [error, setError] = useState<string>();
  const listed = query.data?.invites ?? [];
  const preferred = listed.find((invite) => sameOwner(invite.id, preferredId));
  const invites = preferred ? [preferred, ...listed.filter((invite) => invite !== preferred)] : listed;
  const readError = query.error && <ErrorNotice error={familyErrorMessage(query.error)} retry={() => void query.refetch()} />;
  if (!invites.length)
    return readError || (dedicated
      ? query.isPending ? <Loading label={t("familySettings.loadingInvitations")} /> : <p className="muted">{t("familySettings.noInvitations")}</p>
      : null);
  const respond = async (id: string, accept: boolean) => {
    setAnswering({ id, accept });
    setError(undefined);
    try {
      const result = await api
        .forOwner(undefined)
        .mutate<{ family?: Family }>(`/family/invites/${encodeURIComponent(id)}/${accept ? "accept" : "decline"}`, {});
      if (accept && result.family) onJoined(result.family);
    } catch (cause) {
      setError(familyErrorMessage(cause));
    } finally {
      // An expired or withdrawn invite answers 404; reading again drops it too.
      await refresh();
      setAnswering(undefined);
    }
  };
  return (
    <VStack gap={3} as="section" aria-label={t("familySettings.groupInvites")}>
      {!dedicated && <Eyebrow>{t("familySettings.invites")}</Eyebrow>}
      {readError}
      <ul className="family-list">
        {invites.map((invite) => (
          <li key={invite.id} className="surface family-invite">
            <HStack gap={3} vAlign="center">
              <PersonAvatar name={invite.from.name} imageUrl={invite.from.imageUrl} size={36} />
              <p className="grow">{invitedBy(invite)}</p>
              <GroupInvitationDot />
            </HStack>
            <HStack gap={2} wrap="wrap">
              <Button
                label={t("familySettings.decline")}
                variant="secondary"
                isLoading={answering?.id === invite.id && !answering.accept}
                isDisabled={!!answering}
                onClick={() => void respond(invite.id, false)}
              />
              <Button
                label={answering?.id === invite.id && answering.accept ? t("familySettings.joining") : t("familySettings.accept")}
                variant="primary"
                isLoading={answering?.id === invite.id && answering.accept}
                isDisabled={!!answering}
                onClick={() => void respond(invite.id, true)}
              />
            </HStack>
          </li>
        ))}
      </ul>
      {error && <ErrorNotice error={error} />}
    </VStack>
  );
}

function FamilyDetail({ family, name }: {
  family: Family;
  name: ReactNode;
}) {
  const members = useFamilyMembers();
  const { api } = useSession();
  const cache = useQueryClient();
  const { owner, spaces, switchTo, keep, dropFamily } = useActiveOwner();
  const refresh = useRefreshFamily();
  const [choosingOwner, setChoosingOwner] = useState(false);
  const [transfer, setTransfer] = useState<{ member: FamilyMember; leave: boolean }>();
  const [transferring, setTransferring] = useState(false);
  const [transferError, setTransferError] = useState<string>();
  const [inviting, setInviting] = useState(false);
  const [removing, setRemoving] = useState<FamilyMember>();
  const [promoting, setPromoting] = useState<FamilyMember>();
  const [changingRole, setChangingRole] = useState<string>();
  const [roleError, setRoleError] = useState<string>();
  const [withdrawing, setWithdrawing] = useState<FamilyMember>();
  const [inviteNotice, setInviteNotice] = useState<string>();
  const kept = spaces.families[family.id.toLowerCase()];
  const list = activeMembers(members.data?.members ?? []);
  const pending = canInvite(family) ? pendingMembers(members.data?.members ?? []) : [];
  const removable = list.filter((member) => canRemove(member, family));
  const successors = list.filter((member) => canTransferTo(member, family));
  async function changeRole(member: FamilyMember, role: "admin" | "member") {
    if (changingRole || !canChangeRole(member, family)) return false;
    setRoleError(undefined);
    setChangingRole(member.id);
    try {
      const changed = await api.forOwner(family.id).setMemberRole(member.id, role, api.controller.signal);
      api.controller.signal.throwIfAborted();
      await cache.cancelQueries({ queryKey: ["family", "members"] });
      api.controller.signal.throwIfAborted();
      cache.setQueryData<{ members: FamilyMember[] }>(["family", "members"], (current) => current && ({
        members: withMemberRole(current.members, changed),
      }));
      return true;
    } catch (error) {
      if (!api.controller.signal.aborted) setRoleError(familyErrorMessage(error));
      return false;
    } finally {
      setChangingRole(undefined);
      if (!api.controller.signal.aborted) void refresh();
    }
  }
  async function shareTextInvite(member: FamilyMember) {
    setInviteNotice(undefined);
    try {
      const code = keptGroupCode(api.account, family.id) ?? await api.forOwner(family.id).ensureGroupCode(api.controller.signal);
      if (api.controller.signal.aborted) return;
      keepGroupCode(api.account, family.id, code);
      const result = await deliverInvite(family.name, code, invitePhone(api.controller.signal, family.id, member.id));
      if (result === "copied") setInviteNotice(t("groupInvite.inviteTextCopied"));
    } catch {
      if (!api.controller.signal.aborted) setInviteNotice(t("groupInvite.couldnTShareInviteTry"));
    }
  }
  const memberActions = (member: FamilyMember) => [
    ...(!canChangeRole(member, family) ? [] : member.role === "admin"
      ? [{ label: t("familySettings.removeAdmin"), icon: <User />, isDisabled: !!changingRole,
        onClick: () => void changeRole(member, "member") }]
      : [{ label: t("familySettings.makeAdmin"), icon: <ShieldCheck />, isDisabled: !!changingRole, onClick: () => {
        setRoleError(undefined);
        setPromoting(member);
      } }]),
    ...(canTransferTo(member, family) ? [{ label: t("familySettings.makeOwner"), icon: <Crown />, onClick: () => {
      setTransferError(undefined);
      setTransfer({ member, leave: false });
    } }] : []),
  ];
  const closePromotion = () => {
    if (changingRole) return;
    setPromoting(undefined);
    setRoleError(undefined);
  };
  const pendingActions = (member: FamilyMember) => {
    const withdraw = { label: t("groupInvite.cancelInvite"), icon: <CircleX />, variant: "destructive" as const,
      onClick: () => setWithdrawing(member) };
    const send = {
      label: inviteActionLabel(), icon: inviteDelivery() === "sms" ? <MessageCircle /> : <Share />,
      isDisabled: family.members > (family.memberLimit ?? MEMBER_LIMIT),
      onClick: () => void shareTextInvite(member),
    };
    return member.delivery === "text" ? [{ type: "section" as const,
      title: t("groupInvite.phoneNotOnImpo", { phone: member.contact ?? pendingTitle(member) }), items: [send, withdraw],
    }] : [send, withdraw];
  };
  async function transferOwnership() {
    if (!transfer || transferring || !canTransferTo(transfer.member, family)) return;
    setTransferError(undefined);
    setTransferring(true);
    const groupApi = api.forOwner(family.id);
    try {
      const { family: changed } = await groupApi.mutate<{ family: Family }>("/family/transfer", { memberId: transfer.member.id }, "POST", api.controller.signal);
      api.controller.signal.throwIfAborted();
      await Promise.all([
        cache.cancelQueries({ queryKey: ["family", "family"] }),
        cache.cancelQueries({ queryKey: ["family", "members"] }),
      ]);
      api.controller.signal.throwIfAborted();
      cache.setQueryData<FamilyRead>(["family", "family"], (current) => current ? { ...current, family: changed } : current);
      cache.setQueryData<{ members: FamilyMember[] }>(["family", "members"], (current) => current && ({
        members: current.members.map((member) => member.id === transfer.member.id
          ? { ...member, role: "owner" } : member.role === "owner" ? { ...member, role: "member" } : member),
      }));
      keep((state) => keepFamily(state, family.id, { role: changed.role, name: changed.name }));
      if (transfer.leave) {
        await groupApi.mutate("/family/leave", {}, "POST", api.controller.signal);
        api.controller.signal.throwIfAborted();
        dropFamily(family.id);
        if (sameOwner(owner, family.id)) {
          switchTo(undefined);
        }
      }
      setTransfer(undefined);
    } catch (error) {
      if (!api.controller.signal.aborted)
        setTransferError(error instanceof ApiError && error.code === "family_creation_limit"
          ? t("familySettings.transferLimit", { name: memberTitle(transfer.member) })
          : familyErrorMessage(error));
    } finally {
      setTransferring(false);
      if (!api.controller.signal.aborted) void refresh();
    }
  }

  return (
    <VStack gap={6}>
      <VStack gap={2} as="section" aria-labelledby="family-members-title">
        <Eyebrow>
          <span id="family-members-title">{people(members.data ? list.length : kept?.count ?? family.members)}</span>
        </Eyebrow>
        {members.error && (
          <ErrorNotice error={familyErrorMessage(members.error)} retry={() => void members.refetch()} />
        )}
        {members.data ? (
          <ul className="family-member-grid" aria-label={t("familySettings.members")} data-testid="family-members">
            {list.map((member) => {
              const actions = memberActions(member);
              return (
                <li key={member.id} data-member-status={member.status}>
                  {actions.length ? (
                    <DropdownMenu hasChevron={false}
                      button={{ label: memberLabel(member), variant: "ghost", className: "family-member-cell",
                        children: <MemberFace member={member} /> }}
                      items={actions} />
                  ) : <div className="family-member-cell"><MemberFace member={member} /></div>}
                </li>
              );
            })}
            {pending.map((member) => (
              <li key={member.id} data-member-status={member.status}>
                <DropdownMenu hasChevron={false}
                  button={{ label: pendingTitle(member), variant: "ghost", className: "family-member-cell",
                    children: <MemberFace member={member} /> }}
                  items={pendingActions(member)} />
              </li>
            ))}
            {canInvite(family) && <>
              <li>
                <Button label={t("groupInvite.invitePeople")} variant="ghost" className="family-member-cell"
                  onClick={() => setInviting(true)} data-testid="family-invite">
                  <MemberCell title={t("groupInvite.invitePeople")} wraps picture={<span className="family-member-control"><Plus /></span>} />
                </Button>
              </li>
              <li>
                <DropdownMenu hasChevron={false}
                  button={{ label: t("familySettings.removeMembers"), variant: "ghost", className: "family-member-cell",
                    isDisabled: !removable.length,
                    children: <MemberCell title={t("familySettings.remove")}
                      picture={<span className="family-member-control"><UserRoundMinus /></span>} /> }}
                  items={removable.map((member) => ({ label: memberTitle(member), variant: "destructive" as const,
                    onClick: () => setRemoving(member) }))} />
              </li>
            </>}
          </ul>
        ) : kept?.people.length ? (
          <KeptMembers people={kept.people} />
        ) : members.isPending ? <Loading label={t("familySettings.loadingMembers")} /> : null}
        {roleError && !promoting && <ErrorNotice error={roleError} />}
        {inviteNotice && <small role="status">{inviteNotice}</small>}
      </VStack>
      {name}
      {inviting && <GroupInviteDialog family={family} close={() => setInviting(false)} />}
      {removing && <RemoveMember member={removing} family={family} close={() => setRemoving(undefined)} />}
      {withdrawing && <ConfirmDialog open onOpenChange={(next) => { if (!next) setWithdrawing(undefined); }}
        label={t("groupInvite.cancelInvite")} cancelLabel={t("familySettings.keep")}
        title={t("groupInvite.cancelInviteQuestion")} description={withdrawing.contact ?? memberTitle(withdrawing)}
        action={async () => {
          await api.forOwner(family.id).mutate(`/family/members/${encodeURIComponent(withdrawing.id)}`, {}, "DELETE", api.controller.signal);
          cache.setQueryData<{ members: FamilyMember[] }>(["family", "members"], (known) => known && ({
            members: known.members.filter((row) => row.id !== withdrawing.id),
          }));
          void members.refetch();
        }} />}
      {promoting && <Dialog isOpen onOpenChange={(next) => { if (!next) closePromotion(); }} width={420}>
        <DialogHeader title={t("familySettings.makeAdminQuestion", { name: memberTitle(promoting) })}
          onOpenChange={(next) => { if (!next) closePromotion(); }} />
        <DialogBody>
          <VStack gap={3}>
            <p>{t("familySettings.adminPowers")}</p>
            {roleError && <ErrorNotice error={roleError} />}
            <HStack hAlign="end" gap={2}>
              <Button label={t("settings.cancel")} isDisabled={!!changingRole} onClick={closePromotion} />
              <Button label={t("familySettings.makeAdmin")} variant="primary" isLoading={changingRole === promoting.id}
                onClick={() => void changeRole(promoting, "admin").then((done) => { if (done) setPromoting(undefined); })} />
            </HStack>
          </VStack>
        </DialogBody>
      </Dialog>}
      <VStack gap={2} as="section" aria-label={t("familySettings.youThisGroup")}>
        <Eyebrow>{t("familySettings.youThisGroup")}</Eyebrow>
        <GroupMuteSwitch family={family} />
        <GroupMuteNotice />
      </VStack>
      <LeaveOrDelete family={family} members={members.data?.members} chooseSuccessor={successors.length > 0 ? () => {
        setTransferError(undefined);
        setChoosingOwner(true);
      } : undefined} />
      <Dialog isOpen={choosingOwner} onOpenChange={setChoosingOwner} width={420}>
        <DialogHeader title={t("familySettings.chooseOwner")} onOpenChange={setChoosingOwner} />
        <DialogBody>
          <VStack gap={2}>
            {successors.map((member) => <Button key={member.id} label={memberTitle(member)} className="fills-width" onClick={() => {
              setChoosingOwner(false);
              setTransfer({ member, leave: true });
            }} />)}
          </VStack>
        </DialogBody>
      </Dialog>
      {transfer && <Dialog isOpen onOpenChange={(open) => { if (!open && !transferring) setTransfer(undefined); }} width={420}>
        <DialogHeader title={t("familySettings.makeOwnerQuestion", { name: memberTitle(transfer.member) })}
          onOpenChange={(open) => { if (!open && !transferring) setTransfer(undefined); }} />
        <DialogBody>
          <VStack gap={3}>
            <p>{t(transfer.leave ? "groupRules.transferLeave" : "familySettings.transferPlan", { name: memberTitle(transfer.member) })}</p>
            {transfer.leave && leaveBoostLine(members.data?.members, "self") && <p>{leaveBoostLine(members.data?.members, "self")}</p>}
            {transferError && <ErrorNotice error={transferError} />}
            <HStack hAlign="end" gap={2}>
              <Button label={t("settings.cancel")} isDisabled={transferring} onClick={() => setTransfer(undefined)} />
              {family.role === "owner" && <Button label={t(transfer.leave ? "familySettings.transferLeave" : "familySettings.makeOwner")}
                variant="primary" isLoading={transferring} onClick={() => void transferOwnership()} />}
            </HStack>
          </VStack>
        </DialogBody>
      </Dialog>}
    </VStack>
  );
}

function KeptMembers({ people }: { people: LookPerson[] }) {
  return (
    <ul className="family-list" aria-label={t("familySettings.members")}>
      {people.map((person, index) => (
        <li key={index}>
          <HStack gap={3} vAlign="center" className="family-member">
            <PersonAvatar name={person.name} imageUrl={person.imageUrl} size={36} />
            <span className="row-title">{person.name}</span>
          </HStack>
        </li>
      ))}
    </ul>
  );
}

/** The Family's name with a pencil to rename it (any member), and what a Family is. */
function FamilyName({ family, canRename = true, openBoost }: {
  family: Pick<Family, "id" | "name"> & Partial<Pick<Family, "role" | "boosts">>;
  canRename?: boolean;
  openBoost?: () => void;
}) {
  const { search } = useLocation();
  const { api } = useSession();
  const cache = useQueryClient();
  const { owner, keep, spaces } = useActiveOwner();
  const refresh = useRefreshFamily();
  const [renaming, setRenaming] = useState(false);
  const [name, setName] = useState(family.name);
  const [choosingPicture, setChoosingPicture] = useState(false);
  const [pictureBusy, setPictureBusy] = useState(false);
  const [pictureError, setPictureError] = useState<string>();
  const look = drawnLook(family.id, spaces, {});
  const keptPicture = look.kind === "family" ? look.picture : undefined;
  const boosted = useGroupBoosted(family.id);
  const savePicture = async (picture: GroupPicture | null) => {
    if (pictureBusy || !canRename) return;
    setPictureBusy(true);
    setPictureError(undefined);
    keep((state) => keepFamily(state, family.id, { picture }));
    try {
      const changed = await setGroupPicture(api, family.id, picture, api.controller.signal);
      if (api.controller.signal.aborted) return;
      const answered = parseGroupPicture(changed.picture);
      const key = ["family", "family"];
      await cache.cancelQueries({ queryKey: key });
      if (api.controller.signal.aborted) return;
      cache.setQueryData<FamilyRead>(key, (known) => known?.family?.id === changed.id ? { ...known, family: changed } : known);
      keep((state) => keepFamily(state, family.id, { picture: answered === undefined ? picture : answered }));
      void refresh();
      setChoosingPicture(false);
    } catch (cause) {
      keep((state) => keepFamily(state, family.id, { picture: keptPicture ?? null }));
      setPictureError(familyErrorMessage(cause));
    } finally {
      setPictureBusy(false);
    }
  };
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string>();
  const save = async () => {
    const valid = validName(name);
    if (busy || !valid || !canRename || valid === family.name) return;
    setBusy(true);
    setError(undefined);
    try {
      const { family: renamed } = await api.forOwner(family.id).mutate<{ family: Family }>("/family", { name: valid }, "PATCH", api.controller.signal);
      if (api.controller.signal.aborted) return;
      const key = ["family", "family"];
      await cache.cancelQueries({ queryKey: key });
      if (api.controller.signal.aborted) return;
      cache.setQueryData<FamilyRead>(key, (known) => ({ ...known, family: renamed }));
      keep((state) => keepFamily(state, family.id, { name: renamed.name }));
      void refresh();
      setRenaming(false);
    } catch (cause) {
      setError(familyErrorMessage(cause));
    } finally {
      setBusy(false);
    }
  };
  if (renaming)
    return (
      <VStack gap={2} as="section" aria-label={t("familySettings.renameGroup")}>
        <TextInput
          label={t("familySettings.groupName")}
          value={name}
          onChange={(value) => {
            setName(value);
            setError(undefined);
          }}
          onEnter={() => void save()}
          isDisabled={busy}
          hasAutoFocus
          width="100%"
          status={error ? { type: "error", message: error } : undefined}
        />
        <HStack gap={2}>
          <Button label={t("settings.cancel")} variant="secondary" isDisabled={busy} onClick={() => setRenaming(false)} />
          <Button
            label={busy ? t("languageRegionForm.saving") : t("settings.save")}
            variant="primary"
            isLoading={busy}
            isDisabled={!validName(name) || validName(name) === family.name || !canRename}
            onClick={() => void save()}
          />
        </HStack>
      </VStack>
    );
  return (
    <VStack gap={2} as="section" aria-label={t("settings.group")}>
      <HStack gap={2} vAlign="center">
        <button type="button" className="group-picture-button" aria-label={t("groupPicture.change")} disabled={!canRename}
          onClick={() => { setPictureError(undefined); setChoosingPicture(true); }} data-testid="family-picture"
          data-boosted={boosted || undefined}>
          <SpaceRowPicture choice={{ look, boosted }} size={48} />
          {canRename && <EditBadge />}
        </button>
        <VStack className="space-title-line" gap={1}>
          <h3 data-testid="family-name">
            {family.name}
          </h3>
          {openBoost && sameOwner(owner, family.id)
            ? inSpaceSettings(search) ? null
            : <HStack><BoostPill boosted={boosted} count={family.boosts} open={openBoost} /></HStack>
            : <BoostBadge boosted={boosted} labeled />}
        </VStack>
        {canRename && <Button
          label={t("familySettings.renameGroup")}
          isIconOnly
          variant="ghost"
          icon={<Pencil />}
          onClick={() => {
            setName(family.name);
            setRenaming(true);
          }}
        />}
      </HStack>
      {choosingPicture && <GroupPicturePicker current={keptPicture} account={api.account} busy={pictureBusy} error={pictureError}
        done={(picture) => void savePicture(picture)} clear={() => void savePicture(null)} close={() => setChoosingPicture(false)} />}
      {/* What a Family is, for the person who was invited into one and never saw the create form. */}
      <p className="muted settings-help">{familyText.about}</p>
    </VStack>
  );
}

const memberLabel = (member: FamilyMember) => [
  member.person?.self ? t("familySettings.titleYou", { title: memberTitle(member) }) : memberTitle(member),
  boostsOf(member) > 0 ? t("boost.booster") : undefined,
].filter(Boolean).join(", ");

function MemberCell({ title, detail, mark, picture, wraps }: {
  title: string;
  detail?: string;
  mark?: ReactNode;
  picture: ReactNode;
  wraps?: boolean;
}) {
  return (
    <span className="family-member-cell-body">
      <span aria-hidden="true">{picture}</span>
      <span className="family-member-cell-title" data-wraps={wraps || undefined}>{title}</span>
      {(detail || mark) && <span className="family-member-detail">{mark}{detail && <small>{detail}</small>}</span>}
    </span>
  );
}

const memberTitleYou = (member: FamilyMember) =>
  member.person?.self ? t("familySettings.titleYou", { title: memberTitle(member) }) : memberTitle(member);

function MemberFace({ member }: { member: FamilyMember }) {
  const pending = member.status === "pending";
  return <MemberCell title={pending ? pendingTitle(member) : memberTitleYou(member)} detail={memberDetail(member)}
    mark={boostsOf(member) > 0 ? <BoosterMark /> : undefined}
    picture={<PersonAvatar name={member.person?.name ?? (pending ? pendingTitle(member) : memberTitle(member))}
      imageUrl={member.person?.imageUrl} size={46} />} />;
}

function RemoveMember({ member, family, close }: { member: FamilyMember; family: Family; close: () => void }) {
  const { api } = useSession();
  const refresh = useRefreshFamily();
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string>();
  const title = memberTitle(member);
  const remove = async () => {
    setBusy(true);
    setError(undefined);
    try {
      await api.forOwner(family.id).mutate(`/family/members/${encodeURIComponent(member.id)}`, {}, "DELETE", api.controller.signal);
      close();
      await refresh();
    } catch (cause) {
      setError(familyErrorMessage(cause));
    } finally {
      setBusy(false);
    }
  };
  return (
    <Dialog isOpen purpose="form" width={420} onOpenChange={(next) => !next && !busy && close()}>
      <DialogHeader
        title={t("familySettings.removeTitle2", { title })}
        onOpenChange={(next) => !next && !busy && close()}
      />
      <DialogBody>
        <p>{familyText.removeWarning}</p>
        {leaveBoostLine(undefined, member) && <p>{leaveBoostLine(undefined, member)}</p>}
        <HStack hAlign="end" gap={2}>
          <Button label={t("familySettings.keep")} isDisabled={busy} onClick={close} />
          <Button
            label={t("familySettings.removeFromGroup")}
            variant="destructive"
            isLoading={busy}
            onClick={() => void remove()}
          />
        </HStack>
        {error && <ErrorNotice error={error} />}
      </DialogBody>
    </Dialog>
  );
}

/** Leaving and deleting are rare and final: quiet text at the end of the page, never its main button. */
function LeaveOrDelete({ family, members, chooseSuccessor }: {
  family: Family;
  members?: FamilyMember[];
  chooseSuccessor?: () => void;
}) {
  const { api } = useSession();
  const groupApi = api.forOwner(family.id);
  const refresh = useRefreshFamily();
  const { owner, switchTo, dropFamily } = useActiveOwner();
  const [reporting, setReporting] = useState(false);
  const ended = async () => {
    dropFamily(family.id);
    if (sameOwner(owner, family.id)) switchTo(undefined);
    else await refresh();
  };
  return (
    <VStack className="family-quiet-actions action-group">
      {family.role === "owner" ? (chooseSuccessor && <Button label={t("familySettings.leaveGroup")} variant="secondary" onClick={chooseSuccessor} />) : <Confirm
        label={t("familySettings.leaveGroup")}
        triggerVariant="secondary"
        title={t("familySettings.leaveName", { name: family.name })}
        description={[familyText.leaveWarning, leaveBoostLine(members, "self")].filter(Boolean).join(" ")}
        action={async () => {
          await groupApi.mutate("/family/leave", {}, "POST", api.controller.signal).catch((cause) => {
            throw new Error(familyErrorMessage(cause));
          });
          await ended();
        }}
      />}
      {canDissolve(family) && (
        <>
          <Confirm
            label={t("familySettings.deleteGroup")}
            triggerVariant="secondary"
            triggerClassName="settings-signout"
            title={familyText.dissolveTitle}
            description={familyText.dissolveWarning}
            action={async () => {
              await groupApi
                .mutate("/family", { confirm: true }, "DELETE", api.controller.signal)
                .catch((cause: unknown) => {
                  if (!isDissolveFinished(cause)) throw new Error(familyErrorMessage(cause));
                });
              await ended();
            }}
          />
        </>
      )}
      <Button label={t("report.group")} variant="secondary" onClick={() => setReporting(true)} />
      {reporting && <ContentReportDialog target={{ owner: family.id }} close={() => setReporting(false)} />}
    </VStack>
  );
}
