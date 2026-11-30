import { useEffect, useState } from "react";
import { useQueryClient } from "@tanstack/react-query";
import { useSearchParams } from "react-router";
import { Banner } from "@astryxdesign/core/Banner";
import { DropdownMenu, DropdownMenuItem } from "@astryxdesign/core/DropdownMenu";
import { Copy, Pencil, Share } from "lucide-react";
import { useProfile, useSession } from "./session";
import { useFamilyJoin } from "./FamilyJoin";
import { ApiError } from "./api/client";
import { StripePlan } from "./StripePlan";
import {
  FamilyMark,
  PersonAvatar,
  useActiveOwner,
  useFamily,
  useFamilyEnabled,
  useFamilyInvites,
  useFamilyMembers,
  useSwitchSpace,
} from "./FamilyContext";
import {
  canCreateFamily,
  canDissolve,
  canInvite,
  canLeave,
  canRemove,
  confirmingFamilyGate,
  familyErrorMessage,
  familyText,
  hasPersonal,
  invitedBy,
  inviteMessage,
  isDissolveFinished,
  joinedOffer,
  lostFamilyNotice,
  mayJoin,
  memberDetail,
  memberTitle,
  open,
  people,
  sameOwner,
  seatsLeft,
  shortDate,
  validName,
  type Family,
  type FamilyMember,
  type InviteCode,
} from "./family";
import {
  Button,
  Confirm,
  Dialog,
  DialogBody,
  DialogHeader,
  ErrorNotice,
  Eyebrow,
  HStack,
  Loading,
  Switch,
  TextInput,
  VStack,
} from "./ui";

/** Every Family read and the profile (the gate) refetch after a change, as the `family` notice would. */
function useRefreshFamily() {
  const cache = useQueryClient();
  return () =>
    Promise.all([
      cache.invalidateQueries({ queryKey: ["family"] }),
      cache.invalidateQueries({ queryKey: ["family-invites"] }),
      cache.invalidateQueries({ queryKey: ["/profile"] }),
    ]);
}

/**
 * Settings → Family (contracts/family.md, contracts/family-everyday.md): the Family's name and people, invites by
 * code, the invites the person received, joining with a code, leaving and deleting. The page has no switch of its
 * own: right after creating or joining it offers "Open {Family}" once. The same sections as iOS FamilyView.
 */
export function FamilySettings() {
  const enabled = useFamilyEnabled();
  const family = useFamily(enabled);
  const invites = useFamilyInvites(enabled);
  const profile = useProfile();
  const cache = useQueryClient();
  const join = useFamilyJoin();
  const [params, setParams] = useSearchParams();
  // "Create a Family" from the switch's menu, for a super admin already in one: the form opens over the page.
  const [createRequested, setCreateRequested] = useState(params.get("create") === "1");
  useEffect(() => {
    if (params.get("create") === null) return;
    const next = new URLSearchParams(params);
    next.delete("create");
    setParams(next, { replace: true });
  }, [params, setParams]);
  const [offered, setOffered] = useState<Family>();
  // A 404 may mean the gate closed (a leave here or elsewhere): the profile decides before any Try again.
  const confirming = confirmingFamilyGate(family.error, family.errorUpdatedAt, profile);
  const askProfile = confirming && !profile.isFetching;
  useEffect(() => {
    if (askProfile) void cache.invalidateQueries({ queryKey: ["/profile"] });
  }, [askProfile, cache]);
  const codeEntry = (
    <VStack gap={2} as="section" aria-label="Have an invite code?">
      <Eyebrow>Have an invite code?</Eyebrow>
      <HStack>
        <Button label="Enter an invite code" variant="secondary" onClick={() => join.start()} data-testid="family-join-code" />
      </HStack>
    </VStack>
  );
  if (!enabled)
    return (
      <VStack gap={6}>
        <p className="muted" data-testid="family-unavailable">
          {familyText.notInFamily}
        </p>
        {codeEntry}
      </VStack>
    );
  if (family.isPending || confirming) return <Loading label="Loading your group…" />;
  if (family.error)
    return <ErrorNotice error={familyErrorMessage(family.error)} retry={() => void family.refetch()} />;
  const current = family.data.family;
  const canCreate = canCreateFamily(family.data);
  const received = invites.data?.invites ?? [];
  return (
    <VStack gap={8}>
      {offered && <OpenOffer family={offered} onDone={() => setOffered(undefined)} />}
      {current && createRequested && canCreate && (
        <CreateFamily
          another
          requiresPro={family.data.creationRequiresPro}
          onCancel={() => setCreateRequested(false)}
          onCreated={(created) => {
            setCreateRequested(false);
            setOffered(created);
          }}
        />
      )}
      {current ? (
        <FamilyDetail family={current} />
      ) : canCreate ? (
        <CreateFamily onCreated={setOffered} requiresPro={family.data.creationRequiresPro} />
      ) : (
        !received.length && (
          <p className="muted" data-testid="family-none">
            {familyText.noFamilyYet}
          </p>
        )
      )}
      <ReceivedInvites mayJoin={mayJoin(!!current, canCreate)} onJoined={setOffered} />
      {mayJoin(!!current, canCreate) && codeEntry}
    </VStack>
  );
}

