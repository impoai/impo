import { messageSyncHeaders, type StoredSpace, type SyncMessage } from "./api/message-sync-types";
import { sameValue } from "./stable-values";
import { useMessageSyncState, useStoreProjections } from "./message-sync-view";
import { syncedUnread } from "./message-sync-projections";
import { useAppearance } from "./appearance";
import { t } from "./i18n/runtime";
import { createContext, useCallback, useContext, useEffect, useLayoutEffect, useMemo, useRef, useState } from "react";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useLocation, useNavigate } from "react-router";
import { ChevronDown, Mail, Users } from "lucide-react";
import { Banner } from "@astryxdesign/core/Banner";
import { StatusDot } from "@astryxdesign/core/StatusDot";
import { AccountPhotoContext, useAccountRequests, usePersonalProfile, useProfile, useSession } from "./session";
import { Button, HStack, VStack } from "./ui";
import {
  familyContexts,
  familyEnabled,
  groupInviteRequired,
  groupMemberCount,
  initials,
  sameOwner,
  switchFamilies,
  switchPlacement,
  type SwitchPlacement,
  switchRows,
  switchText,
  type SwitchRow,
  type Family,
  type FamilyRead,
  type FamilyInvite,
  type FamilyMember,
  type OwnerContext,
} from "./family";
import { FACES, drawnLook, keptGroupContexts, keptRole, noSpaces, type DrawnLook, type KeptSpaces, type LookPerson } from "./spaces";
import { groupBoosted } from "./boosts";
import { BoostedPicture, boostedName } from "./BoostBadge";
import { avatarURL, personalAgentName } from "./personal-agent";
import { PersonalAgentAvatar } from "./PersonalAgentAvatar";
import { GroupStickerPicture } from "./GroupPicture";
import { useAccountUnread, useMarks, useRememberGroupContexts } from "./read-state";
import { groupMuted, useGroupMutes } from "./group-mute";
import { chatDraftKey, readChatDraft } from "./chat-draft";
import { outgoingStorage } from "./api/outbox";
import { ownerScope } from "./api/client";
import { mergeGroupActivity } from "./group-activity";
import { projectSyncedMessage, spaceMessagePreview } from "./space-last-message";
import type { OwnerQueries } from "./owner-queries";
import { spaceSettingsRoute } from "./wide-navigation";
import {
  badgeText,
  spaceOf,
  spaceRowMark,
  type ControlMark,
  type SpaceMark,
} from "./read-state-logic";

export interface ActiveOwner {
  /** The open Family's ownerId; undefined in Personal. */
  owner: string | undefined;
  switchTo: (owner: string | undefined) => void;
  joinFamily: (family: Family) => void;
  dropFamily: (owner: string) => void;
  keepMemberships: (contexts: OwnerContext[]) => void;
  cacheForOwner?: OwnerQueries["forOwner"];
  newCircle?: Family;
  setNewCircle: (circle: Family | undefined) => void;
  notice?: string;
  showNotice: (text: string) => void;
  dismissNotice: () => void;
  /** What this device keeps of the account's spaces (spaces.ts). */
  spaces: KeptSpaces;
  keep: (change: (spaces: KeptSpaces) => KeptSpaces) => void;
  /** Someone with only a Family is setting up their own Impo, in Personal. */
  settingUp: boolean;
  settingUpFrom?: string;
  setSettingUp: (on: boolean) => void;
}
const ActiveOwnerContext = createContext<ActiveOwner>({
  owner: undefined,
  switchTo: () => {},
  joinFamily: () => {},
  dropFamily: () => {},
  keepMemberships: () => {},
  setNewCircle: () => {},
  showNotice: () => {},
  dismissNotice: () => {},
  spaces: noSpaces,
  keep: () => {},
  settingUp: false,
  setSettingUp: () => {},
});
export const ActiveOwnerProvider = ActiveOwnerContext.Provider;
export const useActiveOwner = () => useContext(ActiveOwnerContext);
/** True while a Family is open. */
export const useInFamily = () => !!useActiveOwner().owner;

/** True when the account may see Family; every Family surface checks it first. */
export function useFamilyEnabled() {
  return familyEnabled(useProfile().data);
}

