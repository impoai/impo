import { ConversationCallButton } from "./ConversationCallButton";
import { conversationCallTarget } from "./conversation-call";

import { featureNames } from "./feature-names";
import { materialColors, interfaceFont } from "./palette";
import { usageAnalytics } from "./analytics";
import { useErrorReportingAccount } from "./error-reporting";
import { appScreen } from "./analytics-core.mjs";
import { DesktopSession, DesktopUpdateNavButton } from "./Desktop";
import { PerformanceOverlay } from "./PerformanceOverlay";
import { MobileDownloadDialog } from "./MobileDownloadDialog";
import { SidebarAccount } from "./SidebarAccount";
import { SharePage, sharedId as shareIdOf } from "./SharePage";
import { AppearanceProvider, useAppearance } from "./appearance";
import { ImpoMark } from "./ImpoMark";
import {
  Component,
  createContext,
  lazy,
  Suspense,
  useCallback,
  useEffect,
  useContext,
  useMemo,
  useRef,
  useState,
  type CSSProperties,
  type MouseEvent as ReactMouseEvent,
  type ReactNode,
} from "react";
import {
  AuthenticateWithRedirectCallback,
  ClerkProvider,
  SignIn,
  SignUp,
  useAuth,
  useClerk,
  useUser,
} from "@clerk/react";
import {
  QueryClient,
  QueryClientProvider,
  useQuery,
  useQueryClient,
} from "@tanstack/react-query";
import {
  BrowserRouter,
  Navigate,
  Route,
  NavLink,
  useLocation,
  useNavigate,
} from "react-router";
import { closeVoiceStandby } from "@nomoat/voice-input/react";
import { Theme } from "@astryxdesign/core/theme";
import { AppShell } from "@astryxdesign/core/AppShell";
import { SideNavItem } from "@astryxdesign/core/SideNav";
import {
  MessageCircle,
  Aperture,
  History,
  Waypoints,
  List,
  Clock3,
  Link,
  Globe,
  Menu,
  X,
  ChevronLeft,
  ChevronRight,
  House,
  ImageIcon,
  Users,
} from "lucide-react";
import { impoTheme } from "./generated/impo";
import { styles } from "./styles";
import { extensions } from "./extensions";
import {
  VStack,
  HStack,
  Button,
  Loading,
  ErrorNotice,
  Page,
  RewindMark,
} from "./ui";
import { ImpoClient, ApiError } from "./api/client";
import { clearAccountStorage } from "./api/outbox";
import {
  SessionContext,
  saveProfile,
  useProfile,
  useSession,
  type Session,
} from "./session";
import { SidebarConversations } from "./SidebarConversations";
import {
  MenuCount,
  SidebarControl,
  SidebarItem,
  SidebarTip,
  storeSidebarCollapsed,
  storedSidebarCollapsed,
  useMediaQuery,
  wideLayoutQuery,
} from "./AppSidebar";
import { PersonalAgentAvatar } from "./PersonalAgentAvatar";
import { personalAgentName } from "./personal-agent";
import { AccountRecovery, DeletionStatus } from "./AccountRecovery";
import { PersonalBrowserProvider, useBrowserLauncher } from "./PersonalBrowser";
import type { BrowserStatus } from "./api/browser";
import { DesktopRewindCache, DesktopRewindProvider, DesktopRewindWindow } from "./DesktopRewind";
import { useRegionSync } from "./language-region";
import {
  AccountUnreadProvider,
  SessionReadsProvider,
  useAccountUnreadStore,
  useAppBadge,
  useMarks,
  useOpenSpaceMarks,
} from "./read-state";
import { badgeText, titleWithUnread } from "./read-state-logic";
import { Badge } from "@astryxdesign/core/Badge";
import { Banner } from "@astryxdesign/core/Banner";
import { PhoneBindingDialog, phonePromptSkippedKey } from "./PhoneBinding";
import { PhoneSignIn } from "./PhoneSignIn";
import { productName, productNameLanguage } from "../../contracts/product-name";
import { SocialSignIn, ssoCallbackPath } from "./SocialSignIn";
import { AutoReadSwitch } from "./AutoReadSwitch";
import { AIConsentGate } from "./AIConsent";
import { needsLinksPrompt, ProfileLinksPrompt } from "./ProfileLinks";
import { AccountSync } from "./sync";
import { PresenceProvider } from "./presence";
import { revokePush } from "./push";
import { DesktopNotices, PushBridge } from "./SessionNotices";
import { FamilyJoinProvider, SignedInJoin, SignedOutJoin, useFamilyJoin } from "./FamilyJoin";
import {
  allow,
  autoEnterFamily,
  callAvailable,
  familyEnabled,
  familyText,
  hasPersonal,
  lostFamilyNotice,
  noRefusals,
  pageAvailable,
  refuse,
  sameOwner,
  spaceNavigation,
  type RefusedFamilies,
} from "./family";
import {
  ActiveOwnerProvider,
  FamilyMark,
  OwnerSwitch,
  useActiveFamilyName,
  useActiveOwner,
  useContexts,
  useFamily,
  useFamilyMembers,
  useFamilyShown,
  useOwnerSwitchShown,
  usePreloadedLooks,
  type ActiveOwner,
} from "./FamilyContext";
import { CommandPalette } from "./CommandPalette";
import {
  familyOnlyProfile,
  keepContexts,
  keepFamily,
  keepFlags,
  keepOwner,
  keepPersonal,
  launchOwner,
  readSpaces,
  stillListed,
  takenByProfile,
  writeSpaces,
  type KeptSpaces,
} from "./spaces";
import { FamilyLocationPage } from "./FamilyLocation";
import { FamilySharedPhotosPage } from "./FamilySharedPhotos";
import { RetainedTabRoutes, useRetainedTabDestination } from "./RetainedTabRoutes";
import { expiredCount, reconnectLabel, useConnectors } from "./connectors";
import { personalSessionToken } from "./clerk-session";
import { forgetSentFiles } from "./sent-files";
const Chat = lazy(() => import("./Chat"));
const Call = lazy(() => import("./Call"));
const Feed = lazy(() => import("./Feed"));
const Tasks = lazy(() => import("./Tasks"));
const Rewind = lazy(() => import("./Rewind"));
const Gadgets = lazy(() => import("./Gadgets"));
const Connections = lazy(() => import("./Connections"));
const Settings = lazy(() => import("./Settings"));
const DeleteAccount = lazy(() => import("./Settings").then((module) => ({ default: module.DeleteAccount })));
const MyPhotos = lazy(() => import("./MyPhotos"));
/**
 * A page of one kind of space (contracts/family-everyday.md, One app, one owner at a time): Rewind is Personal only and
 * Location the Family's only. Opened in the other kind (a link, a switch), it opens Main Chat instead.
 */
