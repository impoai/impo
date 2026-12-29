import { useState } from "react";
import { useLocation, useNavigate } from "react-router";
import { StatusDot } from "@astryxdesign/core/StatusDot";
import { Spinner } from "@astryxdesign/core/Spinner";
import { ChevronDown, ChevronLeft, Folder, MapPin, Settings, SquareCheckBig, UserPlus, Users, Waypoints, X } from "lucide-react";
import { t } from "./i18n/runtime";
import { GroupInvitationDot, SPACES_PATH, SpaceMarkView, useActiveOwner, useFamilyInvites, useFamilyShown, useGroupBoosted,
  useOpenGroupRole, useOpenGroupWork, useSpaceLook, withInvitationCount } from "./FamilyContext";
import { isManager } from "./family";
import { useMediaQuery, wideLayoutQuery } from "./AppSidebar";
import { GroupInviteDialog } from "./GroupInvite";
import { NetworkBoostCard } from "./BoostPage";
import { BoostBadge, boostBadgeLabel } from "./BoostBadge";
import { useLightMode } from "./GroupUsage";
import { personalAgentName } from "./personal-agent";
import { Button, HStack, RewindMark, VStack } from "./ui";
import { useSwipeBackFromChat } from "./swipe-back-blur";
import { circleDestination, groupTabs, spaceSettingsRoute, type CircleTab } from "./wide-navigation";
import { HeaderSpeaking } from "./HeaderSpeaking";
import { ChatHeaderStatusText, useChatHeaderStatus } from "./ChatHeaderStatus";
import { useConversationPages } from "./SidebarConversations";
import { useMessageSyncState } from "./message-sync-view";
import { useMarks } from "./read-state";
import { countLabel, countMark } from "./read-state-logic";
import { useDesktopRewind } from "./DesktopRewind";
import { expiredCount, reconnectLabel, useConnectors } from "./connectors";
import { ImpoHomeAvatar } from "./SpacesPage";

function useHeading(working = false) {
  const { owner } = useActiveOwner();
  const look = useSpaceLook();
  const { locked } = useOpenGroupWork();
  const boosted = useGroupBoosted(owner);
  const { phase } = useMessageSyncState();
  const { conversations } = useConversationPages();
  const running = working || conversations.some(({ status }) => status === "queued" || status === "in_progress");
  const agent = personalAgentName();
  const name = owner && look.kind === "family" ? look.name || t("settings.group") : agent;
  const [status, variant] = phase === "offline" ? [t("circle.offline"), "warning"] as const
    : locked ? [t("settings.unavailable"), "neutral"] as const
    : running ? [t("circle.working"), "accent"] as const
    : phase === "opening" ? [t("circle.connecting"), "neutral"] as const
    : [t("circle.online"), "success"] as const;
  const picture = <ImpoHomeAvatar />;
  const dot = variant === "accent" ? <Spinner size="sm" aria-label={status} /> : <StatusDot label={status} variant={variant} />;
  return { owner, name, agent, status, picture, dot, boosted: owner ? boosted : undefined };
}

export function FloatingChatHeader({ working }: { working: boolean }) {
  const wide = useMediaQuery(wideLayoutQuery);
  const navigate = useNavigate();
  const { owner, name, status, picture, dot, boosted } = useHeading(working);
  const invites = useFamilyInvites(useFamilyShown()).data?.invites.length ?? 0;
  const mark = countMark(useMarks()?.otherSpaces ?? 0);
  const chat = useChatHeaderStatus();
  const light = useLightMode();
  const open = () => navigate(circleDestination(groupTabs(!!owner)[0]), { state: { circleFromChat: true } });
  const backToGroups = () => navigate(SPACES_PATH, { replace: true });
  const still = useMediaQuery("(prefers-reduced-motion: reduce)");
  useSwipeBackFromChat(!wide && !still, backToGroups);
  const boost = boosted === undefined ? t("boost.title") : boostBadgeLabel(boosted);
  const label = [name, owner ? boost : "", status, t("circle.settings")].filter(Boolean).join(", ");
  return <HStack as="header" className="circle-floating" vAlign="start" hAlign="between" gap={1} paddingBlock={2} paddingInline={3}>
    <HStack className="circle-side" gap={1}>
      {!wide && <HStack className="circle-back" vAlign="center">
        <Button label={withInvitationCount([t("wideNavigation.backToGroups"), countLabel(mark)].filter(Boolean).join(", "), invites)}
          variant="ghost" icon={<ChevronLeft />} isIconOnly onClick={backToGroups} data-testid="group.back" />
        <SpaceMarkView mark={mark} />
        {!!invites && <GroupInvitationDot />}
      </HStack>}
    </HStack>
    <VStack gap={1} hAlign="center" className="circle-identity">
      <Button label={label} aria-label={label} tooltip={t("circle.settings")} variant="ghost"
        className="circle-open" onClick={open} data-testid="group.header.details">
        <VStack as="span" gap={0} className="circle-stack" hAlign="center">
          <HStack as="span" className="circle-face" data-boosted={boosted || undefined}>
            {picture}
            <HStack as="span" className="circle-presence" hAlign="center" vAlign="center">{dot}</HStack>
          </HStack>
          <HStack as="span" className="circle-name" gap={1} hAlign="center" vAlign="center">
            <b>{name}</b>
            {owner ? <BoostBadge boosted={boosted ?? false} labeled text={boost} /> : <ChevronDown size={14} />}
          </HStack>
        </VStack>
      </Button>
      {chat ? <HStack className="circle-subtitle" gap={1}><ChatHeaderStatusText {...chat} /></HStack> :
        owner && light ? <small className="circle-subtitle" data-testid="group.header.light">{t("groupUsage.light")}</small> : null}
    </VStack>
    <HStack className="circle-side" hAlign="end" gap={1}>
      <HeaderSpeaking />
      {!owner && <Button label={t("circle.settings")} icon={<Settings />} variant="ghost" isIconOnly onClick={open} data-testid="group.header.settings" />}
    </HStack>
  </HStack>;
}