export function useContexts(enabled = true) {
  const { api, cache } = useAccountRequests();
  const remember = useRememberGroupContexts();
  const { complete } = useMessageSyncState();
  return useQuery({
    queryKey: ["family", "contexts"],
    queryFn: async ({ signal }) => {
      const answer = await (await api.response("/contexts", { signal, headers: complete ? messageSyncHeaders : undefined }))
        .json() as { contexts: OwnerContext[] };
      if (!signal.aborted && !api.controller.signal.aborted) remember(answer.contexts);
      return answer;
    },
    enabled, staleTime: Infinity, gcTime: Infinity, refetchOnWindowFocus: "always",
  }, cache);
}
/** `GET /family`: in a Family the open one; in Personal the person's first, and `canCreate`. */
export function useFamily(enabled = true) {
  const { api } = useSession();
  return useQuery({
    queryKey: ["family", "family"],
    queryFn: ({ signal }) => api.get<FamilyRead>("/family", signal),
    enabled,
  });
}
export function useFamilyMembers(enabled = true) {
  const { api } = useSession();
  return useQuery({
    queryKey: ["family", "members"],
    queryFn: ({ signal }) => api.get<{ members: FamilyMember[] }>("/family/members", signal),
    enabled,
  });
}
export function useFamilyInvites(enabled = true) {
  const { api, cache } = useAccountRequests();
  return useQuery({
    queryKey: ["family-invites"],
    queryFn: ({ signal }) => api.get<{ invites: FamilyInvite[] }>("/family/invites", signal),
    enabled, staleTime: Infinity, gcTime: Infinity, refetchOnWindowFocus: "always",
  }, cache);
}

/**
 * Family is shown: this launch's profile says so, or, until it answers, the switch or a Family showed at the last
 * launch (a client keeps no gate answer for an account that never had it).
 */
export function useFamilyShown() {
  const profile = useProfile();
  const { owner, spaces } = useActiveOwner();
  return profile.data ? familyEnabled(profile.data) : spaces.switch || !!owner;
}

/** The open Family's name: the contexts, else the Family read, else the kept look; undefined in Personal. */
export function useActiveFamilyName() {
  const { owner, spaces } = useActiveOwner();
  const enabled = useFamilyShown() && !!owner;
  const contexts = useContexts(enabled).data?.contexts;
  const read = useFamily(enabled).data?.family;
  if (!owner) return undefined;
  return (
    familyContexts(contexts).find((c) => sameOwner(c.ownerId, owner))?.name ??
    (read && sameOwner(read.id, owner) ? read.name : undefined) ??
    spaces.families[owner.toLowerCase()]?.name
  );
}

export function useGroupBoosted(owner: string | undefined) {
  const { owner: open, spaces } = useActiveOwner();
  const shown = useFamilyShown() && !!owner;
  const contexts = useContexts(shown).data?.contexts;
  const read = useFamily(shown && sameOwner(owner, open)).data?.family;
  return groupBoosted(owner, contexts, read, spaces);
}

/** What the switch draws for the open space (contracts/family-everyday.md, The switch's look). */
export function useSpaceLook(): DrawnLook {
  const { owner, spaces } = useActiveOwner();
  const name = useActiveFamilyName();
  const members = useFamilyMembers(useFamilyShown() && !!owner).data?.members;
  return drawnLook(owner, spaces, { familyName: name, members });
}

export function useRefreshFamily() {
  const cache = useQueryClient();
  const account = useAccountRequests().cache;
  return () => Promise.all([
    cache.invalidateQueries({ queryKey: ["family"] }),
    account.invalidateQueries({ queryKey: ["family", "contexts"] }),
    account.invalidateQueries({ queryKey: ["family-invites"] }),
    cache.invalidateQueries({ queryKey: ["/profile"] }),
  ]);
}

export function useSwitchSpace() {
  const { switchTo } = useActiveOwner();
  return useCallback((next: string | undefined, then?: () => void) => {
    switchTo(next);
    then?.();
  }, [switchTo]);
}

export type SpaceChoice = {
  owner: string | undefined;
  title: string;
  look: DrawnLook;
  mark: SpaceMark;
  open: boolean;
  message?: ReturnType<typeof spaceMessagePreview>;
  inviteRequired?: boolean;
  muted?: boolean;
  mentioned?: boolean;
  draft?: string;
  boosted?: boolean;
};

const draftTexts = new Map<string, { raw: string; text: string | undefined }>();
function draftText(key: string, raw: string) {
  const known = draftTexts.get(key);
  if (known?.raw === raw) return known.text;
  const text = readChatDraft(raw).text || undefined;
  draftTexts.set(key, { raw, text });
  return text;
}