function SpacePage({ path, children }: { path: string; children: ReactNode }) {
  const inFamily = !!useActiveOwner().owner;
  return pageAvailable(path, inFamily) ? children : <Navigate to="/" replace />;
}
/** Photos: Photo Recap in Personal, the Family's shared photos in a Family. */
function PhotosPage() {
  return useActiveOwner().owner ? <FamilySharedPhotosPage /> : <MyPhotos />;
}
const primaryTabs = [
  { path: "/", element: <Chat key="chat" /> },
  { path: "/location", element: <SpacePage path="/location"><FamilyLocationPage /></SpacePage> },
  { path: "/feed", element: <Feed /> },
  { path: "/gadgets", element: <Gadgets /> },
  { path: "/rewind", element: <SpacePage path="/rewind"><Rewind /></SpacePage> },
];
type NavEntry = { to: string; label: string; icon: typeof MessageCircle };
const pages: Record<string, NavEntry> = {
  "/": { to: "/", label: "Main Chat", icon: MessageCircle },
  "/location": { to: "/location", label: "Home", icon: House },
  "/feed": { to: "/feed", label: featureNames.moments, icon: Aperture },
  "/gadgets": { to: "/gadgets", label: "Gadgets", icon: Waypoints },
  "/rewind": { to: "/rewind", label: "Rewind", icon: History },
  "/tasks": { to: "/tasks", label: "Conversations", icon: List },
  "/triggers": { to: "/triggers", label: "Triggers", icon: Clock3 },
  "/connections": { to: "/connections", label: "Connections", icon: Link },
  "/photos": { to: "/photos", label: featureNames.photoRecap, icon: ImageIcon },
};
/** The open space's sidebar: its pages, its group's title and its phone dock. */
function useSpaceNavigation() {
  const inFamily = !!useActiveOwner().owner;
  return useMemo(() => {
    const navigation = spaceNavigation(inFamily);
    const entry = (path: string) =>
      path === "/photos" ? { ...pages[path]!, label: navigation.photos } : pages[path]!;
    return {
      ...navigation,
      nav: navigation.main.map(entry),
      space: navigation.space.map(entry),
      dock: navigation.dock.map(entry),
    };
  }, [inFamily]);
}
const routeLabels = [
  ...Object.values(pages),
  { to: "/settings", label: "Settings" },
  ...extensions.pages,
];
class Boundary extends Component<{ children: ReactNode }, { error?: Error }> {
  state: { error?: Error } = {};
  static getDerivedStateFromError(error: Error) {
    return { error };
  }
  render() {
    return this.state.error ? (
      <VStack padding={8} gap={4}>
        <h1>Something went wrong.</h1>
        <p>Your account data is still safe. Reload to reconnect.</p>
        <Button label="Reload Impo" onClick={() => location.reload()} />
      </VStack>
    ) : (
      this.props.children
    );
  }
}
function Shell() {
  return (
    <SessionReadsProvider>
      <PresenceProvider>
        <PersonalBrowserProvider>
          <ShellFrame />
        </PersonalBrowserProvider>
      </PresenceProvider>
    </SessionReadsProvider>
  );
}
function BrowserNavItem({
  onOpen,
  collapsed,
}: {
  onOpen: () => void;
  /** Set in the desktop sidebar; absent in the phone menu. */
  collapsed?: boolean;
}) {
  const { api } = useSession();
  const launch = useBrowserLauncher();
  const status = useQuery({
    queryKey: ["/browser"],
    queryFn: ({ signal }) => api.get<BrowserStatus>("/browser", signal),
    staleTime: 300_000,
  });
  if (!status.data?.enabled || !launch) return null;
  if (collapsed !== undefined)
    return (
      <SidebarItem
        label="Browser"
        icon={<Globe strokeWidth={1.75} />}
        collapsed={collapsed}
        testId="sidebar-browser"
        onClick={() => {
          onOpen();
          launch();
        }}
      />
    );
  return (
    <SideNavItem
      label="Browser"
      icon={<Globe className="navigation-icon" strokeWidth={1.5} />}
      onClick={() => {
        onOpen();
        launch();
      }}
      data-testid="sidebar-browser"
    />
  );
}
function ShellFrame() {
  const profile = useProfile();
  const { fixture, api, firstName } = useSession();
  const navigation = useSpaceNavigation();
  const { nav, space } = navigation;
  const familyName = useActiveFamilyName();
  const switchShown = useOwnerSwitchShown();
  // Anyone can join a Family with a code; the row shows only while Family is not shown (iOS SettingsText.showsJoin).
  const join = useFamilyJoin();
  const offerJoin = !!profile.data && !familyEnabled(profile.data);
  usePreloadedLooks();
  const tabDestination = useRetainedTabDestination(primaryTabs, `${api.scope}:${fixture ? "fixture" : "live"}`);
  const [phoneApps, setPhoneApps] = useState(false);
  const location = useLocation();
  useEffect(() => {
    usageAnalytics.screen(
      fixture ? null : appScreen(location.pathname),
      window.impoDesktop ? "desktop" : "web",
    );
    return () =>
      usageAnalytics.screen(null, window.impoDesktop ? "desktop" : "web");
  }, [location.pathname, fixture]);
  const navigate = useNavigate();
  useEffect(
    () =>
      window.impoDesktop?.onOpenSettings?.(() => {
        // Settings that is already open keeps its panel and history.
        if (window.location.pathname !== "/app/settings") navigate("/settings");
      }),
    [navigate],
  );
  const [menu, setMenu] = useState(false);
  useEffect(() => {
    if (!menu) return;
    const closeMenu = (event: KeyboardEvent) => {
      if (event.key !== "Escape") return;
      setMenu(false);
      document.getElementById("mobile-menu-button")?.focus();
    };
    document.addEventListener("keydown", closeMenu);
    return () => document.removeEventListener("keydown", closeMenu);
  }, [menu]);
  useEffect(() => setMenu(false), [location.pathname]);
  // Rebyte's frame: 360px sidebar that folds to 54px icons (⌘B) from 960px, a drawer below.
  const wide = useMediaQuery(wideLayoutQuery);
  const phone = useMediaQuery("(max-width: 767px)");
  const [folded, setFolded] = useState(storedSidebarCollapsed);
  const [drawer, setDrawer] = useState(false);
  const collapsed = wide && folded;
  useEffect(() => setDrawer(false), [location.pathname, wide]);
  const toggleSidebar = () => {
    if (!wide) return setDrawer((open) => !open);
    setFolded((value) => {
      storeSidebarCollapsed(!value);
      return !value;
    });
  };
  useEffect(() => {
    const shortcut = (event: KeyboardEvent) => {
      if (event.key !== "b" || !(event.metaKey || event.ctrlKey)) return;
      if (matchMedia("(max-width: 767px)").matches) return;
      event.preventDefault();
      toggleSidebar();
    };
    document.addEventListener("keydown", shortcut);
    return () => document.removeEventListener("keydown", shortcut);
  });
  useEffect(() => {
    if (!drawer) return;
    const close = (event: KeyboardEvent) => {
      if (event.key === "Escape") setDrawer(false);
    };
    document.addEventListener("keydown", close);
    return () => document.removeEventListener("keydown", close);
  }, [drawer]);
  useEffect(() => {
    void api.mutate("/today/client", { version: 3 }).catch(() => {});
  }, [api]);
  // contracts/read-state.md, Unread marks: Main Chat shows its unread count, Today only a dot (never a number). Just
  // after a switch both come from what the account kept, so they never blank.
  const marks = useOpenSpaceMarks();
  // Connections that need reconnecting are urgent: their count marks the Connections row
  // (contracts/client-protocol.md, Needs attention). The server counts them.
  const connectionsExpired = expiredCount(useConnectors().data);
  const counts = useMarks();
  const appBadge = useAppBadge();
  const activeOwner = useActiveOwner().owner;
  useEffect(() => {
    document.title = titleWithUnread(
      `${routeLabels.find((n) => (n.to === "/" ? location.pathname === "/" : location.pathname.startsWith(n.to)))?.label || productName()} · ${productName()}`,
      appBadge,
    );
  }, [location.pathname, appBadge]);
  useEffect(() => {
    if (appBadge !== undefined)
      void window.impoDesktop?.setBadge?.(appBadge).catch(() => {});
  }, [appBadge]);
  const entryState = (to: string) => {
    const selected =
      to === "/"
        ? location.pathname === "/"
        : location.pathname.startsWith(to) &&
          !(to === "/tasks" && location.pathname !== "/tasks");
    const behind =
      to === "/" && marks.mainChat?.kind === "count"
        ? marks.mainChat.count
        : to === "/gadgets"
          ? counts?.gadgets
          : to === "/tasks"
            ? counts?.conversations
            : undefined;
    const waiting = !selected && behind ? behind : undefined;
    const count = waiting === undefined ? undefined : badgeText(waiting);
    const unread = !selected && to === "/feed" && marks.todayNew;
    const attention = to === "/connections" ? connectionsExpired : 0;
    return { selected, unread, count, waiting, attention };
  };
  const unreadLabel = (label: string, unread: unknown, count?: string, attention = 0, waiting?: number) =>
    count
      ? `${label}, ${waiting} unread messages`
      : unread
        ? `${label}, New posts`
        : attention
          ? reconnectLabel(label, attention)
          : undefined;
  const unreadEnd = (label: string, count: string | undefined, unread: unknown, attention: number) =>
    count ? (
      <span className="unread-count" aria-hidden="true" data-testid={`unread-${label}`}>
        {count}
      </span>
    ) : unread ? (
      <span className="unread-dot" aria-hidden="true" data-testid={`unread-${label}`} />
    ) : attention ? (
      attentionBadge(label, attention)
    ) : undefined;
  const attentionBadge = (label: string, attention: number) => (
    <Badge variant="error" label={badgeText(attention)} aria-hidden data-testid={`attention-${label}`} />
  );
  const followLink = (to: string) => (event: ReactMouseEvent<Element>) => {
    if (
      event.button !== 0 ||
      event.metaKey ||
      event.ctrlKey ||
      event.shiftKey ||
      event.altKey
    )
      return;
    event.preventDefault();
    navigate(tabDestination(to));
  };
  /** The desktop sidebar's row (Rebyte's compact style). */
  const sideItem = ({ to, label, icon: Icon }: (typeof nav)[number]) => {
    const { selected, unread, count, waiting, attention } = entryState(to);
    return (
      <SidebarItem
        key={to}
        href={`/app${to}`}
        label={label}
        ariaLabel={unreadLabel(label, unread, count, attention, waiting)}
        icon={<Icon strokeWidth={1.75} />}
        selected={selected}
        collapsed={collapsed}
        dot={!!unread}
        count={count ?? (attention ? badgeText(attention) : undefined)}
        endContent={unreadEnd(label, count, unread, attention)}
        onClick={followLink(to)}
      />
    );
  };
  /** The phone menu's row. */
  const item = ({ to, label, icon: Icon }: (typeof nav)[number]) => {
    const { selected, unread, count, waiting, attention } = entryState(to);
    return (
      <SideNavItem
        key={to}
        href={`/app${to}`}
        label={label}
        aria-label={unreadLabel(label, unread, count, attention, waiting)}
        icon={<Icon className="navigation-icon" strokeWidth={1.5} />}
        isSelected={selected}
        endContent={unreadEnd(label, count, unread, attention)}
        onClick={followLink(to)}
      />
    );
  };
  const owner = profile.data?.displayName?.trim();
  const account = (collapsed: boolean) => (
    <SidebarAccount
      name={owner || firstName}
      collapsed={collapsed}
      settingsOpen={location.pathname.startsWith("/settings")}
      openPhoneApps={() => setPhoneApps(true)}
      openSettings={() => navigate("/settings")}
    />
  );
  const joinLabel = "Join a group";
  const links = (
    <>
      <VStack gap={1} className="nav-group">
        {nav.map((entry) => [
          item(entry),
          entry.to === "/feed" && (
            <BrowserNavItem key="browser" onOpen={() => setMenu(false)} />
          ),
        ])}
      </VStack>
      <VStack gap={1} className="nav-group">
        <p className="eyebrow nav-eyebrow">{navigation.group}</p>
        {[pages["/tasks"]!, ...space].map(item)}
        {offerJoin && (
          <SideNavItem
            label={joinLabel}
            icon={<Users className="navigation-icon" strokeWidth={1.5} />}
            onClick={() => join.start()}
            data-testid="sidebar-join"
          />
        )}
      </VStack>
    </>
  );
  const bottom = (
    <VStack className="sidebar-bottom" gap={3}>
      <DesktopUpdateNavButton />
      {navigation.rewind && (
        <Button
          label="Start Rewind"
          variant="glass"
          icon={<RewindMark />}
          onClick={() => navigate("/rewind")}
        />
      )}
      {account(false)}
    </VStack>
  );
  // The sidebar's header is the space switch, the same as Main Chat's (contracts/family-everyday.md, One app, one
  // owner at a time), so every page can switch; a choice closes the drawer, as a conversation does. Without the
  // switch, a Family still says whose it is.
  const heading = switchShown ? (
    <OwnerSwitch align="start" collapsed={collapsed} onChosen={() => setDrawer(false)} />
  ) : api.owner ? (
    <a className="brand family-heading" href="/app/" aria-label={collapsed ? familyName ?? familyText.family : undefined}>
      <span className="brand-mark family-heading-mark">
        <FamilyMark size={18} />
      </span>
      {!collapsed && <span className="family-heading-name">{familyName ?? ""}</span>}
    </a>
  ) : (
    <a className="brand" href="/app/" aria-label={collapsed ? productName() : undefined}>
      <BrandMark />
      {!collapsed && productName()}
    </a>
  );
  const foldedCount = collapsed ? (counts?.conversations ?? 0) + (counts?.otherSpaces ?? 0) : 0;
  const elsewhere = switchShown && counts?.otherSpaces ? counts.otherSpaces : 0;
  const sidebarCount = !wide && !drawer ? counts?.sidebar ?? 0 : 0;
  const menuCount = phone ? (menu ? 0 : counts?.sidebar ?? 0) : sidebarCount;
  const withCount = (label: string, count: number) =>
    count > 0 ? `${label}, ${count} unread messages` : label;
  const sidebar = (
    <>
      <div className="sidebar-heading" data-collapsed={collapsed || undefined} data-switch={switchShown || undefined}>
        {heading}
        <span className="sidebar-heading-end">
          {!collapsed && elsewhere > 0 && (
            <OwnerSwitch align="start" otherSpaces={elsewhere} onChosen={() => setDrawer(false)} />
          )}
          <span className="button-mark">
            <button
              type="button"
              className="sidebar-collapse"
              aria-label={
                !wide ? "Close sidebar" : collapsed ? withCount("Expand sidebar", foldedCount) : "Collapse sidebar"
              }
              title={!wide ? "Close sidebar" : collapsed ? "Expand sidebar (⌘B)" : "Collapse sidebar (⌘B)"}
              onClick={toggleSidebar}
            >
              {collapsed ? <ChevronRight /> : <ChevronLeft />}
            </button>
            {foldedCount > 0 && (
              <span className="sidebar-item-count" aria-hidden data-testid="expand-sidebar-count">
                {badgeText(foldedCount)}
              </span>
            )}
          </span>
        </span>
      </div>
      <div className="sidebar-nav">
        <div className="sidebar-group">
          {nav.map((entry) => [
            sideItem(entry),
            entry.to === "/feed" && (
              <BrowserNavItem key="browser" collapsed={collapsed} onOpen={() => setDrawer(false)} />
            ),
          ])}
        </div>
        <div className="sidebar-group">
          {collapsed ? (
            <hr className="sidebar-divider" />
          ) : (
            <p className="sidebar-group-title">{navigation.group}</p>
          )}
          {space.map(sideItem)}
          {offerJoin && (
            <SidebarItem
              label={joinLabel}
              icon={<Users strokeWidth={1.75} />}
              collapsed={collapsed}
              testId="sidebar-join"
              onClick={() => join.start()}
            />
          )}
        </div>
      </div>
      {collapsed ? <div className="sidebar-spacer" /> : <SidebarConversations />}
      <div className="sidebar-bottom" data-collapsed={collapsed || undefined}>
        <DesktopUpdateNavButton iconOnly={collapsed} />
        {/* Rewind records only in Personal: a Family has no record button. */}
        {collapsed ? (
          <>
            {navigation.rewind && (
              <SidebarTip collapsed label="Start Rewind">
                <Button
                  label="Start Rewind"
                  isIconOnly
                  variant="ghost"
                  className="sidebar-icon-button"
                  icon={<RewindMark size={22} />}
                  onClick={() => navigate("/rewind")}
                />
              </SidebarTip>
            )}
            {account(true)}
          </>
        ) : (
          <>
            {navigation.rewind && (
              <Button
                label="Start Rewind"
                variant="glass"
                icon={<RewindMark />}
                onClick={() => navigate("/rewind")}
              />
            )}
            {account(false)}
          </>
        )}
      </div>
    </>
  );
  return (
    <MenuCount.Provider value={phone ? counts?.conversations ?? 0 : sidebarCount}>
    <SidebarControl.Provider
      value={
        phone
          ? null
          : {
              label: wide
                ? collapsed
                  ? "Expand sidebar"
                  : "Collapse sidebar"
                : "Open sidebar",
              toggle: toggleSidebar,
            }
      }
    >
      {drawer && (
        <div
          className="sidebar-backdrop"
          aria-hidden
          onClick={() => setDrawer(false)}
        />
      )}
      <AppShell
        className="impo-shell"
        data-sidebar={collapsed ? "collapsed" : "expanded"}
        data-drawer={drawer ? "open" : "closed"}
        style={
          {
            "--impo-sidebar-width": collapsed ? "54px" : "360px",
          } as CSSProperties
        }
        height="fill"
        variant="section"
        mobileNav={false}
        contentPadding={0}
        sideNav={
          <nav
            aria-label="Main navigation"
            className="sidebar"
            data-collapsed={collapsed || undefined}
          >
            {sidebar}
          </nav>
        }
      >
        {fixture && (
          <p className="fixture-banner">
            Local preview · synthetic account data
          </p>
        )}
        <HStack
          className="mobile-header"
          padding={3}
          paddingInline={4}
          hAlign="between"
          vAlign="center"
        >
          {/* The phone has no sidebar: its More menu opens under this header, whose leading side is the switch on
              every page (Main Chat's centre on Main Chat), as the sidebar's header is on a wider window. */}
          {location.pathname === "/" && switchShown ? (
            <OwnerSwitch onChosen={() => setMenu(false)} />
          ) : switchShown ? (
            <OwnerSwitch align="start" onChosen={() => setMenu(false)} />
          ) : location.pathname === "/" ? (
            <HStack gap={2} vAlign="center">
              <NavLink className="mobile-agent-name" to="/settings#agent">
                <PersonalAgentAvatar profile={profile.data} />
                <b>{personalAgentName()}</b>
              </NavLink>
            </HStack>
          ) : api.owner ? (
            <HStack gap={2} vAlign="center" className="family-heading">
              <FamilyMark size={18} />
              <b className="family-heading-name">{familyName ?? ""}</b>
            </HStack>
          ) : (
            <HStack gap={2} vAlign="center">
              <a className="brand" href="/app/">
                <BrandMark />
                Impo
              </a>
            </HStack>
          )}
          <HStack gap={1} vAlign="center" className="mobile-header-trailing">
            {/* Main Chat's Auto read switch sits just before the menu, which keeps the corner. */}
            {location.pathname === "/" && <AutoReadSwitch />}
            {location.pathname === "/" && <ConversationCallButton target={conversationCallTarget({ mainChat: true, name: personalAgentName(), family: !callAvailable(activeOwner) })} />}
            <span className="button-mark">
              <Button
                label={menu ? "Close navigation" : withCount("More navigation", menuCount)}
                id="mobile-menu-button"
                isIconOnly
                icon={menu ? <X /> : <Menu />}
                variant="ghost"
                aria-expanded={menu}
                aria-controls="mobile-navigation-menu"
                onClick={() => setMenu(!menu)}
              />
              {menuCount > 0 && (
                <span className="sidebar-item-count" aria-hidden data-testid="more-navigation-count">
                  {badgeText(menuCount)}
                </span>
              )}
            </span>
          </HStack>
        </HStack>
        {menu && (
          <VStack
            as="nav"
            aria-label="More navigation"
            id="mobile-navigation-menu"
            className="mobile-menu"
            padding={4}
            gap={5}
          >
            {elsewhere > 0 && (
              <OwnerSwitch align="start" otherSpaces={elsewhere} onChosen={() => setMenu(false)} />
            )}
            {links}
            {bottom}
          </VStack>
        )}
        <FamilyNotice />
        <DesktopNotices />
        <PushBridge />
        <CommandPalette />
        {phoneApps && <MobileDownloadDialog onClose={() => setPhoneApps(false)} />}
        <Suspense fallback={<Loading />}>
          <RetainedTabRoutes key={`${api.scope}:${fixture ? "fixture" : "live"}`} tabs={primaryTabs}>
            <Route
              path="/call"
              element={callAvailable(activeOwner) ? <Call /> : <Navigate to="/" replace />}
            />
            <Route path="/tasks" element={<Tasks key="conversations" />} />
            <Route
              path="/triggers"
              element={<Tasks key="triggers" triggers />}
            />
            <Route path="/gadgets/:pairingId" element={<Gadgets />} />
            <Route
              path="/tasks/new"
              element={<Chat key={`new-task:${location.search}`} newTask />}
            />
            <Route
              path="/tasks/:taskId"
              element={<Chat key={location.pathname} />}
            />
            {extensions.pages.map(({ to, component: ExtensionPage }) => (
              <Route key={to} path={to} element={<ExtensionPage />} />
            ))}
            <Route path="/connections" element={<Connections />} />
            <Route path="/photos" element={<PhotosPage />} />
            <Route path="/settings" element={<Settings />} />
            <Route
              path="*"
              element={
                <Page title="This page isn’t available.">
                  <Button label="Go to Main Chat" href="/app/" />
                </Page>
              }
            />
          </RetainedTabRoutes>
        </Suspense>
      </AppShell>
      <VStack className="mobile-dock-backdrop" aria-hidden />
      <HStack
        as="nav"
        aria-label="Mobile navigation"
        className="mobile-dock"
        hAlign="around"
      >
        {navigation.dock.map(({ to, label, icon: Icon }) => {
          const { unread, count, waiting, attention } = entryState(to);
          return (
          <NavLink
            key={to}
            to={to}
            end={to === "/"}
            aria-label={unreadLabel(label, unread, count, attention, waiting) ?? label}
            title={label}
            className={({ isActive }) => (isActive ? "active" : "")}
          >
            <span className="dock-mark">
              <Icon />
              {count ? (
                <span className="sidebar-item-count" aria-hidden data-testid={`dock-count-${label}`}>{count}</span>
              ) : unread ? (
                <span className="sidebar-item-dot" aria-hidden data-testid={`dock-dot-${label}`} />
              ) : null}
            </span>
            <small>{label}</small>
          </NavLink>
          );
        })}
      </HStack>
    </SidebarControl.Provider>
    </MenuCount.Provider>
  );
}
/** Once, after the open Family went: in the app, or on setup for someone who had only that Family. */
function FamilyNotice() {
  const { notice, dismissNotice } = useActiveOwner();
  if (!notice) return null;
  return (
    <Banner
      status="warning"
      title={notice}
      collapsible={false}
      isDismissable
      onDismiss={dismissNotice}
      className="family-notice"
      data-testid="family-notice"
    />
  );
}
/** The original full-colour mark on its paper tile, never tinted by the interface. */
function BrandMark() {
  return (
    <span className="brand-mark">
      <ImpoMark />
    </span>
  );
}
function ProfileGate() {
  const profile = useProfile();
  useRegionSync(profile);
  useErrorReportingAccount(profile.data?.accountId);
  const { signOut, firstName } = useSession();
  const holdPrompts = useContext(PromptsHeld);
  const { owner, spaces, settingUp, switchTo } = useActiveOwner();
  // Profile links are Personal only (contracts/family.md, Profile).
  const inFamily = !!owner;
  // The join asks for the AI choice itself (contracts/family-everyday.md, Invite codes).
  const joining = useFamilyJoin().state.open;
  // Someone who joined with a code and never set up their own Impo has only the Family.
  const familyOnly = profile.data ? familyOnlyProfile(profile.data) : spaces.familyOnly;
  const holdPhonePrompt = useContext(HoldPhonePrompt);
  const holdForFirstChat = useRef(false);
  useEffect(() => {
    if (profile.data?.onboarded === false) holdForFirstChat.current = true;
    holdPhonePrompt(!profile.data || joining || familyOnly || holdForFirstChat.current);
  }, [holdPhonePrompt, joining, familyOnly, profile.data]);
  // Someone with only a Family is always in it, also when the space kept on this device was Personal.
  const enteringFamily = familyOnly && !inFamily && !settingUp;
  const contexts = useContexts(enteringFamily);
  const familyRead = useFamily(enteringFamily);
  const refused = useContext(Refusals);
  const listed = contexts.data?.contexts;
  const onlyFamily = autoEnterFamily(listed, familyRead.data?.family, refused);
  // Every Family there refused them this launch: setup with the notice, not a loop of switches.
  const stayOut = !onlyFamily && !!autoEnterFamily(listed, familyRead.data?.family, noRefusals);
  useEffect(() => {
    if (enteringFamily && onlyFamily) switchTo(onlyFamily);
  }, [enteringFamily, onlyFamily, switchTo]);
  // A cold start opens the last space with its kept look before any network answer (contracts/family-everyday.md,
  // The switch's look); this launch's profile can then only take it away.
  if (profile.isPending)
    return spaces.ready ? (
      <>
        <SpaceKeeper />
        <Shell />
      </>
    ) : (
      <AppOpening label="Opening your space…" />
    );
  if (profile.error)
    return (
      <VStack padding={8}>
        <ErrorNotice
          error={profile.error}
          retry={() => void profile.refetch()}
        />
        <Button label="Sign out" onClick={() => void signOut()} />
      </VStack>
    );
  if (enteringFamily && !stayOut) {
    const failed = contexts.error && familyRead.error;
    const none = contexts.isSuccess && familyRead.isSuccess;
    // With no Family either, they set up their own Impo below.
    if (!none || onlyFamily)
      return (
        <>
          <SpaceKeeper ready={false} />
          <VStack className="onboarding" hAlign="center" vAlign="center" gap={3}>
            {failed ? (
              <>
                <ErrorNotice error={contexts.error} />
                <Button
                  label="Try again"
                  variant="ghost"
                  onClick={() => {
                    void contexts.refetch();
                    void familyRead.refetch();
                  }}
                />
              </>
            ) : (
              <Loading label="Opening your group…" />
            )}
          </VStack>
          <SignedInJoin />
        </>
      );
  }
  // No AI work before the account agrees, new accounts included; a missing field (older server) is not a refusal.
  if (profile.data.aiConsent === false && !joining)
    return (
      <>
        <SpaceKeeper ready={false} />
        <AIConsentGate
          deleteAccount={(close) => (
            <Suspense fallback={<Loading />}>
              <DeleteAccount close={close} />
            </Suspense>
          )}
        />
      </>
    );
  if (!profile.data.onboarded && !inFamily) {
    return (
      <>
        <SpaceKeeper ready={false} />
        <SignedInJoin />
        <FamilyNotice />
        {joining ? <AppOpening label="Opening your group…" /> : <CompletePersonalSetup />}
      </>
    );
  }
  return (
    <>
      <SpaceKeeper />
      <Shell />
      {!holdPrompts && !inFamily && profile.data.onboarded && needsLinksPrompt(profile.data) && (
        <ProfileLinksPrompt profile={profile.data} suggestedName={firstName} />
      )}
      <SignedInJoin />
    </>
  );
}
function CompletePersonalSetup() {
  const { api } = useSession();
  const cache = useQueryClient();
  const { setSettingUp } = useActiveOwner();
  const [error, setError] = useState<unknown>();
  const [attempt, setAttempt] = useState(0);
  const started = useRef(-1);
  useEffect(() => {
    if (started.current === attempt) return;
    started.current = attempt;
    void saveProfile(api, cache, { onboarded: true, linksPrompted: true }).then((profile) => {
      if (api.controller.signal.aborted) return;
      if (!profile.onboarded) throw new Error("Couldn't open your chat.");
      setSettingUp(false);
    }).catch((cause: unknown) => {
      if (!api.controller.signal.aborted) setError(cause);
    });
  }, [api, cache, attempt, setSettingUp]);

  return error ? (
    <VStack className="onboarding" hAlign="center" vAlign="center" gap={3}>
      <ErrorNotice error={error} retry={() => { setError(undefined); setAttempt(attempt + 1); }} />
    </VStack>
  ) : <AppOpening label="Opening your chat…" />;
}
/**
 * Keeps this device's look of each space up to date and lets this launch's reads take away what they no longer list
 * (contracts/family-everyday.md, The switch's look). `ready` says whether the app itself shows, so a cold start knows
 * whether to open it before the profile answers.
 */
