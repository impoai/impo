import { createContext, useCallback, useContext, useEffect, useLayoutEffect, useRef, useState } from "react";
import { useQuery } from "@tanstack/react-query";
import { useNavigate } from "react-router";
import { ChevronDown, Mail, Plus, Settings, User, Users } from "lucide-react";
import { Banner } from "@astryxdesign/core/Banner";
import {
  DropdownMenu,
  DropdownMenuDivider,
  DropdownMenuItem,
  DropdownMenuRadioGroup,
  DropdownMenuRadioItem,
} from "@astryxdesign/core/DropdownMenu";
import { useProfile, useSession } from "./session";
import { Button } from "./ui";
import {
  canCreateFamily,
  familyContexts,
  familyEnabled,
  familySettingsShown,
  initials,
  peopleLine,
  sameOwner,
  SWITCH_FACES,
  switchFamilies,
  switchPlacement,
  type SwitchPlacement,
  switchRows,
  switchShown,
  switchText,
  type FamilyRead,
  type FamilyInvite,
  type FamilyMember,
  type OwnerContext,
} from "./family";
import { drawnLook, joinedCount, keptRole, noSpaces, type DrawnLook, type KeptSpaces, type LookPerson } from "./spaces";
import { avatarURL, personalAgentName } from "./personal-agent";
import { PersonalAgentAvatar } from "./PersonalAgentAvatar";
import { useAccountUnread, useMarks } from "./read-state";
import {
  badgeText,
  spaceMarkLabel,
  spaceOf,
  spaceRowMark,
  type SpaceMark,
} from "./read-state-logic";

/**
 * The open space for the signed-in account (contracts/family.md, Active context; contracts/family-everyday.md, One
 * app, one owner at a time). Everything below `OwnedAccount` is mounted once per owner, so a switch starts with
 * empty caches; what the switch draws comes from the kept spaces until this owner's reads answer.
 */