function keptDraft(account: string, owner: string | undefined) {
  const storage = outgoingStorage();
  for (const id of owner ? new Set([owner, owner.toLowerCase()]) : [undefined]) {
    try {
      const key = chatDraftKey(ownerScope(account, id), "main");
      const raw = storage.getItem(key);
      if (raw !== null) return draftText(key, raw);
    } catch {
      return undefined;
    }
  }
  return undefined;
}

export function useOpenGroupRole() {
  const { api } = useSession();
  const { spaces } = useActiveOwner();
  const current = useFamily(!!api.owner).data?.family;
  if (!api.owner) return undefined;
  return current && sameOwner(current.id, api.owner) ? current.role : spaces.families[api.owner.toLowerCase()]?.role;
}

export function useOpenGroupWork() {
  const { api } = useSession();
  const { spaces } = useActiveOwner();
  const family = useFamily(!!api.owner);
  const roster = useFamilyMembers(!!api.owner);
  const candidate = family.data?.family;
  const group = api.owner && candidate && sameOwner(api.owner, candidate.id) ? candidate : undefined;
  const kept = api.owner ? spaces.families[api.owner.toLowerCase()] : undefined;
  const members = roster.data?.members;
  const count = groupMemberCount(kept?.count, group && { count: group.members, at: family.dataUpdatedAt },
    members && { members, at: roster.dataUpdatedAt });
  return { group, locked: !!api.owner && groupInviteRequired(group?.role ?? kept?.role, count) };
}

export function useFamilyOnly() {
  const { spaces } = useActiveOwner();
  const profile = useProfile().data;
  return profile ? profile.onboarded === false && familyEnabled(profile) : spaces.familyOnly;
}

export function useSpaceChoices(): SpaceChoice[] {
  const { owner, spaces } = useActiveOwner();
  const shown = useFamilyShown();
  const contextsRead = useContexts(shown);
  const contexts = contextsRead.data?.contexts;
  const work = useOpenGroupWork();
  const read = useFamily(shown).data;
  const members = useFamilyMembers(shown && (!!owner || !!read?.family)).data?.members;
  const profile = useProfile().data;
  const familyName = useActiveFamilyName();
  const accountUnread = useAccountUnread();
  const sync = useMessageSyncState();
  const person = profile?.displayName?.trim() || t("settings.you");
  const project = useCallback((message: SyncMessage, space: StoredSpace) =>
    projectSyncedMessage(message, sync.spaces.find((candidate) => candidate.kind === "personal")?.ownerId ?? "",
      personalAgentName(), person, space.kind === "personal"), [sync.spaces, person]);
  const acceptedId = useCallback((space: StoredSpace) =>
    spaces.chatPreviews?.[space.kind === "personal" ? "personal" : space.ownerId.toLowerCase()]?.accepted?.id,
  [spaces.chatPreviews]);
  const projection = useStoreProjections(project, acceptedId);
  const unread = sync.complete ? syncedUnread(sync.spaces, accountUnread?.spaces ?? [], []).spaces :
    accountUnread?.spaces ?? [];
  const preview = (owner?: string) => {
    const space = sync.spaces.find((space) => owner ? sameOwner(owner, space.ownerId) : space.kind === "personal");
    const kept = spaces.chatPreviews?.[owner?.toLowerCase() ?? "personal"];
    if (!space || !space.ready && !sync.complete) return sync.complete ? undefined : kept;
    const row = projection.rows?.get(space.ownerId);
    return {
      lastMessage: row?.last,
      pending: kept?.pending,
      accepted: row?.accepted === kept?.accepted?.id ? kept?.accepted : undefined,
    };
  };
  const counts = useMarks();
  const mutes = useGroupMutes();
  const { api } = useSession();
  const familyOnly = useFamilyOnly();
  const shownFamily = read?.family?.id ?? owner;
  const personal = spaceOf(unread, undefined);
  const reader = profile?.accountId ?? personal?.ownerId ?? contexts?.find((context) => context.kind === "personal")?.ownerId ?? spaces.chatReader;
  const keptContexts = keptGroupContexts(spaces);
  const legacyListed = (contextsRead.isStale ? undefined : contexts) ??
    (keptContexts.length ? keptContexts : accountUnread?.groupContexts ?? contexts);
  const listed = sync.complete
    ? sync.spaces.map((space): OwnerContext => ({
      ownerId: space.ownerId, kind: space.kind, role: space.role,
      name: space.name ?? legacyListed?.find((other) => sameOwner(other.ownerId, space.ownerId))?.name ?? "",
      lastActivityAt: projection.rows?.get(space.ownerId)?.last?.createdAt,
    })) : legacyListed;
  const groupActivity = mergeGroupActivity(
    mergeGroupActivity(accountUnread?.groupActivity, keptContexts),
    familyContexts(listed),
  );
  const lookOf = (family: string, name?: string) =>
    drawnLook(family, spaces, { familyName: name || undefined, members: sameOwner(family, shownFamily) ? members : undefined });
  const rows = switchRows({
    owner,
    familyOnly,
    families: shown ? switchFamilies(listed, read?.family, owner, familyName) : [],
    groupActivity,
    invite: undefined,
    canCreate: false,
  });
  return useStableChoices(rows.flatMap((row): SpaceChoice[] =>
    row.kind === "personal"
      ? [{
          owner: undefined,
          title: row.title,
          look: drawnLook(undefined, spaces, {}),
          mark: spaceRowMark(personal, counts),
          open: !owner,
          message: spaceMessagePreview(preview(), false),
          draft: keptDraft(api.account, undefined),
        }]
      : row.kind === "family"
        ? [{
            owner: row.id,
            title: row.title || switchText.family,
            look: lookOf(row.id, row.title),
            mark: spaceRowMark(spaceOf(unread, row.id), counts),
            muted: groupMuted(spaceOf(unread, row.id), mutes),
            mentioned: spaceOf(unread, row.id)?.mentioned === true && spaceRowMark(spaceOf(unread, row.id), counts)?.kind === "count",
            draft: keptDraft(api.account, row.id),
            open: sameOwner(row.id, owner),
            inviteRequired: sameOwner(row.id, owner) ? work.locked :
              sameOwner(row.id, read?.family?.id) && read?.family
                ? groupInviteRequired(read.family.role, read.family.members)
                : groupInviteRequired(listed?.find((entry) => sameOwner(entry.ownerId, row.id))?.role ?? keptRole(spaces, row.id),
                  spaces.families[row.id.toLowerCase()]?.count),
            message: spaceMessagePreview(preview(row.id), true, reader),
            boosted: groupBoosted(row.id, contexts, read?.family, spaces),
          }]
        : [],
  ));
}