function SpaceKeeper({ ready = true }: { ready?: boolean }) {
  const profile = useProfile();
  const { owner, spaces, keep, switchTo, showNotice } = useActiveOwner();
  const shown = useFamilyShown();
  const contexts = useContexts(shown);
  const read = useFamily(shown && !!owner);
  const members = useFamilyMembers(shown && !!owner);
  const switchShown = useOwnerSwitchShown();
  // Read when the Family goes, so the effects below do not run again for every profile or kept-state change.
  const personal = useRef(true);
  personal.current = hasPersonal(profile.data, spaces.familyOnly);
  const fallBack = useCallback(() => {
    switchTo(undefined);
    showNotice(lostFamilyNotice("unavailable", personal.current));
  }, [switchTo, showNotice]);
  useEffect(() => {
    if (!profile.data) return;
    const data = profile.data;
    keep((spaces) => {
      let next = takenByProfile(spaces, data);
      if (!owner) next = keepPersonal(next, data);
      return keepFlags(next, { familyOnly: familyOnlyProfile(data), ready, switch: switchShown });
    });
    // The gate closed: the open Family goes, with the notice.
    if (owner && !familyEnabled(data)) fallBack();
  }, [profile.data, owner, ready, switchShown, keep, fallBack]);
  useEffect(() => {
    const listed = contexts.data?.contexts;
    if (!listed) return;
    keep((spaces) => keepContexts(spaces, listed));
    if (!stillListed(owner, listed)) fallBack();
  }, [contexts.data, owner, keep, fallBack]);
  useEffect(() => {
    const family = read.data?.family;
    if (owner && family && sameOwner(family.id, owner)) keep((spaces) => keepFamily(spaces, owner, { name: family.name }));
  }, [read.data, owner, keep]);
  useEffect(() => {
    const list = members.data?.members;
    if (owner && list) keep((spaces) => keepFamily(spaces, owner, { members: list }));
  }, [members.data, owner, keep]);
  return null;
}
/** True while the add-phone prompt is open, so the links prompt waits for it. */
const PromptsHeld = createContext(false);
/** The Families that refused this person during this launch; the Family-only auto-enter skips them (family.ts). */
const Refusals = createContext<RefusedFamilies>(noRefusals);
/** A join, or someone with only a Family, sees no add-phone prompt while it runs. */
const HoldPhonePrompt = createContext<(hold: boolean) => void>(() => {});
/**
 * The signed-in account and its open space (contracts/family.md, Active context). The Desktop connection belongs to
 * the person; everything below `OwnedAccount` belongs to one owner and is mounted again, with its own client and
 * caches, on every switch. A cold start opens the space kept on this device at once (spaces.ts); this launch's reads
 * can only take it away.
 */
