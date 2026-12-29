import { t } from "./i18n/runtime";
import { useEffect, useMemo, useRef, useState } from "react";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { Copy, MessageCircle, Share, UserPlus } from "lucide-react";
import { familyErrorMessage, MEMBER_LIMIT, sameOwner, type Family, type FamilyMember, type GroupCode } from "./family";
import { deliverInvite, groupInviteCopy, inviteActionLabel, inviteContact, inviteDelivery, invitePhone, keepGroupCode, keptGroupCode, usableGroupCode } from "./group-invite";
import { ApiError, type ImpoClient } from "./api/client";
import { defaultCountry } from "./phone-number";
import { CountryPicker } from "./PhoneNumberField";
import { useActiveOwner } from "./FamilyContext";
import { useSession } from "./session";
import { Button, Confirm, Dialog, DialogBody, DialogHeader, ErrorNotice, HStack, Loading, TextInput, VStack } from "./ui";

export type InviteGroup = Pick<Family, "id" | "name"> & Partial<Pick<Family, "owner" | "members" | "memberLimit">>;

export function GroupInviteButton({ family, label = t("groupInvite.invitePeople") }: { family: InviteGroup; label?: string }) {
  const [open, setOpen] = useState(false);
  return (
    <>
      <Button label={label} icon={<UserPlus />} variant="secondary" onClick={() => setOpen(true)} data-testid="family-invite" />
      {open && <GroupInviteDialog family={family} close={() => setOpen(false)} />}
    </>
  );
}

export function GroupInviteDialog({ family, close }: {
  family: InviteGroup;
  close: () => void;
}) {
  return (
    <Dialog isOpen width={520} purpose="form" onOpenChange={(open) => { if (!open) close(); }}>
      <DialogHeader title={t("smartGroup.inviteTitle")}
        onOpenChange={(open) => { if (!open) close(); }} />
      <DialogBody>
        <GroupInvite key={family.id} family={family} />
      </DialogBody>
    </Dialog>
  );
}

export function GroupInvite({ family }: { family: InviteGroup }) {
  const { api } = useSession();
  const [choosing, setChoosing] = useState(false);
  const [resetting, setResetting] = useState(false);
  const { cacheForOwner, spaces } = useActiveOwner();
  const members = family.members ?? spaces.families[family.id.toLowerCase()]?.count;
  const full = members !== undefined && members > (family.memberLimit ?? MEMBER_LIMIT);
  const currentCache = useQueryClient();
  const cache = cacheForOwner?.(family.id) ?? currentCache;
  const groupApi = useMemo(() => sameOwner(api.owner, family.id) ? api : api.forOwner(family.id), [api, family.id]);
  const queryKey = ["family", "code", family.id.toLowerCase()];
  const query = useQuery({
    queryKey,
    queryFn: ({ signal }) => groupApi.ensureGroupCode(AbortSignal.any([signal, api.controller.signal])),
    initialData: () => keptGroupCode(api.account, family.id),
    initialDataUpdatedAt: 0,
    refetchOnMount: "always",
    retry: false,
  }, cache);
  const [expired, setExpired] = useState<GroupCode>();
  const code = query.data === expired ? undefined : usableGroupCode(query.data, query.error);
  const refresh = query.refetch;
  const denied = query.error instanceof ApiError && ([401, 403, 404].includes(query.error.status));
  useEffect(() => {
    if (query.data || denied) keepGroupCode(api.account, family.id, denied ? undefined : query.data);
  }, [api.account, family.id, query.data, denied]);
  useEffect(() => {
    if (!code) return;
    const timer = window.setTimeout(() => {
      setExpired(code);
      void refresh();
    }, Date.parse(code.expiresAt) - Date.now());
    return () => window.clearTimeout(timer);
  }, [code, refresh]);

  const error = query.error ? <ErrorNotice error={familyErrorMessage(query.error)} retry={() => void refresh()} /> : null;
  return (
    <VStack gap={4}>
      {full && <p role="status">{t("groupInvite.full")}</p>}
      {error}
      {!code ? !error && (query.isFetching || query.isPending
        ? <Loading label={t("groupInvite.loadingInviteCode")} />
        : <ErrorNotice error={t("groupInvite.noActiveCode")} retry={() => void refresh()} />) : <>
      <VStack gap={2} data-testid="family-code-card">
        <h3>{family.name}</h3>
        <small>{t("familyJoin.inviteCode")}</small>
        <strong className="group-invite-code" dir="ltr">{code.value}</strong>
        {(!choosing || inviteDelivery() !== "sms") &&
          <InviteActions key={code.value} code={code} group={family.name} disabled={resetting || full} />}
        <small>{groupInviteCopy(family.name, code).detail}</small>
      </VStack>
      <HStack>
        <Confirm
          label={t("groupInvite.newCode")}
          triggerSize="sm"
          title={t("groupInvite.makeNewCode")}
          description={t("groupInvite.resetWarning")}
          action={async () => {
            setResetting(true);
            try {
              await cache.cancelQueries({ queryKey });
              let next: GroupCode;
              try {
                next = await groupApi.resetGroupCode(api.controller.signal);
              } catch (cause) {
                const active = await groupApi.groupCode(api.controller.signal).catch(() => null);
                if (!active) {
                  keepGroupCode(api.account, family.id, undefined);
                  setExpired(code);
                  void refresh();
                }
                if (!active || active.value === code.value) throw new Error(familyErrorMessage(cause));
                next = active;
              }
              if (api.controller.signal.aborted) return;
              await cache.cancelQueries({ queryKey });
              if (!api.controller.signal.aborted) {
                keepGroupCode(api.account, family.id, next);
                cache.setQueryData(queryKey, next);
              }
            } finally { setResetting(false); }
          }}
        />
      </HStack>
      </>}
      {!denied && (choosing
        ? <InviteForm api={groupApi} signal={api.controller.signal} code={resetting ? undefined : code} family={family} full={full} />
        : <Button label={t("groupInvite.contact")} icon={<UserPlus />} variant="secondary" isDisabled={full} onClick={() => setChoosing(true)} />)}
    </VStack>
  );
}