function useStableChoices(choices: SpaceChoice[]) {
  const kept = useRef(choices);
  if (kept.current !== choices) {
    const before = new Map(kept.current.map((choice) => [choice.owner, choice]));
    const next = choices.map((choice) => {
      const known = before.get(choice.owner);
      return known && sameValue(known, choice) ? known : choice;
    });
    if (next.length !== kept.current.length || next.some((choice, index) => choice !== kept.current[index])) kept.current = next;
  }
  return kept.current;
}

export type SpaceAction = Exclude<SwitchRow, { kind: "personal" | "family" }>;

export function useCanCreateGroup() {
  const shown = useFamilyShown();
  const { spaces, keep } = useActiveOwner();
  const canCreate = useFamily(shown).data?.canCreate;
  useEffect(() => {
    if (canCreate !== undefined)
      keep((state) => state.canCreate === canCreate ? state : { ...state, canCreate });
  }, [canCreate, keep]);
  return shown && (canCreate ?? spaces.canCreate) === true;
}

export function useSpaceActions(): SpaceAction[] {
  const { owner } = useActiveOwner();
  const shown = useFamilyShown();
  const contexts = useContexts(shown).data?.contexts;
  const keptContexts = useAccountUnread()?.groupContexts;
  const read = useFamily(shown).data;
  const invite = useFamilyInvites(shown).data?.invites[0];
  const familyName = useActiveFamilyName();
  const familyOnly = useFamilyOnly();
  const canCreate = useCanCreateGroup();
  return switchRows({
    owner,
    familyOnly,
    families: switchFamilies(contexts ?? keptContexts, read?.family, owner, familyName),
    invite,
    canCreate,
  }).filter((row): row is SpaceAction => row.kind !== "personal" && row.kind !== "family");
}

// --- Faces -------------------------------------------------------------------------------------------------------

