import { useCatchUpNotice, useMessageSync, useMessageSyncState } from "./message-sync-view";
import { interfaceLanguage, t } from "./i18n/runtime";
import { BoostedPicture } from "./BoostBadge";
import { createContext, memo, useCallback, useContext, useEffect, useLayoutEffect, useRef, useState, type ReactNode } from "react";
import { Navigate, useLocation, useNavigate } from "react-router";
import { ArrowUpRight, BellOff, KeyRound, Mail, Plus, RefreshCw, Settings as SettingsIcon, UserPlus, Users } from "lucide-react";
import { LazyContextMenu } from "./LazyContextMenu";
import { useLatestCallback, useStableValue } from "./stable-values";
import { DropdownMenu } from "@astryxdesign/core/DropdownMenu";
import { Item } from "@astryxdesign/core/Item";
import { StackItem } from "@astryxdesign/core/Stack";
import { Spinner } from "@astryxdesign/core/Spinner";
import {
  GroupFaces,
  GroupInvitationDot,
  SpaceMarkView,
  FamilyMark,
  useActiveOwner,
  useCanCreateGroup,
  useContexts,
  useFamily,
  useFamilyInvites,
  useFamilyOnly,
  useFamilyShown,
  useSpaceChoices,
  useSwitchSpace,
  type SpaceChoice,
} from "./FamilyContext";
import { useFamilyJoin } from "./FamilyJoin";
import { DesktopUpdateNavButton } from "./Desktop";
import { useAppearance } from "./appearance";
import { GroupStickerPicture } from "./GroupPicture";
import { familyErrorMessage, invitedBy, switchText } from "./family";
import { drawnLook } from "./spaces";
import { personalAgentName } from "./personal-agent";
import { SpaceRowLines, spaceRowLabel } from "./SpaceRowLines";
import { Button, HStack, VStack } from "./ui";
import { useSession } from "./session";
import { enablePush, pushState } from "./push";
import { spaceSettingsRoute } from "./wide-navigation";
import { GroupListRewindButton, useDesktopRewind } from "./DesktopRewind";
import { rewindCapturing } from "./rewind-controls";
import { useConversationPages } from "./SidebarConversations";
import { moveInList, rememberRow, useRowFocusReturn } from "./list-keys";
import { GroupWorkLink } from "./GroupWorkRecovery";
import { macDesktop, useDesktopLayout } from "./desktop-chrome";
import { GroupMuteNotice, useGroupMute } from "./GroupMute";
import { countMark } from "./read-state-logic";
import { HomeDock } from "./HomeDock";
import { StarredStrip, StripCell, muteMenuItem, starMenuItem, useCircleMenu } from "./StarredCircles";
import { starredFirst, useStarredCircles } from "./starred-circles";
import { useShopProducts, type ShopProduct } from "./gadget-shop";


function GroupListTitle({ offline, refresh }: { offline: boolean; refresh: () => void }) {
  const receiving = useCatchUpNotice(!offline);
  return <HStack className="spaces-title-slot" gap={1} hAlign="center" vAlign="center" role="status" aria-live="polite">
    {(offline || receiving) &&
    <HStack className="space-sync-status" gap={1} hAlign="center" vAlign="center" data-testid="groups.syncStatus">
    {offline ? <Button label={t("spacesPage.notConnected")} tooltip={t("chat.reload")}
      variant="ghost" size="sm" icon={<RefreshCw />} onClick={refresh} /> : <><Spinner size="sm" aria-hidden="true" /><small title={t("chat.receivingMessages")}>{t("chat.receivingMessages")}</small></>}
    </HStack>}
  </HStack>;
}

function useSpaceListRefresh(enabled: boolean) {
  const engine = useMessageSync();
  const { phase, complete } = useMessageSyncState();
  const { restoring } = useSession();
  const { spaces } = useActiveOwner();
  const contexts = useContexts(enabled);
  const family = useFamily(enabled);
  const invites = useFamilyInvites(enabled);
  const [refreshing, setRefreshing] = useState(false);
  return {
    known: !!contexts.data || complete || spaces.membershipsKnown === true,
    refresh: () => {
      if (enabled) {
        setRefreshing(true);
        void Promise.all([contexts.refetch(), family.refetch(), invites.refetch()]).finally(() => setRefreshing(false));
      }
      engine?.wake();
    },
    refreshing,
    offline: !!restoring || phase === "offline",
    error: contexts.error ?? family.error ?? invites.error,
    invites: invites.data?.invites ?? [],
    showInvites: invites.isError || !!invites.data?.invites.length,
  };
}