function InviteActions({ group, code, disabled, phone }: {
  group: string; code: GroupCode; disabled: boolean; phone?: string;
}) {
  const [notice, setNotice] = useState<string>();
  const [error, setError] = useState<string>();
  const method = inviteDelivery();
  const send = async (copy: boolean) => {
    if (disabled) return;
    setNotice(undefined);
    setError(undefined);
    try {
      if (await deliverInvite(group, code, phone, copy) === "copied") setNotice(t("groupInvite.inviteTextCopied"));
    } catch { setError(t(copy ? "groupInvite.couldnTCopyLink" : "groupInvite.couldnTShareInviteTry")); }
  };
  return (
    <VStack gap={2}>
      <HStack gap={2} wrap="wrap">
        {method !== "copy" && <Button label={phone && method === "sms" ? t("groupInvite.textNumber", { phone }) : inviteActionLabel()}
          icon={method === "sms" ? <MessageCircle /> : <Share />}
          variant="primary" isDisabled={disabled} onClick={() => void send(false)} data-testid="family-code-share" />}
        <Button label={t("groupInvite.copy")} icon={<Copy />} variant={method === "copy" ? "primary" : "secondary"}
          isDisabled={disabled} onClick={() => void send(true)} data-testid="family-code-copy" />
      </HStack>
      {notice && <small role="status">{notice}</small>}
      {error && <ErrorNotice error={error} />}
    </VStack>
  );
}

function InviteForm({ api, signal, code, family, full }: {
  api: ImpoClient; signal: AbortSignal; code?: GroupCode; family: InviteGroup; full: boolean;
}) {
  const cache = useQueryClient();
  const { cacheForOwner } = useActiveOwner();
  const [country, setCountry] = useState(() => defaultCountry(navigator.languages));
  const [value, setValue] = useState("");
  const [busy, setBusy] = useState(false);
  const sending = useRef(false);
  const [missing, setMissing] = useState<string>();
  const [error, setError] = useState<string>();
  const [notice, setNotice] = useState<string>();
  const contact = inviteContact(value, country);
  const phone = contact && "phone" in contact ? contact.phone : missing;
  const send = async () => {
    if (!contact || full || sending.current || signal.aborted) return;
    sending.current = true;
    setError(undefined);
    setNotice(undefined);
    setMissing(undefined);
    setBusy(true);
    try {
      const { member } = await api.mutate<{ member: FamilyMember }>("/family/members", "phone" in contact ? { ...contact, awaitAccount: true } : contact, "POST", signal);
      if (signal.aborted) return;
      const scoped = cacheForOwner?.(family.id) ?? cache;
      const key = ["family", "members"];
      await scoped.cancelQueries({ queryKey: key });
      if (signal.aborted) return;
      scoped.setQueryData<{ members: FamilyMember[] }>(key, (known) => known && ({
        members: [...known.members.filter((item) => item.id !== member.id), member],
      }));
      void scoped.invalidateQueries({ queryKey: ["family"] });
      setValue("");
      const name = member.person?.name;
      if ("phone" in contact && member.status === "pending") {
        invitePhone(signal, family.id, member.id, contact.phone);
        setMissing(contact.phone);
      }
      setNotice("phone" in contact ? name ? t("groupInvite.sentToPerson", { name }) : t("groupInvite.phoneNotOnImpo", { phone: contact.phone })
        : name ? t("groupInvite.sentToPerson", { name }) : t("groupInvite.sentToEmail", { email: contact.email }));
    } catch (cause) {
      if (signal.aborted) return;
      if (cause instanceof ApiError && cause.code === "account_not_found" && "phone" in contact) {
        setMissing(contact.phone);
        setNotice(t("groupInvite.phoneNotOnImpo", { phone: contact.phone }));
      }
      else setError(familyErrorMessage(cause));
    } finally {
      sending.current = false;
      setBusy(false);
    }
  };
  return (
    <VStack gap={2}>
      <h3>{t("groupInvite.contact")}</h3>
      <HStack gap={2} vAlign="end">
        {/^[\d().\-\s]+$/.test(value.trim()) && (
          <CountryPicker country={country} onSelect={(next) => { setCountry(next); setMissing(undefined); }} />
        )}
        <TextInput label={t("groupInvite.emailOrPhone")} autoComplete="off" value={value} isDisabled={busy || full} width="100%"
          onChange={(next) => { setValue(next); setMissing(undefined); setError(undefined); setNotice(undefined); }}
          onEnter={() => void send()} />
      </HStack>
      {code && inviteDelivery() === "sms" && <InviteActions group={family.name} code={code}
        disabled={busy || full} phone={phone} key={code.value + (phone ?? "")} />}
      <Button label={t("groupInvite.invite")} variant={phone && code && inviteDelivery() === "sms" ? "secondary" : "primary"}
        isLoading={busy} isDisabled={!contact || full} onClick={() => void send()} />
      {notice && <small role="status">{notice}</small>}
      {error && <ErrorNotice error={error} />}
    </VStack>
  );
}