/** The Family's mark: people, the same symbol iOS and Android use. */
export function FamilyMark({ size = 16 }: { size?: number }) {
  return <Users className="family-mark" width={size} height={size} strokeWidth={1.75} aria-hidden="true" />;
}

const loaded = new Set<string>();
/** Fetches pictures into the browser's image cache, so a face shown once draws again at once. */
export function preloadPictures(urls: (string | null | undefined)[]) {
  for (const url of urls) {
    if (!url || loaded.has(url)) continue;
    const image = new Image();
    image.onload = () => loaded.add(url);
    image.src = url;
  }
}

/** A person's initials, and their picture over them once it is loaded: the picture replaces the initials in place. */
/** A person's picture over their initials; a pending invite shows a letter instead (as iOS PersonAvatar). */
export function PersonAvatar({
  name,
  imageUrl,
  size = 28,
  pending = false,
}: {
  name: string;
  imageUrl?: string | null;
  size?: number;
  pending?: boolean;
}) {
  const [shown, setShown] = useState(() => !!imageUrl && loaded.has(imageUrl));
  const [broken, setBroken] = useState(false);
  useEffect(() => {
    setShown(!!imageUrl && loaded.has(imageUrl));
    setBroken(false);
  }, [imageUrl]);
  return (
    <span
      className="person-face"
      style={{ width: size, height: size, fontSize: size < 22 ? size * 0.4 : Math.max(9, Math.round(size * 0.4)) }}
      aria-hidden="true"
    >
      {pending ? (
        <Mail width={Math.round(size * 0.45)} height={Math.round(size * 0.45)} aria-hidden="true" />
      ) : (
        <span className="person-face-initials">{initials(name)}</span>
      )}
      {!pending && imageUrl && !broken && (
        <img
          src={imageUrl}
          alt=""
          width={size}
          height={size}
          data-shown={shown || undefined}
          onLoad={() => {
            loaded.add(imageUrl);
            setShown(true);
          }}
          onError={() => setBroken(true)}
        />
      )}
    </span>
  );
}

export type OwnPerson = { name: string; imageUrl?: string };

export function useOwnPerson(): OwnPerson {
  const imageUrl = useContext(AccountPhotoContext)?.url;
  const name = usePersonalProfile().data?.displayName?.trim() || t("settings.account");
  return useMemo(() => ({ name, imageUrl }), [name, imageUrl]);
}

/** Overlapping round faces, at most `max`; each covers `overlap` of the one before. */
export function FacePile({
  people,
  size = 28,
  max = 4,
  overlap = 0.3,
}: {
  people: LookPerson[];
  size?: number;
  max?: number;
  overlap?: number;
}) {
  return (
    <span
      className="face-pile"
      style={{ ["--face" as string]: `${size}px`, ["--face-overlap" as string]: overlap }}
      aria-hidden="true"
    >
      {people.slice(0, max).map((person, index) => (
        <PersonAvatar key={`${index}:${person.name}`} name={person.name} imageUrl={person.imageUrl} size={size} />
      ))}
    </span>
  );
}

export function GroupFaces({ people, size }: { people: LookPerson[]; size: number }) {
  const shown = people.slice(0, FACES);
  if (shown.length === 1) return <PersonAvatar {...shown[0]!} size={size} />;
  const columns = shown.length <= 4 ? 2 : 3;
  const rows = Math.ceil(shown.length / columns);
  const gap = size / 36;
  const side = (size - gap * (columns + 1)) / columns;
  return (
    <VStack as="span" className="group-faces" hAlign="center" vAlign="center" aria-hidden="true"
      style={{ width: size, height: size, gap, flexShrink: 0 }}>
      {Array.from({ length: rows }, (_, row) => {
        const end = shown.length - (rows - row - 1) * columns;
        return <HStack as="span" key={row} style={{ gap }}>
          {shown.slice(Math.max(0, end - columns), end).map((person, index) =>
            <PersonAvatar key={index} {...person} size={side} />)}
        </HStack>;
      })}
    </VStack>
  );
}

/** The switch's picture sizes (contracts/family-everyday.md, The switch's layout). */
const AGENT_SIZE = 28;