/** Right after creating or joining: open the Family now, or later from the top of Main Chat. Shown once. */
function OpenOffer({ family, onDone }: { family: Family; onDone: () => void }) {
  const { owner } = useActiveOwner();
  const switchSpace = useSwitchSpace();
  if (sameOwner(owner, family.id)) return null;
  return (
    <Banner
      status="success"
      title={joinedOffer(family.name)}
      collapsible={false}
      endContent={
        <HStack gap={2}>
          <Button label="Not now" variant="ghost" onClick={onDone} />
          <Button
            label={open(family.name)}
            variant="primary"
            onClick={() => void switchSpace(family.id, onDone)}
            data-testid="family-open-offer"
          />
        </HStack>
      }
      data-testid="family-switch-offer"
    />
  );
}

function CreateFamily({
  onCreated,
  another = false,
  onCancel,
  requiresPro = false,
}: {
  onCreated: (family: Family) => void;
  another?: boolean;
  onCancel?: () => void;
  requiresPro?: boolean;
}) {
  const { api } = useSession();
  const refresh = useRefreshFamily();
  const [name, setName] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string>();
  const [planExpired, setPlanExpired] = useState(false);
  const create = async () => {
    const valid = validName(name);
    if (busy || !valid) return;
    setBusy(true);
    setError(undefined);
    try {
      // A Family is made by the person, never for the open Family: no `Impo-Owner`.
      const { family } = await api.forOwner(undefined).mutate<{ family: Family }>("/family", { name: valid });
      await refresh();
      setName("");
      onCreated(family);
    } catch (cause) {
      if (cause instanceof ApiError && cause.code === "subscription_required") setPlanExpired(true);
      else setError(familyErrorMessage(cause));
    } finally {
      setBusy(false);
    }
  };
  if (requiresPro || planExpired)
    return (
      <VStack gap={4} as="section" aria-label="Create a group" data-testid="family-create-pro">
        <Eyebrow>Create a group</Eyebrow>
        <p className="muted settings-help">
          Creating a group requires Impo Pro. {familyText.sharedBilling}
        </p>
        <StripePlan />
        {onCancel && <Button label="Cancel" variant="secondary" onClick={onCancel} />}
        {planExpired && (
          <Button
            label="Check plan again"
            variant="secondary"
            onClick={() => void refresh().then(() => setPlanExpired(false))}
          />
        )}
      </VStack>
    );
  return (
    <VStack gap={4} as="section" aria-labelledby="family-create-title" data-testid="family-create">
      {!another && <p className="muted settings-help">{familyText.createIntro}</p>}
      <p className="muted settings-help">{familyText.sharedBilling}</p>
      {/* Creating a Family turns location sharing on, as joining does. */}
      <p className="settings-help" data-testid="family-create-location">
        <b>{familyText.locationTitle}</b> {familyText.locationDetail("the group")}
      </p>
      <Eyebrow>
        <span id="family-create-title">Create a group</span>
      </Eyebrow>
      <TextInput
        label="Group name"
        placeholder="Group name, for example The Smiths"
        value={name}
        onChange={(value) => {
          setName(value);
          setError(undefined);
        }}
        onEnter={() => void create()}
        isDisabled={busy}
        width="100%"
        hasAutoFocus={another}
        status={error ? { type: "error", message: error } : undefined}
      />
      <HStack gap={2}>
        {onCancel && <Button label="Cancel" variant="secondary" isDisabled={busy} onClick={onCancel} />}
        <Button
          label={busy ? "Creating…" : "Create group"}
          variant="primary"
          isLoading={busy}
          isDisabled={!validName(name)}
          onClick={() => void create()}
          data-testid="family-create-submit"
        />
      </HStack>
    </VStack>
  );
}