function useWorkingStatus() {
  const rewind = useDesktopRewind().state;
  const { conversations } = useConversationPages(false);
  const familyOnly = useFamilyOnly();
  const name = personalAgentName();
  const working = conversations.some(({ status }) => status === "queued" || status === "in_progress");
  return (choice: SpaceChoice) => !choice.owner && familyOnly ? switchText.setUp
    : !choice.owner && rewind?.status === "recording" ? t(rewindCapturing(rewind) ? "spacesPage.rewindRecording" : "localRewind.noInput")
    : choice.open && working ? t("spacesPage.agentWorking", { agent: name }) : undefined;
}

function NotificationsOffRow() {
  const { api } = useSession();
  const navigate = useNavigate();
  const [state, setState] = useState(() => pushState(api.account));
  const [busy, setBusy] = useState(false);
  useEffect(() => {
    const update = () => setState(pushState(api.account));
    update();
    window.addEventListener("focus", update);
    return () => window.removeEventListener("focus", update);
  }, [api.account]);
  if (state !== "off" && state !== "blocked") return null;
  const turnOn = async () => {
    if (busy) return;
    if (state === "blocked") {
      navigate(spaceSettingsRoute("notifications"));
      return;
    }
    setBusy(true);
    try {
      setState(await enablePush(api));
    } catch {
      navigate(spaceSettingsRoute("notifications"));
    } finally {
      setBusy(false);
    }
  };
  return <PageRow className="spaces-action spaces-notice" label={t("spacesPage.notificationsOff")}
    start={<ActionIcon icon={<BellOff strokeWidth={1.75} />} />}
    end={<b className="spaces-notice-action">{t("spacesPage.turnOn")}</b>}
    run={() => void turnOn()} testId="groups.notificationsOff" />;
}

function useGroupList(chatShown = false) {
  const choices = useSpaceChoices();
  const familyOnly = useFamilyOnly();
  const { spaces } = useActiveOwner();
  const status = useWorkingStatus();
  const changeMute = useLatestCallback(useGroupMute().change);
  const personal: SpaceChoice | undefined = choices.find((choice) => !choice.owner) ?? (familyOnly ? {
    owner: undefined, title: "", look: drawnLook(undefined, spaces, {}), open: false, mark: undefined,
  } : undefined);
  return {
    choices, familyOnly, status, changeMute, chatShown,
    personal: useStableValue(personal && { ...personal, title: t("app.name") }),
  };
}

function PersonalRow({ rows: { personal, status, changeMute, chatShown }, choose }: {
  rows: ReturnType<typeof useGroupList>;
  choose: (choice: SpaceChoice) => void;
}) {
  const chooseRow = useLatestCallback(choose);
  return personal ? <SpaceRow choice={personal} status={status(personal)} choose={chooseRow} changeMute={changeMute} chatShown={chatShown} /> : null;
}