export function SpacePicture({ look, boosted }: { look: DrawnLook; boosted?: boolean }) {
  if (look.kind === "personal")
    return (
      <span className="space-picture" style={{ width: AGENT_SIZE, height: AGENT_SIZE }}>
        <PersonalAgentAvatar size={32} />
      </span>
    );
  if (look.kind === "family" && look.picture)
    return (
      <BoostedPicture boosted={boosted} size={AGENT_SIZE} shape="rounded">
        <span className="space-picture" style={{ width: AGENT_SIZE, height: AGENT_SIZE }}>
          <GroupStickerPicture picture={look.picture} size={AGENT_SIZE} />
        </span>
      </BoostedPicture>
    );
  if (look.kind === "family" && look.people.length)
    return (
      <BoostedPicture boosted={boosted} size={AGENT_SIZE} shape={look.people.length === 1 ? "circle" : "rounded"}>
        <GroupFaces people={look.people} size={AGENT_SIZE} />
      </BoostedPicture>
    );
  return <span className="space-picture space-picture-empty" style={{ width: AGENT_SIZE, height: AGENT_SIZE }} aria-hidden="true" />;
}

export function GroupInvitationDot() {
  return <StatusDot variant="error" label={t("spacesPage.invitations")} aria-hidden="true"
    className="group-invitation-dot" data-testid="group-invitation-dot" />;
}

export function withInvitationCount(label: string, count: number) {
  return count > 0 ? [label, t("spacesPage.invitations"), count].join(", ") : label;
}

/** A menu row's unread: a red count for its unread chat, or a red dot for new Today posts. */
export function SpaceMarkView({ mark, muted = false }: { mark: SpaceMark; muted?: boolean }) {
  if (!mark) return null;
  return mark.kind === "count" ? (
    <span className="space-count" aria-hidden="true" data-testid="space-count" data-muted={muted || undefined}>
      {mark.text}
    </span>
  ) : (
    <span className="space-dot" aria-hidden="true" data-testid="space-dot" data-muted={muted || undefined} />
  );
}

/**
 * Where the switch's row sits and how wide it may be (family.ts, switchPlacement): on the bar's centre with its name
 * shortened, or centred between the buttons. The room is the switch's own element, a child of the bar between its
 * buttons; it is measured again whenever the bar, the room or the row change size. A switch at the leading edge (the
 * sidebar's header) is not centred: `centred` false measures nothing.
 */