function Account({ session }: { session: Session }) {
  const [spaces, setSpaces] = useState<KeptSpaces>(() => readSpaces(session.account, browserStorage()));
  const [owner, setOwner] = useState<string | undefined>(() => launchOwner(spaces));
  const [desktopReady, setDesktopReady] = useState(false);
  const [notice, setNotice] = useState<string>();
  const [settingUp, setSettingUp] = useState(false);
  // Above the owner's caches, so it outlives the switch back to Personal; a new launch or a sign-out (a new Account)
  // forgets it (contracts/family.md, Active context).
  const [refused, setRefused] = useState<RefusedFamilies>(noRefusals);
  // Every space's unread and the app badge (contracts/read-state.md, Spaces): above the owner's caches, so a
  // switch keeps the last list until the new space's read answers.
  const unread = useAccountUnreadStore();
  useEffect(() => writeSpaces(session.account, spaces, browserStorage()), [session.account, spaces]);
  const keep = useCallback((change: (spaces: KeptSpaces) => KeptSpaces) => setSpaces(change), []);
  const switchTo = useCallback((next: string | undefined) => {
    setNotice(undefined);
    setOwner((current) => (sameOwner(current, next) ? current : next));
    setSpaces((current) => keepOwner(current, next));
    // Every switch into a Family is an explicit way in (the auto-enter never picks a refused one): it may try again.
    if (next) setRefused((current) => allow(current, next));
    // Opening a Family ends the setup the switch started; finishing it stays in Personal.
    if (next) setSettingUp(false);
  }, []);
  const showNotice = useCallback((text: string) => setNotice(text), []);
  const setUp = useCallback((on: boolean) => setSettingUp(on), []);
  const active = useMemo<ActiveOwner>(
    () => ({
      owner,
      switchTo,
      notice,
      showNotice,
      dismissNotice: () => setNotice(undefined),
      spaces,
      keep,
      settingUp,
      setSettingUp: setUp,
    }),
    [owner, switchTo, notice, showNotice, spaces, keep, settingUp, setUp],
  );
  const ownedSession = useMemo<Session>(
    () => ({ ...session, api: session.api.forOwner(owner) }),
    [session, owner],
  );
  // A refused request has no profile here: the kept state says whether the person had only a Family.
  const unavailable = () => {
    if (owner) setRefused((current) => refuse(current, owner));
    switchTo(undefined);
    setNotice(lostFamilyNotice("unavailable", hasPersonal(undefined, spaces.familyOnly)));
  };
  const fallBack = useRef(unavailable);
  fallBack.current = unavailable;
  useEffect(() => {
    if (owner) ownedSession.api.onOwnerUnavailable = () => fallBack.current();
  }, [ownedSession, owner]);
  return (
    <>
      <SessionContext.Provider value={session}>
        <DesktopSession onReady={setDesktopReady} />
      </SessionContext.Provider>
      <ActiveOwnerProvider value={active}>
        <AccountUnreadProvider value={unread}>
          <Refusals.Provider value={refused}>
            <DesktopRewindProvider ready={desktopReady}>
              <OwnedAccount key={owner ?? "personal"} session={ownedSession} />
              <DesktopRewindWindow />
            </DesktopRewindProvider>
          </Refusals.Provider>
        </AccountUnreadProvider>
      </ActiveOwnerProvider>
    </>
  );
}
function browserStorage() {
  try {
    return window.localStorage;
  } catch {
    return undefined;
  }
}
function OwnedAccount({ session }: { session: Session }) {
  const [cache] = useState(
    () =>
      new QueryClient({
        defaultOptions: {
          queries: {
            // The change stream (contracts/sync.md) invalidates what changed and realigns after a
            // reconnect, so focus and network events never refetch; a read older than five minutes
            // is still re-read when a screen shows it, in case the stream was down.
            staleTime: 300_000,
            retry: (count, error) =>
              count < 2 && (!(error instanceof ApiError) || error.retryable),
            refetchOnWindowFocus: false,
            refetchOnReconnect: false,
          },
          mutations: { retry: false },
        },
      }),
  );
  // Another device withdrew AI consent: the profile read shows the disclosure (contracts/client-protocol.md).
  useEffect(() => {
    session.api.onAiConsentRequired = () => void cache.invalidateQueries({ queryKey: ["/profile"] });
  }, [session, cache]);
  useEffect(
    () => () => {
      session.api.close();
      void cache.cancelQueries();
      cache.clear();
      forgetSentFiles();
    },
    [session, cache],
  );
  return (
    <SessionContext.Provider value={session}>
      <QueryClientProvider client={cache}>
        {!session.api.owner && window.impoDesktop && <DesktopRewindCache />}
        <AccountSync>
          <AccountRecovery>
            <ProfileGate />
          </AccountRecovery>
        </AccountSync>
      </QueryClientProvider>
    </SessionContext.Provider>
  );
}
function SignedInAccount() {
  const { getToken, userId, sessionId } = useAuth();
  const { user } = useUser();
  const clerk = useClerk();
  const token = useRef(getToken);
  token.current = getToken;
  // Only a verified number counts, as on iOS and Android.
  const verifiedPhones = user?.phoneNumbers.filter(
    (entry) => entry.verification.status === "verified",
  );
  const phone =
    verifiedPhones?.find((entry) => entry.id === user?.primaryPhoneNumberId)
      ?.phoneNumber ||
    verifiedPhones?.[0]?.phoneNumber ||
    "";
  const [binding, setBinding] = useState<"prompt" | "settings">();
  const [phonePromptHeld, setPhonePromptHeld] = useState(true);
  const join = useFamilyJoin();
  const shownBinding = binding === "prompt" && (phonePromptHeld || join.state.open) ? undefined : binding;
  const prompted = useRef(false);
  useEffect(() => {
    if (!user || prompted.current) return;
    prompted.current = true;
    if (!phone && !user.unsafeMetadata[phonePromptSkippedKey])
      setBinding("prompt");
  }, [user, phone]);
  const session = useMemo<Session>(() => {
    const api = new ImpoClient(
      userId!,
      personalSessionToken(clerk, (options) => token.current(options)),
    );
    return {
      api,
      account: userId!,
      email: user?.primaryEmailAddress?.emailAddress || phone,
      phone,
      firstName: user?.firstName?.trim() || "",
      addPhone: () => setBinding("settings"),
      fixture: false,
      manageAccount: () => clerk.openUserProfile(),
      signOut: async () => {
        await window.impoDesktop?.disconnect(userId!);
        await revokePush(api);
        api.close();
        closeVoiceStandby();
        clearAccountStorage(userId!, localStorage);
        await clerk.signOut({ redirectUrl: "/app/" });
      },
    };
  }, [
    userId,
    sessionId,
    user?.primaryEmailAddress?.emailAddress,
    phone,
    user?.firstName,
  ]);
  return (
    <>
      <PromptsHeld.Provider value={!!shownBinding}>
        <HoldPhonePrompt.Provider value={setPhonePromptHeld}>
          <Account key={`${userId}:${sessionId}`} session={session} />
        </HoldPhonePrompt.Provider>
      </PromptsHeld.Provider>
      {shownBinding && (
        <PhoneBindingDialog
          prompt={shownBinding === "prompt"}
          onClose={() => setBinding(undefined)}
        />
      )}
    </>
  );
}
/** Study launch cover: warm paper, frosted water, the original mark, wordmark and slogan. */
function LaunchCover() {
  const name = productName();
  return (
    <VStack as="section" className="launch-cover" aria-label={name}>
      <img
        className="launch-water"
        src="/app/assets/frosted-water.svg"
        alt=""
        aria-hidden="true"
      />
      <span className="launch-haze" aria-hidden="true" />
      <a className="launch-identity" href="/">
        <span className="launch-mark">
          <ImpoMark />
        </span>
        <span className="launch-wordmark" lang={productNameLanguage(name)}>{name}</span>
      </a>
      <VStack className="launch-slogan" gap={3}>
        <p>agent around you</p>
        <span className="launch-rule" aria-hidden="true" />
      </VStack>
    </VStack>
  );
}
/** Study welcome column: a centred 430px column with the paper mark tile and a display title. */
function WelcomeMark() {
  return (
    <span className="welcome-mark" aria-hidden="true">
      <ImpoMark />
    </span>
  );
}
/** `fixtureSignIn`: the local fixture's stand-in for Clerk's sign-in methods (development only). */
function Login({ fixtureSignIn }: { fixtureSignIn?: () => void }) {
  const path = useLocation().pathname;
  const navigate = useNavigate();
  const [email, setEmail] = useState(false);
  const signingUp = path.startsWith("/sign-up");
  const join = useFamilyJoin();
  // The join dialog runs Clerk's bot check in its own #clerk-captcha. The sign-in methods behind it (the phone
  // step and Clerk's email forms) bring another one, which Clerk would take first: behind the modal dialog,
  // where nobody can see or answer it. So they aren't there while the dialog is.
  const joinShown = join.state.open && !join.state.waitingForSignIn;
  return (
    <HStack className="login-page" gap={0}>
      <LaunchCover />
      <VStack className="login-form" vAlign="center">
        <VStack className="welcome" gap={6}>
          <WelcomeMark />
          <h1>Let's begin</h1>
          <DeletionStatus />
          {join.state.waitingForSignIn && join.state.invite && (
            <VStack gap={2} width="100%" data-testid="join-waiting">
              <p className="lede">Sign in to join {join.state.invite.family.name}. Any way works; if you already use Impo, sign in the way you always do.</p>
              <Button
                label="Back to the invite"
                variant="ghost"
                onClick={() => join.update({ waitingForSignIn: false })}
              />
            </VStack>
          )}
          {joinShown ? null : fixtureSignIn ? (
            <Button label="Sign in as Bob (synthetic fixture)" variant="primary" width="100%" onClick={fixtureSignIn} />
          ) : email ? (
            <VStack gap={3} width="100%">
              {signingUp ? (
                <SignUp
                  routing="path"
                  path="/app/sign-up"
                  signInUrl="/app/sign-in"
                  forceRedirectUrl="/app/"
                />
              ) : (
                <SignIn
                  routing="hash"
                  signUpUrl="/app/sign-up"
                  forceRedirectUrl="/app/"
                />
              )}
              <Button
                label="Use your phone number"
                variant="ghost"
                width="100%"
                onClick={() => setEmail(false)}
              />
            </VStack>
          ) : (
            <VStack gap={4} width="100%">
              <PhoneSignIn
                onSignedIn={() => navigate("/", { replace: true })}
              />
              <HStack className="login-or" gap={3} vAlign="center">
                <span className="rule" />
                <span>or</span>
                <span className="rule" />
              </HStack>
              <SocialSignIn />
              <Button
                label="Sign in with email"
                variant="ghost"
                width="100%"
                onClick={() => setEmail(true)}
              />
            </VStack>
          )}
          {/* contracts/family-everyday.md, Invite codes: a code from a family invite, before any account exists. */}
          {!join.state.waitingForSignIn && (
            <Button
              label="I have an invite code"
              variant="ghost"
              width="100%"
              onClick={() => join.start()}
            />
          )}
          <p className="legal">
            By proceeding to use Impo, you agree to our{" "}
            <a href="/terms/">terms of use</a> and acknowledge that you have
            read our <a href="/privacy/">privacy policy</a>.
          </p>
        </VStack>
      </VStack>
      <SignedOutJoin />
    </HStack>
  );
}
/** Study system launch: the quiet paper surface while the app initializes. */
function AppOpening({ label }: { label: string }) {
  return (
    <VStack className="app-opening" role="status" aria-busy="true">
      <span className="visually-hidden">{label}</span>
    </VStack>
  );
}
function Auth() {
  const { isLoaded, isSignedIn, userId, sessionId } = useAuth();
  const path = useLocation().pathname;
  if (!isLoaded) return <AppOpening label="Getting Impo ready…" />;
  // Apple and Google return here in the browser; Clerk finishes sign-in or sign-up.
  if (!isSignedIn && path === ssoCallbackPath)
    return (
      <>
        <AppOpening label="Signing you in…" />
        <AuthenticateWithRedirectCallback
          signInFallbackRedirectUrl="/app/"
          signUpFallbackRedirectUrl="/app/"
        />
      </>
    );
  return isSignedIn ? (
    <SignedInAccount key={`${userId}:${sessionId}`} />
  ) : (
    <Login />
  );
}
/** The fixture account survives a reload, so a cold start stays with the same person; "signed-out" shows the welcome. */
const fixtureAccountKey = "impo:fixture:account";
function fixtureAccount(): string {
  try {
    const asked = new URLSearchParams(window.location.search).get("fixture-account");
    const account = asked ?? sessionStorage.getItem(fixtureAccountKey);
    return account === "bob" || account === "signed-out" ? account : "alice";
  } catch {
    return "alice";
  }
}
function Fixture() {
  const [account, setAccountState] = useState(fixtureAccount);
  const setAccount = (next: string | ((current: string) => string)) =>
    setAccountState((current) => {
      const value = typeof next === "function" ? next(current) : next;
      try {
        sessionStorage.setItem(fixtureAccountKey, value);
      } catch {
        // Only a reload forgets the fixture account.
      }
      return value;
    });
  const session = useMemo<Session>(
    () => ({
      api: new ImpoClient(account, async () => `instant-dev-${account}`),
      account,
      email: `${account}@example.test`,
      phone: "",
      firstName: "",
      fixture: true,
      manageAccount: () => setAccount((v) => (v === "alice" ? "bob" : "alice")),
      signOut: async () => {
        closeVoiceStandby();
        clearAccountStorage(account, localStorage);
        setAccount("signed-out");
      },
    }),
    [account], // eslint-disable-line react-hooks/exhaustive-deps
  );
  return (
    <FamilyJoinProvider>
      {account === "signed-out" ? (
        <Login fixtureSignIn={() => setAccount("bob")} />
      ) : (
        <Account key={account} session={session} />
      )}
    </FamilyJoinProvider>
  );
}
const fixture =
  import.meta.env.DEV &&
  import.meta.env.VITE_IMPO_FIXTURE === "1" &&
  ["localhost", "127.0.0.1"].includes(location.hostname);