function GroupListRows({ rows: { choices, personal, familyOnly, status, changeMute, chatShown }, phone = false, choose, openInvites, createGroup, join, list }: {
  rows: ReturnType<typeof useGroupList>;
  phone?: boolean;
  choose: (choice: SpaceChoice) => void;
  openInvites: () => void;
  createGroup: () => void;
  join: () => void;
  list: ReturnType<typeof useSpaceListRefresh>;
}) {
  const canCreate = useCanCreateGroup();
  const chooseRow = useLatestCallback(choose);
  const groups = choices.filter((choice) => choice.owner);
  const firstGroup = list.known && canCreate && choices.length === 1 && !!personal && !familyOnly;
  const invite = list.invites.length === 1 ? list.invites[0] : undefined;
  const products = useShopProducts(firstGroup);
  return <>
    <NotificationsOffRow />
    <GroupMuteNotice />
    {phone ? <HStack className="circle-heading" gap={1} vAlign="center">
      <h2 className="circle-section">{t("circle.title")}</h2>
      <GroupListTitle offline={list.offline} refresh={list.refresh} />
      <RefreshButton list={list} />
      {macDesktop && <JoinButton join={join} />}
    </HStack> : (firstGroup || groups.length > 0 || list.showInvites) && <h2 className="circle-section">{t("circle.title")}</h2>}
    {list.showInvites && <InvitationsRow count={list.invites.length} detail={invite && invitedBy(invite)} open={openInvites} />}
    {groups.map((choice) => <SpaceRow key={choice.owner} choice={choice} status={status(choice)} choose={chooseRow} changeMute={changeMute} chatShown={chatShown} />)}
    {firstGroup && <VStack className="circle-guide" hAlign="center" gap={3} padding={4}>
      <HStack className="circle-guide-art" gap={0} vAlign="center" hAlign="center" aria-hidden>
        <img src="/app/assets/circle-travel.svg" alt="" draggable={false} />
        <ImpoHomeAvatar />
        <img src="/app/assets/toymix-mark.png" alt="" draggable={false} />
      </HStack>
      <VStack gap={2} hAlign="center">
        <h3>{t("circle.together")}</h3>
        <p>{t("circle.guide")}</p>
      </VStack>
      <VStack gap={1} width="100%">
        <Button label={t("circle.create")} icon={<UserPlus />} variant="primary" onClick={createGroup} data-testid="owner-create" />
        <Button label={t("circle.join")} variant="ghost" onClick={join} data-testid="owner-join" />
      </VStack>
    </VStack>}
    <GadgetShop products={products} />
    {!!list.error && !list.offline && <VStack className="spaces-error" gap={2} hAlign="start">
      <small className="muted">{familyErrorMessage(list.error)}</small>
      <Button label={t("app.tryAgain")} variant="secondary" size="sm" onClick={list.refresh} />
    </VStack>}
    <GroupWorkLink />
  </>;
}

function GadgetShop({ products }: { products: ShopProduct[] }) {
  if (!products.length) return null;
  const names = new Intl.ListFormat(interfaceLanguage()).format(products.map(({ name }) => name));
  return <VStack as="section" className="gadget-shop" gap={2} aria-labelledby="gadget-shop-title">
    <h2 className="circle-section" id="gadget-shop-title">{t("circle.buyGadget", { name: names })}</h2>
    {products.map((product) => <PageRow key={product.url} className="gadget-shop-card" label={product.name}
      description={<span className="gadget-shop-words">
        {product.summary && <span>{product.summary}</span>}
        {product.price && <b>{product.price}</b>}
        {product.seller && <small>{product.seller}</small>}
      </span>}
      start={<img className="gadget-shop-picture" src={product.image} alt="" draggable={false} />}
      end={<ArrowUpRight className="gadget-shop-open" aria-hidden="true" />}
      run={() => window.open(product.url, "_blank", "noopener,noreferrer")} testId="groups.buyGadget" />)}
  </VStack>;
}

function RefreshButton({ list }: { list: ReturnType<typeof useSpaceListRefresh> }) {
  return <Button label={t("spacesPage.refresh")} icon={<RefreshCw />} isIconOnly variant="ghost"
    isLoading={list.refreshing} onClick={list.refresh} />;
}

function JoinButton({ join }: { join: () => void }) {
  return <Button label={t("spacesPage.joinWithCode")} icon={<KeyRound />} isIconOnly variant="ghost"
    onClick={join} data-testid="groups.join" />;
}

function StripLeading({ create, join, rewind }: { create: () => void; join: () => void; rewind: boolean }) {
  return <>
    <span className="star-cell">
      <StripCell label={t("starred.new")} dims>
        {macDesktop ? <Button label={t("circle.create")} icon={<Plus />} isIconOnly variant="toolbar" onClick={create} data-testid="groups.add" />
          : <GroupListCreateMenu create={create} join={join} />}
      </StripCell>
    </span>
    {rewind && <GroupListRewindButton strip />}
  </>;
}

function SettingsButton({ navigate }: { navigate: () => void }) {
  return <Button label={t("app.settings")} icon={<SettingsIcon />} isIconOnly variant="toolbar"
    onClick={navigate} data-testid="groups.me" />;
}

function GroupListHeader({ list, create, join, settings, rewind }: {
  list: ReturnType<typeof useSpaceListRefresh>;
  create: () => void;
  join: () => void;
  settings: () => void;
  rewind: boolean;
}) {
  return <VStack className="group-list-header" gap={0}>
    <HStack className="spaces-titlebar" gap={2} vAlign="center">
      <StackItem size="fill" aria-hidden="true" />
      <GroupListTitle offline={list.offline} refresh={list.refresh} />
      <HStack className="spaces-title-actions" gap={0} hAlign="end">
        {!macDesktop && <GroupListCreateMenu create={create} join={join} />}
      </HStack>
    </HStack>
    <HStack className="spaces-header-tools" gap={1} vAlign="center">
      <SettingsButton navigate={settings} />
      {rewind && !macDesktop && <GroupListRewindButton />}
      <DesktopUpdateNavButton iconOnly />
      <RefreshButton list={list} />
      {macDesktop && <JoinButton join={join} />}
    </HStack>
  </VStack>;
}