/** Invites to someone else's Family, for the invitee to accept or decline. */
function ReceivedInvites({ mayJoin, onJoined }: { mayJoin: boolean; onJoined: (family: Family) => void }) {
  const { api } = useSession();
  const refresh = useRefreshFamily();
  const query = useFamilyInvites();
  const [answering, setAnswering] = useState<{ id: string; accept: boolean }>();
  const [error, setError] = useState<string>();
  const invites = query.data?.invites ?? [];
  if (query.error)
    return <ErrorNotice error={familyErrorMessage(query.error)} retry={() => void query.refetch()} />;
  if (!invites.length) return null;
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
    <VStack gap={3} as="section" aria-label="Group invites">
      <Eyebrow>Invites</Eyebrow>
      <ul className="family-list">
        {invites.map((invite) => (
          <li key={invite.id} className="surface family-invite">
            <HStack gap={3} vAlign="center">
              <PersonAvatar name={invite.from.name} imageUrl={invite.from.imageUrl} size={36} />
              <p className="grow">{invitedBy(invite)}</p>
            </HStack>
            {!mayJoin && <small className="muted">{familyText.oneFamily}</small>}
            <HStack gap={2} wrap="wrap">
              <Button
                label="Decline"
                variant="secondary"
                isLoading={answering?.id === invite.id && !answering.accept}
                isDisabled={!!answering}
                onClick={() => void respond(invite.id, false)}
              />
              <Button
                label={answering?.id === invite.id && answering.accept ? "Joining…" : "Accept"}
                variant="primary"
                isLoading={answering?.id === invite.id && answering.accept}
                isDisabled={!!answering || !mayJoin}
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

function FamilyDetail({ family }: { family: Family }) {
  const members = useFamilyMembers();
  const list = members.data?.members ?? [];
  const joined = list.filter((member) => member.status === "active").length;
  return (
    <VStack gap={6}>
      <FamilyName family={family} />
      {canInvite(family) && <InviteSection family={family} members={list} />}
      <VStack gap={2} as="section" aria-labelledby="family-members-title">
        <Eyebrow>
          <span id="family-members-title">{people(members.data ? joined : family.members)}</span>
        </Eyebrow>
        {members.isPending ? (
          <Loading label="Loading members…" />
        ) : members.error ? (
          <ErrorNotice error={familyErrorMessage(members.error)} retry={() => void members.refetch()} />
        ) : (
          <ul className="family-list" aria-label="Members" data-testid="family-members">
            {list.map((member) => (
              <MemberRow key={member.id} member={member} family={family} />
            ))}
          </ul>
        )}
      </VStack>
      <ShareLocation family={family} />
      <LeaveOrDelete family={family} />
    </VStack>
  );
}

/** The Family's name with a pencil to rename it (any member), and what a Family is. */
function FamilyName({ family }: { family: Family }) {
  const { api } = useSession();
  const refresh = useRefreshFamily();
  const [renaming, setRenaming] = useState(false);
  const [name, setName] = useState(family.name);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string>();
  const save = async () => {
    const valid = validName(name);
    if (busy || !valid) return;
    setBusy(true);
    setError(undefined);
    try {
      await api.mutate("/family", { name: valid }, "PATCH");
      await refresh();
      setRenaming(false);
    } catch (cause) {
      setError(familyErrorMessage(cause));
    } finally {
      setBusy(false);
    }
  };
  if (renaming)
    return (
      <VStack gap={2} as="section" aria-label="Rename group">
        <TextInput
          label="Group name"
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
          <Button label="Cancel" variant="secondary" isDisabled={busy} onClick={() => setRenaming(false)} />
          <Button
            label={busy ? "Saving…" : "Save"}
            variant="primary"
            isLoading={busy}
            isDisabled={!validName(name)}
            onClick={() => void save()}
          />
        </HStack>
      </VStack>
    );
  return (
    <VStack gap={2} as="section" aria-label="Group">
      <HStack gap={2} vAlign="center">
        <FamilyMark size={20} />
        <h3 className="grow" data-testid="family-name">
          {family.name}
        </h3>
        <Button
          label="Rename group"
          isIconOnly
          variant="ghost"
          icon={<Pencil />}
          onClick={() => {
            setName(family.name);
            setRenaming(true);
          }}
        />
      </HStack>
      {/* What a Family is, for the person who was invited into one and never saw the create form. */}
      <p className="muted settings-help">{familyText.about}</p>
      {family.role === "owner" && <p className="muted settings-help">{familyText.sharedBilling}</p>}
    </VStack>
  );
}

/**
 * Inviting, the first thing on the page for the Family owner: one button, then the one-time code to pass on. No
 * email and no name: whoever gets the code joins with it. The code is kept only in memory.
 */
function InviteSection({ family, members }: { family: Family; members: FamilyMember[] }) {
  const { api } = useSession();
  const refresh = useRefreshFamily();
  const shown = useShownCode();
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string>();
  const full = seatsLeft(members) === 0;
  const invite = async () => {
    setBusy(true);
    setError(undefined);
    try {
      const { code } = await api.mutate<{ member: FamilyMember; code?: InviteCode }>("/family/members", {});
      if (code) shown.set(code);
      await refresh();
    } catch (cause) {
      setError(familyErrorMessage(cause));
    } finally {
      setBusy(false);
    }
  };
  return (
    <VStack gap={2} as="section" aria-label="Invite">
      {shown.code && <InviteCodeCard code={shown.code} family={family.name} />}
      <HStack>
        <Button
          label={busy ? "Making a code…" : shown.code ? "Invite another person" : "Invite someone"}
          variant="primary"
          isLoading={busy}
          isDisabled={full}
          onClick={() => void invite()}
          data-testid="family-invite"
        />
      </HStack>
      {error && <ErrorNotice error={error} />}
      <small className="muted">{full ? familyText.seatsFull : familyText.inviteHint}</small>
    </VStack>
  );
}

/** The code made last on this page: one card, gone when the page closes. */
let shownCode: InviteCode | undefined;
const shownListeners = new Set<() => void>();
function useShownCode() {
  const [, render] = useState(0);
  useEffect(() => {
    const listener = () => render((n) => n + 1);
    shownListeners.add(listener);
    return () => {
      shownListeners.delete(listener);
      // Closing the page forgets the code.
      if (!shownListeners.size) shownCode = undefined;
    };
  }, []);
  return {
    code: shownCode,
    set: (code: InviteCode) => {
      shownCode = code;
      shownListeners.forEach((listener) => listener());
    },
  };
}

/** The one-time code with Share and Copy; it shows only now. */
function InviteCodeCard({ code, family }: { code: InviteCode; family: string }) {
  const profile = useProfile().data;
  const { firstName } = useSession();
  const [copied, setCopied] = useState(false);
  useEffect(() => setCopied(false), [code.value]);
  const until = shortDate(code.expiresAt);
  const message = inviteMessage(profile?.displayName || firstName, family, code.value, until || undefined);
  const canShare = typeof navigator.share === "function";
  return (
    <VStack gap={2} className="surface invite-code-card" data-testid="family-code-card">
      <small className="muted">Send this code to the person you invite</small>
      <p className="invite-code" data-testid="family-code">
        {code.value}
      </p>
      <HStack gap={2} wrap="wrap">
        <Button
          label="Share invite"
          variant="primary"
          icon={<Share />}
          onClick={async () => {
            if (canShare) {
              await navigator.share({ text: message }).catch(() => undefined);
              return;
            }
            // Without a share sheet the whole message goes to the clipboard, ready to paste in any app.
            await navigator.clipboard?.writeText(message).catch(() => undefined);
            setCopied(true);
          }}
          data-testid="family-code-share"
        />
        <Button
          label={copied ? "Copied" : "Copy code"}
          variant="secondary"
          icon={<Copy />}
          onClick={async () => {
            await navigator.clipboard?.writeText(code.value).catch(() => undefined);
            setCopied(true);
          }}
          data-testid="family-code-copy"
        />
      </HStack>
      <small className="muted">{[until && `Works once, until ${until}.`, familyText.codeShownOnce].filter(Boolean).join(" ")}</small>
    </VStack>
  );
}

function MemberRow({ member, family }: { member: FamilyMember; family: Family }) {
  const { api } = useSession();
  const refresh = useRefreshFamily();
  const shown = useShownCode();
  const [removing, setRemoving] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string>();
  const title = memberTitle(member);
  const pending = member.status === "pending";
  const remove = async () => {
    setBusy(true);
    setError(undefined);
    try {
      await api.mutate(`/family/members/${encodeURIComponent(member.id)}`, {}, "DELETE");
      setRemoving(false);
      await refresh();
    } catch (cause) {
      setError(familyErrorMessage(cause));
    } finally {
      setBusy(false);
    }
  };
  const newCode = async () => {
    setError(undefined);
    try {
      const { code } = await api.mutate<{ code: InviteCode }>(
        `/family/members/${encodeURIComponent(member.id)}/code`,
        {},
      );
      shown.set(code);
      await refresh();
    } catch (cause) {
      setError(familyErrorMessage(cause));
    }
  };
  return (
    <li>
      <HStack gap={3} vAlign="center" className="family-member" data-member-status={member.status}>
        <PersonAvatar
          name={member.person?.name ?? title}
          imageUrl={member.person?.imageUrl}
          size={36}
          pending={member.status === "pending"}
        />
        <VStack gap={0} className="grow">
          <span className="row-title">{member.person?.self ? `${title} (you)` : title}</span>
          <small className="row-detail">{memberDetail(member)}</small>
        </VStack>
        {pending && canInvite(family) ? (
          <DropdownMenu
            button={{ label: "Options", variant: "ghost", "aria-label": "Options for this invite" }}
            hasChevron={false}
            alignment="end"
            data-testid="family-member-options"
          >
            <DropdownMenuItem label="New code" onClick={() => void newCode()} />
            <DropdownMenuItem label="Cancel invite" variant="destructive" onClick={() => setRemoving(true)} />
          </DropdownMenu>
        ) : (
          canRemove(member, family) && (
            // A word, not ✕: beside a person ✕ reads as "close".
            <Button
              label={pending ? "Cancel invite" : "Remove"}
              variant="ghost"
              aria-label={pending ? `Cancel invite to ${title}` : `Remove ${title}`}
              onClick={() => setRemoving(true)}
            />
          )
        )}
      </HStack>
      {error && <ErrorNotice error={error} />}
      <Dialog isOpen={removing} purpose="form" width={420} onOpenChange={(next) => !next && !busy && setRemoving(false)}>
        <DialogHeader
          title={pending ? "Cancel this invite?" : `Remove ${title}?`}
          onOpenChange={(next) => !next && !busy && setRemoving(false)}
        />
        <DialogBody>
          {!pending && <p>{familyText.removeWarning}</p>}
          <HStack hAlign="end" gap={2}>
            <Button label="Keep" isDisabled={busy} onClick={() => setRemoving(false)} />
            <Button
              label={pending ? "Cancel invite" : "Remove from group"}
              variant="destructive"
              isLoading={busy}
              onClick={() => void remove()}
            />
          </HStack>
        </DialogBody>
      </Dialog>
    </li>
  );
}

/**
 * Whether the Family sees where the reader is (contracts/family-everyday.md, Map). A phone with Impo reports it; Web
 * and the Mac app never do, so this switch only says what the Family may see from the person's phone.
 */
function ShareLocation({ family }: { family: Family }) {
  const { api } = useSession();
  const refresh = useRefreshFamily();
  const [pending, setPending] = useState<boolean>();
  const [error, setError] = useState<string>();
  const sharing = pending ?? family.sharesLocation === true;
  if (family.sharesLocation === undefined) return null;
  return (
    <VStack gap={2} as="section" aria-labelledby="family-you-title">
      <Eyebrow>
        <span id="family-you-title">You in this group</span>
      </Eyebrow>
      <Switch
        label="Share my location"
        value={sharing}
        isDisabled={pending !== undefined}
        onChange={async (on: boolean) => {
          setPending(on);
          setError(undefined);
          try {
            await api.mutate("/family/locations/sharing", { sharing: on }, "PUT");
            await refresh();
          } catch (cause) {
            setError(familyErrorMessage(cause));
          } finally {
            setPending(undefined);
          }
        }}
        data-testid="family-share-location"
      />
      <small className="muted">
        {sharing
          ? "Your group sees where you are when you open the group on your phone, and where you went while its Home is open."
          : "Your group can't see where you are. What you shared before stays hidden until you turn this on again."}
      </small>
      {error && <ErrorNotice error={error} />}
    </VStack>
  );
}

/** Leaving and deleting are rare and final: quiet text at the end of the page, never its main button. */
function LeaveOrDelete({ family }: { family: Family }) {
  const { api } = useSession();
  const refresh = useRefreshFamily();
  const { owner, spaces, switchTo, showNotice } = useActiveOwner();
  const profile = useProfile().data;
  const ended = async () => {
    // A client in that Family goes back to Personal (contracts/family.md, Leave); with only a Family there is none to
    // be back in, so no notice.
    if (sameOwner(owner, family.id)) {
      switchTo(undefined);
      const notice = lostFamilyNotice("left", hasPersonal(profile, spaces.familyOnly));
      if (notice) showNotice(notice);
    } else await refresh();
  };
  return (
    <VStack gap={1} className="family-quiet-actions">
      {canLeave(family) && (
        <Confirm
          label="Leave group"
          title={`Leave ${family.name}?`}
          description={familyText.leaveWarning}
          action={async () => {
            await api.mutate("/family/leave", {}).catch((cause) => {
              throw new Error(familyErrorMessage(cause));
            });
            await ended();
          }}
        />
      )}
      {canDissolve(family) && (
        <>
          <Confirm
            label="Delete group"
            title={familyText.dissolveTitle}
            description={familyText.dissolveWarning}
            action={async () => {
              await api
                .mutate("/family", { confirm: true }, "DELETE")
                .catch((cause: unknown) => {
                  if (!isDissolveFinished(cause)) throw new Error(familyErrorMessage(cause));
                });
              await ended();
            }}
          />
          <small className="muted">{familyText.deleteHint}</small>
        </>
      )}
    </VStack>
  );
}