const DesktopClerkProvider = lazy(() =>
  import("@clerk/electron/react").then((module) => ({
    default: module.ClerkProvider,
  })),
);
const key =
  import.meta.env.VITE_CLERK_PUBLISHABLE_KEY || "pk_live_Y2xlcmsuaW1wby5haSQ";
export default function App() {
  return (
    <AppearanceProvider>
      <ThemedApp />
    </AppearanceProvider>
  );
}
function ThemedApp() {
  const { appearance, resolved } = useAppearance();
  // A shared reply, Rewind or post opens without signing in (contracts/shares.md).
  const sharedId = shareIdOf(window.location.pathname);
  const AuthProvider = window.impoDesktop
    ? DesktopClerkProvider
    : ClerkProvider;
  return (
    <Boundary>
      <Theme theme={impoTheme} mode={appearance}>
        <style>{styles}</style>
        <BrowserRouter basename="/app">
          {sharedId ? (
            <SharePage id={sharedId} />
          ) : fixture ? (
            <Fixture />
          ) : (
            <Suspense fallback={<AppOpening label="Opening sign-in…" />}>
              <AuthProvider
                publishableKey={key}
                signInUrl="/app/sign-in"
                signUpUrl="/app/sign-up"
                signInFallbackRedirectUrl="/app/"
                signUpFallbackRedirectUrl="/app/"
                appearance={{
                  variables: {
                    colorPrimary:
                      materialColors.primary[resolved === "dark" ? 1 : 0],
                    colorNeutral:
                      materialColors.text[resolved === "dark" ? 1 : 0],
                    colorForeground:
                      materialColors.text[resolved === "dark" ? 1 : 0],
                    colorMutedForeground:
                      materialColors.muted[resolved === "dark" ? 1 : 0],
                    colorInput:
                      materialColors.surface[resolved === "dark" ? 1 : 0],
                    colorInputForeground:
                      materialColors.text[resolved === "dark" ? 1 : 0],
                    colorBackground:
                      materialColors.surface[resolved === "dark" ? 1 : 0],
                    borderRadius: "0.8rem",
                    fontFamily: interfaceFont,
                  },
                }}
              >
                <FamilyJoinProvider>
                  <Auth />
                </FamilyJoinProvider>
              </AuthProvider>
            </Suspense>
          )}
        </BrowserRouter>
        <PerformanceOverlay />
      </Theme>
    </Boundary>
  );
}