function useOpenListChat() {
  const navigate = useNavigate();
  const switchSpace = useSwitchSpace();
  return useCallback((choice: SpaceChoice, replace = false) => {
    if (document.activeElement instanceof HTMLTextAreaElement) document.activeElement.blur();
    switchSpace(choice.owner, () => navigate("/", { replace }));
  }, [navigate, switchSpace]);
}

export default function SpacesPage({ root = false }: { root?: boolean }) {
  const openListChat = useOpenListChat();
  const shown = useFamilyShown();
  const familyOnly = useFamilyOnly();
  const list = useSpaceListRefresh(shown);
  const rows = useGroupList();
  const { setSettingUp } = useActiveOwner();
  const switchSpace = useSwitchSpace();
  const join = useFamilyJoin();
  const navigate = useNavigate();
  const { key } = useLocation();
  const leaving = useRef(false);
  const afterLeaving = useRef<() => void>(undefined);
  useEffect(() => () => afterLeaving.current?.(), []);
  const leave = (then?: () => void) => {
    if (root) {
      if (then) {
        then();
        navigate("/", { replace: true });
      }
      return;
    }
    if (leaving.current) return;
    leaving.current = true;
    afterLeaving.current = then;
    if (key === "default") navigate("/", { replace: true });
    else navigate(-1);
  };
  const escape = useRef(leave);
  escape.current = leave;
  useEffect(() => {
    const close = (event: KeyboardEvent) => {
      if (event.key !== "Escape" || event.defaultPrevented || event.isComposing) return;
      const covered = Array.from(document.querySelectorAll('[aria-modal="true"], dialog[open]'))
        .some((element) => element.checkVisibility());
      if (covered) return;
      event.preventDefault();
      escape.current();
    };
    window.addEventListener("keydown", close);
    return () => window.removeEventListener("keydown", close);
  }, []);
  if (!shown) return <Navigate to="/" replace />;
  const create = () => navigate("/settings?create=1#family", { replace: !root });
  const joinByCode = () => leave(() => join.start());
  const choose = (choice: SpaceChoice) => {
    if (familyOnly && !choice.owner) leave(() => {
      switchSpace(undefined);
      setSettingUp(true);
    });
    else if (root) openListChat(choice, true);
    else leave(choice.open ? undefined : () => switchSpace(choice.owner));
  };
  return (
    <>
      <VStack as="section" aria-label={t("app.spaces")} className="page spaces-page" gap={3} data-testid="spaces.page">
        <StarredStrip choices={rows.choices} choose={choose} changeMute={rows.changeMute}
          leading={<StripLeading create={create} join={joinByCode} rewind={!familyOnly} />} />
        <VStack className="wide-space-rows spaces-page-rows" gap={1}>
          {familyOnly && <PersonalRow rows={rows} choose={choose} />}
          <GroupListRows phone rows={rows} choose={choose} list={list} createGroup={create} join={joinByCode}
            openInvites={() => navigate(spaceSettingsRoute("family", { received: "1" }), { replace: !root })} />
        </VStack>
      </VStack>
      <HomeDock personal={rows.personal} settings={() => navigate("/settings", { replace: !root })}
        setUp={familyOnly && rows.personal ? () => choose(rows.personal!) : undefined} />
    </>
  );
}

export const SpacesColumnMemory = createContext({
  scroll: { current: 0 },
});