export function CircleDetailsHeader({ active, destination }: { active: CircleTab; destination: (path: string) => string }) {
  const navigate = useNavigate();
  const { state } = useLocation();
  const { owner, name, agent, picture, status, dot, boosted } = useHeading();
  const role = useOpenGroupRole();
  const [inviteFor, setInviteFor] = useState<string>();
  const invite = owner && isManager(role) && active !== "/members" ? { id: owner, name } : undefined;
  const mark = countMark(useMarks()?.mainChat ?? 0);
  const rewind = useDesktopRewind().state;
  const recording = rewind?.status === "recording" || rewind?.status === "ending";
  const expired = expiredCount(useConnectors().data);
  const tabs = {
    "/tasks": [t("circle.tasks"), <SquareCheckBig />],
    "/files": [t("circle.files"), <Folder />],
    "/members": [t("circle.members"), <Users />],
    "/location": [t("circle.location"), <MapPin />],
    "/rewind": [t("circle.rewind"), <RewindMark size={24} />],
    "/gadgets": [t("circle.gadgets"), <Waypoints />],
    "/agent": [t("circle.agent"), <ImpoHomeAvatar />],
    "/toymix": [t("circle.toymix"), <img src="/app/assets/toymix-mark.png" alt="" draggable={false} />],
  } as const;
  return <VStack as="header" className="circle-details" gap={2} hAlign="center" paddingInline={3} paddingBlock={2}>
    <HStack className="circle-detail-heading" gap={2} hAlign="between" vAlign="start">
      <HStack className="circle-side">
        <HStack className="circle-back">
          <Button label={[t("circle.back"), countLabel(mark)].filter(Boolean).join(", ")} variant="ghost" isIconOnly icon={<X />}
            onClick={() => state?.circleFromChat ? navigate(-1) : navigate("/", { replace: true })} data-testid="group.details.close" />
          <SpaceMarkView mark={mark} />
        </HStack>
      </HStack>
      <VStack className="circle-identity" hAlign="center" gap={1}>
        <HStack className="circle-detail-picture" data-boosted={boosted || undefined}>{picture}</HStack>
        <h1 title={name}>{name}</h1>
        <HStack gap={1} vAlign="center" hAlign="center">{dot}<small>{owner ? [agent, status].join(" · ") : status}</small></HStack>
      </VStack>
      <HStack className="circle-side" hAlign="end">
        {invite && <Button label={t("circle.invite")} icon={<UserPlus />} variant="ghost" isIconOnly
          onClick={() => setInviteFor(invite.id)} data-testid="group.details.invite" />}
        {!owner && active !== "/agent" && <Button label={t("spaceMore.agentSettings")} variant="ghost" icon={<Settings />} isIconOnly
          onClick={() => navigate(spaceSettingsRoute("agent"), { replace: true, state: { circleFromChat: state?.circleFromChat } })}
          data-testid="group.details.agent" />}
        {invite && invite.id === inviteFor && <GroupInviteDialog family={invite} close={() => setInviteFor(undefined)} />}
      </HStack>
    </HStack>
    {owner && <NetworkBoostCard key={owner} owner={owner} short={active !== "/members"} openDetails={() => navigate(spaceSettingsRoute("boost"))} />}
    <HStack as="nav" className="circle-tabs" aria-label={t("spacesPage.groupNavigation")} gap={0} padding={1}>
      {groupTabs(!!owner).map((tab) => {
        const [label, icon] = tabs[tab];
        const attention = tab === "/agent" && expired > 0;
        const live = tab === "/rewind" && recording;
        const accessible = attention ? reconnectLabel(label, expired) : live ? t("spacesPage.rewindRecording") : label;
        const target = destination(circleDestination(tab));
        return <Button key={tab} className="circle-tab" variant="ghost" label={accessible} tooltip={label} icon={icon} isIconOnly
          aria-current={tab === active ? "page" : undefined} data-attention={attention || live || undefined}
          onClick={() => { if (tab !== active) navigate(target, { replace: true, state: { circleFromChat: state?.circleFromChat } }); }}
          data-testid={"group-tab-" + tab.slice(1)} />;
      })}
    </HStack>
  </VStack>;
}