export interface ActiveOwner {
  /** The open Family's ownerId; undefined in Personal. */
  owner: string | undefined;
  switchTo: (owner: string | undefined) => void;
  notice?: string;
  showNotice: (text: string) => void;
  dismissNotice: () => void;
  /** What this device keeps of the account's spaces (spaces.ts). */
  spaces: KeptSpaces;
  keep: (change: (spaces: KeptSpaces) => KeptSpaces) => void;
  /** Someone with only a Family is setting up their own Impo, in Personal. */
  settingUp: boolean;
  setSettingUp: (on: boolean) => void;
}
const ActiveOwnerContext = createContext<ActiveOwner>({
  owner: undefined,
  switchTo: () => {},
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
  const { api } = useSession();
  return useQuery({
    queryKey: ["family", "contexts"],
    queryFn: ({ signal }) => api.get<{ contexts: OwnerContext[] }>("/contexts", signal),
    enabled,
  });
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
  const { api } = useSession();
  return useQuery({
    queryKey: ["family-invites"],
    queryFn: ({ signal }) => api.get<{ invites: FamilyInvite[] }>("/family/invites", signal),
    enabled,
  });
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

/** What the switch draws for the open space (contracts/family-everyday.md, The switch's look). */
export function useSpaceLook(): DrawnLook {
  const { owner, spaces } = useActiveOwner();
  const profile = useProfile().data;
  const name = useActiveFamilyName();
  const members = useFamilyMembers(useFamilyShown() && !!owner).data?.members;
  return drawnLook(owner, spaces, { profile: owner ? undefined : profile, familyName: name, members });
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
  detail: string;
  look: DrawnLook;
  mark: SpaceMark;
  open: boolean;
};

export function useSpaceChoices(): SpaceChoice[] {
  const { owner, spaces } = useActiveOwner();
  const shown = useFamilyShown();
  const contexts = useContexts(shown).data?.contexts;
  const read = useFamily(shown).data;
  const members = useFamilyMembers(shown && (!!owner || !!read?.family)).data?.members;
  const profile = useProfile().data;
  const familyName = useActiveFamilyName();
  const unread = useAccountUnread()?.spaces ?? [];
  const counts = useMarks();
  const familyOnly = profile ? profile.onboarded === false && familyEnabled(profile) : spaces.familyOnly;
  const shownFamily = read?.family?.id ?? owner;
  const rows = switchRows({
    owner,
    familyOnly,
    families: switchFamilies(contexts, read?.family, owner, familyName),
    shownFamily,
    people: members ? joinedCount(members) : 0,
    invite: undefined,
    canCreate: false,
  });
  return rows.flatMap((row): SpaceChoice[] =>
    row.kind === "personal"
      ? [{
          owner: undefined,
          title: row.title,
          detail: row.detail,
          look: drawnLook(undefined, spaces, { profile: owner ? undefined : profile }),
          mark: spaceRowMark(spaceOf(unread, undefined), counts),
          open: !owner,
        }]
      : row.kind === "family"
        ? [{
            owner: row.id,
            title: row.title,
            detail: row.detail,
            look: drawnLook(row.id, spaces, {
              familyName: row.title,
              members: sameOwner(row.id, shownFamily) ? members : undefined,
            }),
            mark: spaceRowMark(spaceOf(unread, row.id), counts),
            open: sameOwner(row.id, owner),
          }]
        : [],
  );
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
      style={{ width: size, height: size, fontSize: Math.max(9, Math.round(size * 0.4)) }}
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

/** The switch's picture sizes (contracts/family-everyday.md, The switch's layout). */
const AGENT_SIZE = 28;
const FACE_SIZE = 24;

/**
 * The open space's picture: Personal's agent as a 28 pt circle, or the first three of a Family's faces at 24 pt,
 * each overlapping the one before by half. With no look yet the slot stays empty at the same size; never another
 * space's picture or a stand-in.
 */
export function SpacePicture({ look }: { look: DrawnLook }) {
  if (look.kind === "personal" && look.known)
    return (
      <span className="space-picture" style={{ width: AGENT_SIZE, height: AGENT_SIZE }}>
        <PersonalAgentAvatar
          profile={{ assistantName: look.name, avatarIndex: look.avatarIndex }}
          size={32}
        />
      </span>
    );
  if (look.kind === "family" && look.people.length)
    return (
      <span className="space-picture" style={{ height: FACE_SIZE }}>
        <FacePile people={look.people} size={FACE_SIZE} max={SWITCH_FACES} overlap={0.5} />
      </span>
    );
  const size = look.kind === "family" ? FACE_SIZE : AGENT_SIZE;
  return <span className="space-picture space-picture-empty" style={{ width: size, height: size }} aria-hidden="true" />;
}

/** A menu row's unread: a red count for its unread chat, or a red dot for new Today posts. */
export function SpaceMarkView({ mark }: { mark: SpaceMark }) {
  if (!mark) return null;
  return mark.kind === "count" ? (
    <span className="space-count" aria-hidden="true" data-testid="space-count">
      {mark.text}
    </span>
  ) : (
    <span className="space-dot" aria-hidden="true" data-testid="space-dot" />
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
  look.kind === "personal"
    ? look.known
      ? personalAgentName()
      : ""
    : (look.name ?? "");

/** Fetches the kept pictures of every space at once, so the first switch draws without waiting. */
export function usePreloadedLooks() {
  const { spaces } = useActiveOwner();
  useEffect(() => {
    preloadPictures([
      avatarURL(spaces.personal?.avatarIndex),
      ...Object.values(spaces.families).flatMap((look) => look.people.map((person) => person.imageUrl)),
    ]);
  }, [spaces]);
}

// --- The switch ----------------------------------------------------------------------------------------------------

/**
 * Whether the switch shows: Main Chat's centre and the sidebar's header are the switch (contracts/family-everyday.md,
 * One app, one owner at a time).
 */
export function useOwnerSwitchShown() {
  const { owner } = useActiveOwner();
  const shown = useFamilyShown();
  const contexts = useContexts(shown).data?.contexts;
  const read = useFamily(shown).data;
  const invite = useFamilyInvites(shown).data?.invites[0];
  const profile = useProfile();
  // Before this launch's profile answers, the switch shows when it showed at the last launch.
  if (!profile.data) return shown;
  return switchShown({
    familyEnabled: shown,
    inFamilyContext: !!owner,
    families: Math.max(familyContexts(contexts).length, read?.family ? 1 : 0),
    invite,
    canCreate: canCreateFamily(read),
  });
}

export function OwnerSwitch({
  align = "centre",
  collapsed = false,
  onChosen,
  otherSpaces,
}: { align?: "centre" | "start"; collapsed?: boolean; onChosen?: () => void; otherSpaces?: number } = {}) {
  const { owner, spaces, setSettingUp } = useActiveOwner();
  const shown = useFamilyShown();
  const contexts = useContexts(shown).data?.contexts;
  const read = useFamily(shown).data;
  const invite = useFamilyInvites(shown).data?.invites[0];
  const members = useFamilyMembers(shown && (!!owner || !!read?.family)).data?.members;
  const profile = useProfile().data;
  const look = useSpaceLook();
  const familyName = useActiveFamilyName();
  const switchSpace = useSwitchSpace();
  const navigate = useNavigate();
  const unread = useAccountUnread()?.spaces ?? [];
  const counts = useMarks();
  const familyOnly = profile ? profile.onboarded === false && familyEnabled(profile) : spaces.familyOnly;
  const families = switchFamilies(contexts, read?.family, owner, familyName);
  const rows = switchRows({
    owner,
    familyOnly,
    families,
    shownFamily: read?.family?.id ?? owner,
    people: members ? joinedCount(members) : 0,
    invite,
    canCreate: canCreateFamily(read),
  });
  const name = lookName(look);
  const faces = look.kind === "family" ? Math.min(look.people.length, SWITCH_FACES) : 0;
  const centred = align === "centre";
  const elsewhere = otherSpaces !== undefined;
  const settings =
    !elsewhere && !collapsed && familySettingsShown(owner, contexts, keptRole(spaces, owner), read?.family);
  const { region, placement } = useSwitchPlacement([name, look.kind, faces, look.known], centred, settings);
  const label = owner
    ? `${familyName ?? switchText.family}, ${peopleLine(members ? joinedCount(members) : 0)}`
    : `${switchText.personal}, only you, with ${name || personalAgentName()}`;
  const rowLabel = (title: string, detail: string, mark: SpaceMark) =>
    [title, detail, spaceMarkLabel(mark)].filter(Boolean).join(", ");
  const spaceRows = rows.filter((row) => row.kind === "personal" || row.kind === "family");
  const actionRows = rows.filter((row) => row.kind !== "personal" && row.kind !== "family");
  if (elsewhere && (otherSpaces ?? 0) <= 0) return null;
  const menu = (
    <DropdownMenu
      button={elsewhere ? {
        label: `${otherSpaces} unread messages in other spaces`,
        variant: "ghost",
        className: "other-spaces",
        children: (
          <span className="other-spaces-row">
            <span className="other-spaces-label">Other spaces</span>
            <span className="unread-count" aria-hidden="true">{badgeText(otherSpaces ?? 0)}</span>
          </span>
        ),
      } : {
        label,
        variant: "ghost",
        className: "owner-switch",
        children: (
          <span className="owner-switch-row">
            <span className="owner-switch-picture">
              <SpacePicture look={look} />
            </span>
            {/* Folded to icons, the sidebar keeps the picture; the name is in the label. */}
            {name && !collapsed && <b className="owner-switch-name">{name}</b>}
            {!collapsed && <ChevronDown className="owner-switch-chevron" aria-hidden="true" width={12} height={12} />}
          </span>
        ),
      }}
      hasChevron={false}
      alignment={elsewhere ? "end" : centred ? "center" : "start"}
      menuWidth={260}
      // At most 320 px and the screen less 32 px; a long space name ends with "…" (The switch's layout).
      className="owner-switch-menu"
      data-testid={elsewhere ? "other-spaces" : centred ? "owner-switch" : "sidebar-switch"}
    >
      <DropdownMenuRadioGroup
        label="Spaces"
        value={owner?.toLowerCase() ?? "personal"}
        onChange={(value) => void switchSpace(value === "personal" ? undefined : value, onChosen)}
      >
        {spaceRows.map((row) => {
          if (row.kind !== "personal" && row.kind !== "family") return null;
          // Each space row ends with its unread, the open one too (contracts/read-state.md, Spaces).
          const mark = spaceRowMark(spaceOf(unread, row.kind === "family" ? row.id : undefined), counts);
          return row.kind === "personal" ? (
            <DropdownMenuRadioItem
              key="personal"
              value="personal"
              label={<span className="space-row-name">{row.title}</span>}
              description={row.detail}
              aria-label={rowLabel(row.title, row.detail, mark)}
              icon={<User strokeWidth={1.75} />}
              endContent={<SpaceMarkView mark={mark} />}
              data-testid="owner-personal"
            />
          ) : (
            <DropdownMenuRadioItem
              key={row.id}
              value={row.id.toLowerCase()}
              label={<span className="space-row-name">{row.title}</span>}
              description={row.detail}
              aria-label={rowLabel(row.title, row.detail, mark)}
              icon={<FamilyMark size={16} />}
              endContent={<SpaceMarkView mark={mark} />}
              data-testid="owner-family"
            />
          );
        })}
      </DropdownMenuRadioGroup>
      {!!actionRows.length && <DropdownMenuDivider />}
      {actionRows.map((row) =>
        row.kind === "setUp" ? (
          <DropdownMenuItem
            key="setUp"
            label={row.title}
            icon={<User strokeWidth={1.75} />}
            onClick={() =>
              void switchSpace(undefined, () => {
                setSettingUp(true);
                onChosen?.();
              })
            }
            data-testid="owner-setup"
          />
        ) : row.kind === "familyPage" ? (
          <DropdownMenuItem
            key="familyPage"
            label={row.title}
            icon={<Users strokeWidth={1.75} />}
            onClick={() => {
              navigate("/settings#family");
              onChosen?.();
            }}
            data-testid="owner-family-page"
          />
        ) : row.kind === "create" ? (
          <DropdownMenuItem
            key="create"
            label={row.title}
            icon={<Plus strokeWidth={1.75} />}
            onClick={() => {
              navigate("/settings?create=1#family");
              onChosen?.();
            }}
            data-testid="owner-create"
          />
        ) : null,
      )}
    </DropdownMenu>
  );
  if (elsewhere) return <div className="other-spaces-region">{menu}</div>;
  return (
    <div className={centred ? "switch-region" : "switch-start"} ref={region}>
      <span
        className="switch-unit"
        style={placement ? { left: placement.offset, maxWidth: placement.width } : undefined}
      >
        {menu}
        {settings && (
          <Button
            label={switchText.settings}
            icon={<Settings />}
            isIconOnly
            variant="ghost"
            className="switch-settings"
            onClick={() => {
              navigate("/settings#family");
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