export function SpacesColumn() {
  const openListChat = useOpenListChat();
  const shown = useFamilyShown();
  const familyOnly = useFamilyOnly();
  const list = useSpaceListRefresh(shown);
  const { setSettingUp } = useActiveOwner();
  const switchSpace = useSwitchSpace();
  const navigate = useNavigate();
  const chatShown = useLocation().pathname === "/";
  const rows = useGroupList(chatShown);
  const join = useFamilyJoin();
  const { scroll } = useContext(SpacesColumnMemory);
  const engine = useMessageSync();
  const { complete } = useMessageSyncState();
  useEffect(() => { if (complete) engine?.warmAll(); }, [engine, complete]);
  const warm = (target: EventTarget) => {
    const row = target instanceof Element ? target.closest<HTMLElement>(".spaces-row,[data-star]")?.dataset : undefined;
    const key = row?.rowKey ?? row?.star;
    if (key) engine?.warm(key === "personal" ? undefined : key);
  };
  const scroller = useRef<HTMLDivElement>(null);
  const listed = useRef<HTMLDivElement>(null);
  useLayoutEffect(() => {
    if (scroller.current) scroller.current.scrollTop = scroll.current;
  }, [scroll]);
  useRowFocusReturn(listed, ".spaces-row");

  const createGroup = () => navigate(spaceSettingsRoute("family", { create: "1" }));
  const choose = (choice: SpaceChoice) => {
    if (familyOnly && !choice.owner) switchSpace(undefined, () => { setSettingUp(true); navigate("/"); });
    else openListChat(choice);
  };
  return (
    <VStack as="section" className="wide-spaces" gap={0} aria-label={t("circle.title")}>
      <VStack className="wide-spaces-header" gap={0}>
        <GroupListHeader list={list} create={createGroup} join={() => join.start()}
          settings={() => navigate("/settings")} rewind={!familyOnly} />
      </VStack>
      <VStack className="wide-space-list" gap={0} ref={listed}
        onKeyDown={(event) => moveInList(event, ".spaces-row")}
        onPointerDown={(event) => warm(event.target)}
        onClick={(event) => rememberRow(event, ".spaces-row")}>
        {macDesktop && <StarredStrip choices={rows.choices} choose={choose} changeMute={rows.changeMute} compact
          leading={<StripLeading create={createGroup} join={() => join.start()} rewind={!familyOnly} />} />}
        <VStack className="wide-space-rows wide-space-pinned" paddingInline={3} gap={1}>
          <PersonalRow rows={rows} choose={choose} />
        </VStack>
        {!macDesktop && <StarredStrip choices={rows.choices} choose={choose} changeMute={rows.changeMute} />}
        <VStack className="wide-space-rows" paddingInline={3} gap={1} ref={scroller}
          onScroll={(event) => { scroll.current = event.currentTarget.scrollTop; }}>
          <GroupListRows rows={rows} choose={choose} list={list} createGroup={createGroup} join={() => join.start()}
            openInvites={() => navigate(spaceSettingsRoute("family", { received: "1" }))} />
        </VStack>
      </VStack>
    </VStack>
  );
}

export function MacCommands() {
  const choices = useSpaceChoices();
  const openListChat = useOpenListChat();
  const canCreate = useCanCreateGroup();
  const join = useFamilyJoin();
  const navigate = useNavigate();
  const agent = personalAgentName();
  const { owners } = useStarredCircles();
  const spaces = [...choices.filter((choice) => !choice.owner), ...starredFirst(owners, choices.filter((choice) => choice.owner))];
  const menu = JSON.stringify(spaces.map((choice) =>
    (choice.owner ? choice.title.trim() || t("settings.group") : agent).slice(0, 200)));
  useEffect(() => {
    void window.impoDesktop?.setSpaceMenu?.(JSON.parse(menu) as string[]).catch(() => {});
  }, [menu]);
  const latest = useRef({ spaces, canCreate, join });
  latest.current = { spaces, canCreate, join };
  useEffect(() => window.impoDesktop?.onCommand?.((command) => {
    const current = latest.current;
    if (command.kind === "space") {
      const choice = current.spaces[command.index];
      if (choice) openListChat(choice);
    } else if (command.kind === "new-group") {
      if (current.canCreate) navigate(spaceSettingsRoute("family", { create: "1" }));
      else current.join.start();
    }
  }), [navigate, openListChat]);
  return null;
}

function InvitationsRow({ open, detail, count }: { open: () => void; detail?: string; count: number }) {
  const label = t("spacesPage.invitations");
  return <PageRow className={count ? "spaces-action invitations-pending" : "spaces-action"} label={label} description={detail}
    aria-label={count ? [label, count, detail].filter(Boolean).join(", ") : label}
    start={<ActionIcon icon={<Mail />} pending={count > 0} />} end={<SpaceMarkView mark={countMark(count)} />} run={open} testId="owner-invitations" />;
}