function useSwitchPlacement(deps: unknown[], centred: boolean, settings: boolean) {
  const region = useRef<HTMLDivElement>(null);
  const [placement, setPlacement] = useState<SwitchPlacement>();
  useLayoutEffect(() => {
    const room = region.current;
    const bar = room?.parentElement;
    if (!centred || !room || !bar) return;
    const measure = () => {
      const unit = room.querySelector<HTMLElement>(".switch-unit");
      const barBox = bar.getBoundingClientRect();
      // A hidden bar (the other layout's) has no size: nothing to place until it shows.
      if (!unit || !barBox.width) return;
      const name = unit.querySelector<HTMLElement>(".owner-switch-name");
      // The row with its whole name: what the ellipsis hides is added back.
      const hidden = name ? name.scrollWidth - name.clientWidth : 0;
      const row = { width: unit.getBoundingClientRect().width + hidden, name: name ? name.scrollWidth : 0 };
      const next = switchPlacement(barBox, room.getBoundingClientRect(), row, settings);
      setPlacement((current) =>
        current && Math.abs(current.offset - next.offset) < 0.5 && Math.abs(current.width - next.width) < 0.5
          ? current
          : next,
      );
    };
    measure();
    const observer = new ResizeObserver(measure);
    observer.observe(bar);
    observer.observe(room);
    for (const part of room.querySelectorAll<HTMLElement>(".switch-unit, .owner-switch")) observer.observe(part);
    return () => observer.disconnect();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [...deps, centred, settings]);
  return { region, placement: centred ? placement : undefined };
}

/** The name the switch shows: the agent's in Personal, the Family's in a Family. */
export const lookName = (look: DrawnLook) =>
  look.kind === "personal" ? personalAgentName() : (look.name ?? "");

/** Fetches the kept pictures of every space at once, so the first switch draws without waiting. */
export function usePreloadedLooks() {
  const { spaces } = useActiveOwner();
  const { resolved } = useAppearance();
  useEffect(() => {
    preloadPictures([
      avatarURL(resolved),
      ...Object.values(spaces.families).flatMap((look) => look.people.map((person) => person.imageUrl)),
    ]);
  }, [spaces, resolved]);
}

// --- The switch ----------------------------------------------------------------------------------------------------

export const SPACES_PATH = "/spaces";

/**
 * Whether the switch shows: Main Chat's centre and the sidebar's header are the switch (contracts/family-everyday.md,
 * One app, one owner at a time).
 */
export function useOwnerSwitchShown() {
  return useFamilyShown();
}

export function OwnerSwitch({
  align = "centre",
  collapsed = false,
  invitations = 0,
  onChosen,
  otherSpaces,
}: {
  align?: "centre" | "start";
  collapsed?: boolean;
  invitations?: number;
  onChosen?: () => void;
  otherSpaces?: ControlMark;
} = {}) {
  const { owner } = useActiveOwner();
  const look = useSpaceLook();
  const familyName = useActiveFamilyName();
  const navigate = useNavigate();
  const { pathname } = useLocation();
  const name = lookName(look);
  const faces = look.kind === "family" ? Math.min(look.people.length, FACES) : 0;
  const centred = align === "centre";
  const elsewhere = otherSpaces !== undefined;
  const settings = !elsewhere && !collapsed && !!owner;
  const boosted = useGroupBoosted(owner);
  const { region, placement } = useSwitchPlacement([name, look.kind, faces, look.known, boosted], centred, settings);
  const named = name || (owner ? familyName ?? switchText.family : personalAgentName());
  const label = owner && boosted ? boostedName(named) : named;
  const elsewhereCount = typeof otherSpaces === "number" ? otherSpaces : 0;
  if (elsewhere && elsewhereCount <= 0 && otherSpaces !== "dot") return null;
  const openSpaces = () => {
    onChosen?.();
    if (pathname !== SPACES_PATH) navigate(SPACES_PATH);
  };
  if (elsewhere)
    return (
      <div className="other-spaces-region">
        <Button
          label={elsewhereCount > 0 ? t("familyContext.otherSpacesUnread", { elsewhereCount }) : t("familyContext.newPostsOtherSpaces")}
          variant="ghost"
          className="other-spaces"
          onClick={openSpaces}
          data-testid="other-spaces"
        >
          <span className="other-spaces-row">
            <span className="other-spaces-label">{t("familyContext.otherSpaces")}</span>
            {elsewhereCount > 0 ? (
              <span className="unread-count" aria-hidden="true">{badgeText(elsewhereCount)}</span>
            ) : (
              <span className="space-dot" aria-hidden="true" data-testid="other-spaces-dot" />
            )}
          </span>
        </Button>
      </div>
    );
  return (
    <div className={centred ? "switch-region" : "switch-start"} ref={region}>
      <span
        className="switch-unit"
        style={placement ? { left: placement.offset, maxWidth: placement.width } : undefined}
      >
        <Button
          label={withInvitationCount(label, invitations)}
          variant="ghost"
          className="owner-switch"
          onClick={openSpaces}
          data-testid={centred ? "owner-switch" : "sidebar-switch"}
        >
          <span className="owner-switch-row">
            <span className="owner-switch-picture">
              <SpacePicture look={look} boosted={owner ? boosted : undefined} />
            </span>
            {name && !collapsed && <b className="owner-switch-name">{name}</b>}
            {!collapsed && <ChevronDown className="owner-switch-chevron" aria-hidden="true" width={12} height={12} />}
            {invitations > 0 && <GroupInvitationDot />}
          </span>
        </Button>
        {settings && (
          <Button
            label={switchText.settings}
            icon={<Users />}
            isIconOnly
            variant="ghost"
            className="switch-settings"
            onClick={() => {
              navigate(spaceSettingsRoute("family"));
              onChosen?.();
            }}
            data-testid="owner-settings"
          />
        )}
      </span>
    </div>
  );
}

/**
 * A page whose content follows the open space says, in a Family, whose it is, so nobody shares without knowing. It
 * shows nothing in Personal.
 */
export function FamilySpaceNote({ text }: { text: (family: string) => string }) {
  const { owner } = useActiveOwner();
  const name = useActiveFamilyName();
  if (!owner || !name) return null;
  return (
    <Banner
      status="info"
      title={text(name)}
      icon={<FamilyMark size={18} />}
      collapsible={false}
      className="family-space-note"
      data-testid="family-space-note"
    />
  );
}

/** The open Family's name under a page's title (Today, Gadgets, Triggers, Connections); nothing in Personal. */
export function useSpaceLine() {
  const { owner } = useActiveOwner();
  const name = useActiveFamilyName();
  return owner ? name : undefined;
}