function GroupListCreateMenu({ create, join }: { create: () => void; join: () => void }) {
  return (
    <DropdownMenu
      button={{ label: t("spacesPage.createOrJoin"), icon: <Plus />, isIconOnly: true, variant: "toolbar" }}
      hasChevron={false}
      items={[
        { label: switchText.create, icon: <Users />, onClick: create },
        { label: t("spacesPage.joinWithCode"), icon: <KeyRound />, onClick: join },
      ]}
    />
  );
}

export function ImpoHomeAvatar() {
  const { resolved } = useAppearance();
  return <img className="spaces-picture personal-mark" src={`/app/assets/impo-home-${resolved}.png`} alt="" draggable={false} />;
}

const SpaceRow = memo(function SpaceRow({ choice, choose, changeMute, status, chatShown }: {
  choice: SpaceChoice;
  choose: (choice: SpaceChoice) => void;
  changeMute: (owner: string, muted: boolean) => void;
  status?: string;
  chatShown: boolean;
}) {
  const menu = useCircleMenu();
  const { isStarred, toggle } = useStarredCircles();
  const owner = choice.owner;
  const hideDraft = chatShown && choice.open;
  const row = (
    <PageRow
      className="spaces-row"
      label={<SpaceRowLines choice={choice} status={status} hideDraft={hideDraft} />}
      aria-label={spaceRowLabel(choice, hideDraft)}
      aria-current={choice.open || undefined}
      start={owner ? <SpaceRowPicture choice={choice} /> : <ImpoHomeAvatar />}
      run={() => choose(choice)}
      testId={choice.owner ? "owner-family" : "owner-personal"}
      owner={choice.owner}
      rowKey={choice.owner ?? "personal"}
    />
  );
  if (!owner) return row;
  return (
    <LazyContextMenu
      presentation="adaptive"
      label={choice.title}
      data-testid="group.row.menu"
      data-space-row-menu=""
      {...menu}
      items={() => [starMenuItem(isStarred(owner), () => toggle(owner)), muteMenuItem(choice.muted === true, (muted) => changeMute(owner, muted))]}
    >
      {row}
    </LazyContextMenu>
  );
});

function PageRow({
  className,
  label,
  description,
  start,
  end,
  run,
  testId,
  owner,
  rowKey,
  "aria-label": ariaLabel,
  "aria-current": ariaCurrent,
}: {
  className: string;
  label: ReactNode;
  description?: ReactNode;
  start: ReactNode;
  end?: ReactNode;
  run: () => void;
  testId: string;
  owner?: string;
  rowKey?: string;
  "aria-label"?: string;
  "aria-current"?: boolean;
}) {
  return (
    <Item
      className={className}
      role="button"
      tabIndex={0}
      label={label}
      description={description}
      startContent={start}
      endContent={end}
      aria-label={ariaLabel}
      aria-current={ariaCurrent}
      onClick={run}
      onKeyDown={(event) => {
        if (event.key !== "Enter" && event.key !== " ") return;
        event.preventDefault();
        if (!event.repeat) run();
      }}
      data-owner={owner}
      data-row-key={rowKey}
      data-testid={testId}
    />
  );
}

function ActionIcon({ icon, pending = false }: { icon: ReactNode; pending?: boolean }) {
  return (
    <HStack as="span" className="spaces-action-icon" hAlign="center" vAlign="center" aria-hidden="true">
      {icon}
      {pending && <GroupInvitationDot />}
    </HStack>
  );
}

export function SpaceRowPicture({ choice: { look, boosted }, pop, size }: {
  choice: Pick<SpaceChoice, "look"> & { boosted?: boolean };
  pop?: boolean;
  size?: 40 | 48;
}) {
  const desktop = useDesktopLayout();
  const picture = size ?? (desktop ? 40 : 48);
  if (look.kind === "personal") return <ImpoHomeAvatar />;
  const people = look.people;
  const ring = { boosted, size: picture, pop };
  return look.picture || people.length ? (
    <span className="spaces-picture" aria-hidden="true">
      {look.picture ? (
        <BoostedPicture {...ring} shape="rounded"><GroupStickerPicture picture={look.picture} size={picture} /></BoostedPicture>
      ) : (
        <BoostedPicture {...ring} shape={people.length === 1 ? "circle" : "rounded"}>
          <GroupFaces people={people} size={picture} />
        </BoostedPicture>
      )}
    </span>
  ) : (
    <BoostedPicture {...ring} shape="circle">
      <span className="spaces-picture" aria-hidden="true"><FamilyMark size={24} /></span>
    </BoostedPicture>
  );
}
