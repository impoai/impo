import { MessageSyncProvider, useMessageSync, useMessageSyncState } from "./message-sync-view";
import { clearMessageSyncDatabase } from "./api/message-sync-db";
import { groupPermissions } from "./group-permissions";
import { t } from "./i18n/runtime";
import { InternationalizationProvider } from "@astryxdesign/core/i18n";
import { controlMessages, rich } from "./i18n/runtime";
import { useInterfaceLanguage } from "./i18n/react";
import { chineseInterface } from "./i18n/languages";

import { featureNames } from "./feature-names";
import { materialColors, interfaceFont } from "./palette";
import { usageAnalytics } from "./analytics";
import { useErrorReportingAccount } from "./error-reporting";
import { appScreen } from "./analytics-core.mjs";
import { DesktopSession } from "./Desktop";
import { PerformanceOverlay } from "./PerformanceOverlay";
import { StickerPrompts } from "./Stickers";
import { SharePage, sharedId as shareIdOf } from "./SharePage";
import { AppearanceProvider, useAppearance } from "./appearance";
import { ImpoMark } from "./ImpoMark";
import { GroupAskProvider } from "./GroupAsk";
import {
  Component,
  createContext,
  lazy,
  Suspense,
  useCallback,
  useEffect,
  useLayoutEffect,
  useContext,
  useMemo,
  useRef,
  useState,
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
  useQueryClient,
} from "@tanstack/react-query";
import {
  BrowserRouter,
  Navigate,
  Route,
  useLocation,
  useNavigate,
} from "react-router";
import { closeVoiceStandby } from "@nomoat/voice-input/react";
import { Theme } from "@astryxdesign/core/theme";
import { AppShell } from "@astryxdesign/core/AppShell";
import { impoTheme } from "./generated/impo";
import { styles } from "./styles";
import { desktopStyles, macStyles } from "./mac-styles";
import { macDesktop } from "./desktop-chrome";
import { extensions } from "./extensions";
import {
  VStack,
  HStack,
  Button,
  Loading,
  ErrorNotice,
  GroupTabHeader,
  Page,
} from "./ui";
import { ApiError, ImpoClient, ownerScope } from "./api/client";
import { forgetDriveScope, pruneGroupDrives } from "./drive-kept";
import { DriveUploadsProvider } from "./drive-uploads";
import { DriveWritingProvider, DriveWritingReconnect, useDriveWritingStore } from "./drive-writing-view";
import { GROUP_RECOVERY_PATH, GroupWorkLink, GroupWorkRecovery } from "./GroupWorkRecovery";
import { unlistedChatGroups } from "./group-recovery";
import { OwnerQueries, profileGateState } from "./owner-queries";
import { clearAccountStorage } from "./api/outbox";
import { voiceRecordings } from "./voice-recordings";
import {
  AccountPhotoContext,
  AccountRequestsContext,
  SessionContext,
  saveProfile,
  useProfile,
  useGadgetRefresh,
  useSession,
  type Session,
} from "./session";
import {
  SidebarControl,
  useMediaQuery,
  wideLayoutQuery,
} from "./AppSidebar";
import { personalAgentName } from "./personal-agent";
import { needsDisplayName, signInDisplayName } from "./display-name";
import { RequiredName } from "./RequiredName";
import { AccountRecovery, DeletionStatus } from "./AccountRecovery";
import { PersonalBrowserProvider } from "./PersonalBrowser";
import { OwnerClients } from "./owner-clients";
import { AccountColumn, AccountColumnSlot } from "./AccountColumn";
import { DesktopRewindCache, DesktopRewindProvider, DesktopRewindWindow } from "./DesktopRewind";
import { useRegionSync } from "./language-region";
import {
  AccountUnreadProvider,
  SessionReadsProvider,
  useAccountUnreadStore,
  useAccountUnread,
  useAppBadge,
} from "./read-state";
import { titleWithUnread, spaceLastMessages } from "./read-state-logic";
import { Banner } from "@astryxdesign/core/Banner";
import { PhoneBindingDialog, phonePromptSkippedKey } from "./PhoneBinding";
import { withoutGoogle, withoutPhone } from "./clerk-forms";
import { PhoneSignIn } from "./PhoneSignIn";
import { productNameLanguage } from "../../contracts/product-name";
import { SocialSignIn, ssoCallbackPath } from "./SocialSignIn";
import { AIConsentGate } from "./AIConsent";
import { needsLinksPrompt, ProfileLinksPrompt } from "./ProfileLinks";
import { AccountSync } from "./sync";
import { PresenceConnection, PresenceProvider, useViewing } from "./presence";
import { usePageVisit } from "./page-visits";
import { clearLocalPush, pendingPushRevocation, revokePush } from "./push";
import { DesktopNotices, PushBridge } from "./SessionNotices";
import { NotificationPreferenceSync } from "./notification-preferences";
import { FamilyJoinProvider, SignedInJoin, SignedOutJoin, useFamilyJoin } from "./FamilyJoin";
import {
  allow,
  autoEnterFamily,
  callAvailable,
  familyContexts,
  familyEnabled,
  hasPersonal,
  lostFamilyNotice,
  noRefusals,
  pageAvailable,
  refuse,
  sameOwner,
  type Family,
  type FamilyRead,
  type OwnerContext,
  type RefusedFamilies,
} from "./family";
import {
  ActiveOwnerProvider,
  SPACES_PATH,
  useActiveOwner,
  useContexts,
  useFamily,
  useFamilyMembers,
  useFamilyShown,
  useOpenGroupWork,
  useOpenGroupRole,
  useOwnerSwitchShown,
  usePreloadedLooks,
  type ActiveOwner,
} from "./FamilyContext";
import { CommandPalette } from "./CommandPalette";
import SpacesPage, { MacCommands, SpacesColumn, SpacesColumnMemory } from "./SpacesPage";
import { CircleDetailsHeader } from "./WideNavigation";
import { BoostIntro } from "./BoostIntro";

import { circleTab, inSpaceSettings, spaceSettingsRoute } from "./wide-navigation";
import {
  familyOnlyProfile,
  forgetFamily,
  keepContexts,
  keepFamily,
  keepGroupActivity,
  keepSpaceLastMessages,
  keepJoinedFamily,
  keepMembers,
  keepFlags,
  keepOwner,
  launchOwner,
  readSpaces,
  rememberGroupRecovery,
  stillListed,
  takenByProfile,
  writeSpaces,
  type KeptSpaces,
} from "./spaces";
import { parseGroupPicture } from "./group-picture";
import { FamilyLocationPage } from "./FamilyLocation";
import { FamilySharedPhotosPage } from "./FamilySharedPhotos";
import { RetainedTabRoutes, useRetainedTabDestination } from "./RetainedTabRoutes";
import { clerkRestoreDecision, keepPendingSignOut, matchesLogin, personalSessionToken, readKeptLogin, readPendingSignOut, signOutKey, writeKeptLogin, type KeptLogin, type PendingSignOut } from "./clerk-session";
import { forgetSentFile, forgetSentFiles } from "./sent-files";
import { LocalStorageActions } from "./StorageSettings";
import { resetAccountChatStorage } from "./api/conversation-cache";
import { chatDeliveryClient, chatOutgoingCommands, closeChatDelivery, revokeChatOwner, watchUnavailableChatOwner } from "./api/chat-delivery";
import { clearDownloads, removeDownloads, trimDownloads } from "./api/download-cache";
import { stickerStore } from "./sticker-store";
import { mainChatPreview } from "./main-chat-preview";
const Chat = lazy(() => import("./Chat"));
const Drive = lazy(() => import("./Drive"));
const Call = lazy(() => import("./Call"));
const Toymix = lazy(() => import("./Toymix"));
const Tasks = lazy(() => import("./Tasks"));
const Rewind = lazy(() => import("./Rewind"));
const RewindStart = lazy(() => import("./RewindStart"));
const Gadgets = lazy(() => import("./Gadgets"));
const Connections = lazy(() => import("./Connections"));
const Settings = lazy(() => import("./Settings"));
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
function ChatOpening() {
  const { active } = usePageVisit();
  useViewing(undefined, active, true);
  return <Loading />;
}
const primaryTabs = () => [
  { path: "/", freshFrom: SPACES_PATH, element: <Suspense fallback={<ChatOpening />}><Chat key="chat" /></Suspense> },
  { path: "/location", element: <SpacePage path="/location"><FamilyLocationPage /></SpacePage> },
  { path: "/gadgets", element: <Gadgets /> },
  { path: "/rewind", element: <SpacePage path="/rewind"><Rewind /></SpacePage> },
];
const routeLabels = [
  { to: "/", get label() { return t("app.name"); } },
  { to: "/tasks", get label() { return t("app.tasks"); } },
  { to: "/files", get label() { return t("circle.files"); } },
  { to: "/location", get label() { return t("circle.location"); } },
  { to: "/toymix", get label() { return t("circle.toymix"); } },
  { to: "/gadgets", get label() { return t("app.gadgets"); } },
  { to: "/rewind", get label() { return t("app.rewind"); } },
  { to: "/triggers", get label() { return t("app.triggers"); } },
  { to: "/connections", get label() { return t("app.connections"); } },
  { to: "/photos", get label() { return featureNames.photoRecap; } },
  { to: "/settings", get label() { return t("app.settings"); } },
  { to: SPACES_PATH, get label() { return t("circle.title"); } },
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
        <h1>{t("app.somethingWentWrong")}</h1>
        <p>{t("app.yourAccountDataStillSafe")}</p>
        <Button label={t("app.reloadImpo")} onClick={() => location.reload()} />
      </VStack>
    ) : (
      this.props.children
    );
  }
}
function Shell() {
  useGadgetRefresh();
  return (
    <SessionReadsProvider>
      <PersonalBrowserProvider>
        <ShellFrame />
        <PresenceConnection />
      </PersonalBrowserProvider>
    </SessionReadsProvider>
  );
}
function ShellFrame() {
  const { locked } = useOpenGroupWork();
  const { language } = useInterfaceLanguage();
  const tabs = useMemo(primaryTabs, [language]);
  const profile = useProfile();
  const { fixture, api } = useSession();
  const switchShown = useOwnerSwitchShown();
  usePreloadedLooks();
  const tabDestination = useRetainedTabDestination(tabs, `${api.scope}:${fixture ? "fixture" : "live"}`);
  const location = useLocation();
  useEffect(() => {
    usageAnalytics.screen(
      fixture ? null : appScreen(location.pathname),
      window.impoDesktop ? "desktop" : "web",
    );
    return () =>
      usageAnalytics.screen(null, window.impoDesktop ? "desktop" : "web");
  }, [location.pathname, fixture]);
  const { newCircle, setNewCircle } = useActiveOwner();
  useEffect(() => { if (location.pathname === SPACES_PATH) setNewCircle(undefined); }, [location.pathname, setNewCircle]);
  const navigate = useNavigate();
  useEffect(
    () =>
      window.impoDesktop?.onOpenSettings?.(() => {
        // Settings that is already open keeps its panel and history.
        if (window.location.pathname !== "/app/settings") navigate("/settings");
      }),
    [navigate],
  );
  const wide = useMediaQuery(wideLayoutQuery);
  const settings = location.pathname === "/settings";
  const spaceSettings = settings && inSpaceSettings(location.search);
  const settingsColumn = wide && settings && !spaceSettings;
  const detail = circleTab(location.pathname, location.search, location.hash, !!api.owner);
  const phoneNav = !wide;
  const groupHeader = location.pathname === "/" || detail !== undefined;
  const landed = useRef(false);
  useLayoutEffect(() => {
    if (landed.current) return;
    if (!phoneNav || location.key !== "default" || location.pathname !== "/") {
      landed.current = location.key !== "default";
      return;
    }
    if (!switchShown) return;
    landed.current = true;
    navigate(SPACES_PATH, { replace: true });
  }, [phoneNav, switchShown, location.pathname, location.key, navigate]);
  const lastGroupPage = useRef("/");
  useLayoutEffect(() => {
    if (location.pathname !== SPACES_PATH && location.pathname !== GROUP_RECOVERY_PATH && (!settings || spaceSettings))
      lastGroupPage.current = location.pathname + location.search + location.hash;
  }, [location.pathname, location.search, location.hash, settings, spaceSettings]);
  const showGroups = useCallback(() => navigate(lastGroupPage.current), [navigate]);
  const fullPage = location.pathname === SPACES_PATH;
  const cache = useQueryClient();
  useEffect(() => {
    void cache.fetchQuery({
      queryKey: ["today-client", 3],
      queryFn: ({ signal }) => api.mutate("/today/client", { version: 3 }, "POST", signal),
      staleTime: Infinity,
      gcTime: Infinity,
    }).catch(() => {});
  }, [api, cache]);
  const appBadge = useAppBadge();
  const { owner: activeOwner, spaces } = useActiveOwner();
  const groupChatAvailable = !!api.owner && mainChatPreview(profile.data, spaces.families[api.owner.toLowerCase()] ?? {});
  useEffect(() => {
    document.title = titleWithUnread(
      location.pathname === "/" ? t("app.name") : t("app.pageTitle", {
        page: routeLabels.find((n) => (n.to === "/" ? location.pathname === "/" : location.pathname.startsWith(n.to)))?.label || t("app.name"),
        product: t("app.name"),
      }),
      appBadge,
    );
  }, [location.pathname, appBadge, language]);
  useEffect(() => {
    if (appBadge !== undefined)
      void window.impoDesktop?.setBadge?.(appBadge).catch(() => {});
  }, [appBadge]);
  return (
    <SidebarControl.Provider value={{
      label: t("app.spaces"),
      toggle: () => navigate(SPACES_PATH),
      pageButton: false,
      columns: wide,
      noMenu: true,
    }}>
      <AppShell
        className="impo-shell"
        data-wide-columns={wide || undefined}
        data-settings-column={settingsColumn || undefined}
        data-full-page={fullPage || undefined}
        height="fill"
        variant="section"
        mobileNav={false}
        contentPadding={0}
        sideNav={wide && !settingsColumn ? <AccountColumnSlot /> : undefined}
      >
        {fixture && (
          <p className="fixture-banner">
            {t("app.localPreviewSyntheticAccountData")}
          </p>
        )}
        <BoostIntro />
        <FamilyNotice />
        <DesktopNotices />
        <PushBridge />
        <CommandPalette />
        {macDesktop && <MacCommands />}
        {detail && <CircleDetailsHeader active={detail} destination={tabDestination} />}
        <GroupTabHeader.Provider value={groupHeader}>
        <GroupAskProvider enabled={groupChatAvailable && location.pathname !== SPACES_PATH} startsOn={!!newCircle && sameOwner(newCircle.id, api.owner)}
          inGroupChat={groupChatAvailable && location.pathname === "/"} locked={locked}>
        <Suspense fallback={<Loading />}>
          <RetainedTabRoutes key={`${api.scope}:${fixture ? "fixture" : "live"}`} tabs={tabs}>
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
              path="/rewind/start"
              element={<SpacePage path="/rewind/start"><RewindStart /></SpacePage>}
            />
            <Route
              path="/tasks/new"
              element={api.owner ? <Navigate to="/tasks" replace /> : <Chat key={`new-task:${location.search}`} newTask />}
            />
            <Route
              path="/tasks/:taskId"
              element={<Suspense fallback={<ChatOpening />}><Chat key={location.pathname} /></Suspense>}
            />
            {extensions.pages.map(({ to, component: ExtensionPage }) => (
              <Route key={to} path={to} element={<ExtensionPage />} />
            ))}
            <Route path="/connections" element={<Connections />} />
            <Route path="/photos" element={<PhotosPage />} />
            <Route path="/files/:folderId?" element={<Drive />} />
            <Route path="/settings" element={<Settings spaceOnly={spaceSettings} onLeave={settingsColumn ? showGroups : undefined} />} />
            <Route path={SPACES_PATH} element={wide ? <Navigate to={lastGroupPage.current} replace /> : <SpacesPage root={phoneNav} />} />
            <Route path={GROUP_RECOVERY_PATH} element={<GroupWorkRecovery />} />
            <Route path="/toymix" element={<SpacePage path="/toymix"><Toymix /></SpacePage>} />
            <Route path="/more" element={<Navigate to={spaceSettingsRoute("agent")} replace />} />
            <Route path="/feed/*" element={<Navigate to="/" replace />} />
            <Route
              path="*"
              element={
                <Page title={t("app.thisPageIsnTAvailable")}>
                  <Button label={t("app.goMainChat")} href="/app/" />
                </Page>
              }
            />
          </RetainedTabRoutes>
        </Suspense>
        </GroupAskProvider>
        </GroupTabHeader.Provider>
      </AppShell>
    </SidebarControl.Provider>
  );
}
/** Once, after the open Family went: in the app, or on setup for someone who had only that Family. */
function FamilyNotice({ setup = false }: { setup?: boolean }) {
  const { notice, dismissNotice } = useActiveOwner();
  const shown = useFamilyShown();
  const recoveryPage = useLocation().pathname === GROUP_RECOVERY_PATH;
  return (
    <>
      {notice && <Banner
        status="warning"
        title={notice}
        collapsible={false}
        isDismissable
        onDismiss={dismissNotice}
        className="family-notice"
        data-testid="family-notice"
      />}
      {!recoveryPage && (!shown || setup) && <GroupWorkLink />}
    </>
  );
}
function ProfileGate() {
  const profile = useProfile();
  useErrorReportingAccount(profile.data?.accountId);
  const { api, signOut, firstName } = useSession();
  const holdPrompts = useContext(PromptsHeld);
  const { owner, spaces, settingUp, switchTo } = useActiveOwner();
  const pathname = useLocation().pathname;
  const recoveryPage = pathname === GROUP_RECOVERY_PATH;
  // Profile links are Personal only (contracts/family.md, Profile).
  const inFamily = !!owner;
  // The join asks for the AI choice itself (contracts/family-everyday.md, Invite codes).
  const join = useFamilyJoin().state;
  const joining = join.open;
  const gate = profileGateState(!!profile.data, spaces.ready, profile.error);
  const refusedClient = useRef<ImpoClient>(undefined);
  useEffect(() => {
    if (gate !== "refused" || refusedClient.current === api) return;
    refusedClient.current = api;
    void signOut().catch(() => {});
  }, [gate, api, signOut]);
  const nameRequired = needsDisplayName(profile.data);
  const { editsAgent } = groupPermissions(api.owner, useOpenGroupRole());
  useRegionSync(profile, editsAgent && profile.isFetchedAfterMount && !nameRequired && !joining);
  // Someone who joined with a code and never set up their own Impo has only the Family.
  const familyOnly = profile.data ? familyOnlyProfile(profile.data) : spaces.familyOnly;
  const holdPhonePrompt = useContext(HoldPhonePrompt);
  const holdForFirstChat = useRef(false);
  useEffect(() => {
    if (profile.data?.onboarded === false) holdForFirstChat.current = true;
    holdPhonePrompt(!profile.data || gate === "refused" || nameRequired || joining || familyOnly || holdForFirstChat.current);
  }, [holdPhonePrompt, joining, familyOnly, nameRequired, profile.data, gate]);
  // Someone with only a Family is always in it, also when the space kept on this device was Personal.
  const enteringFamily = gate === "profile" && familyOnly && !inFamily && !settingUp && !joining && !nameRequired && !recoveryPage;
  const contexts = useContexts(enteringFamily);
  const familyRead = useFamily(enteringFamily && !contexts.data);
  const refused = useContext(Refusals);
  const listed = contexts.data?.contexts;
  const onlyFamily = autoEnterFamily(listed, familyRead.data?.family, refused);
  const membershipAnswered = !!listed || (contexts.isError && familyRead.isSuccess);
  useEffect(() => {
    if (enteringFamily && onlyFamily) switchTo(onlyFamily);
  }, [enteringFamily, onlyFamily, switchTo]);
  if (gate === "refused")
    return (
      <VStack padding={8}>
        <ErrorNotice error={t("client.pleaseSignAgain")} />
        <Button label={t("settings.signOut")} onClick={() => void signOut().catch(() => {})} />
      </VStack>
    );
  if (recoveryPage && !joining && (gate === "opening" || profile.data?.aiConsent === false || profile.data?.onboarded === false || nameRequired))
    return <><SpaceKeeper ready={false} /><GroupWorkRecovery allowRetry={profile.data?.aiConsent !== false} /></>;
  if (nameRequired && !joining && profile.data)
    return <RequiredName agent={personalAgentName()} />;
  const behindJoin = nameRequired || join.step === "name";
  return (
    <>
      {behindJoin
        ? join.step === "name" ? null : <AppOpening label={t("app.openingYourGroup")} />
        : gate === "opening"
          ? profile.error
            ? <VStack padding={8}><ErrorNotice error={t("app.couldnTRefreshProfile")} retry={() => void profile.refetch()} /></VStack>
            : <AppOpening label={t("app.openingYourSpace")} />
          : profileContent(profile.data)}
      <SignedInJoin />
    </>
  );

  function profileContent(profile: ReturnType<typeof useProfile>["data"]) {
    if (enteringFamily && (!membershipAnswered || onlyFamily)) {
      const failed = contexts.error && familyRead.error;
      return (
        <>
          <SpaceKeeper ready={false} />
          <VStack className="onboarding" hAlign="center" vAlign="center" gap={3}>
            {failed ? (
              <>
                <ErrorNotice error={contexts.error} />
                <Button
                  label={t("app.tryAgain")}
                  variant="ghost"
                  onClick={() => {
                    void contexts.refetch();
                    void familyRead.refetch();
                  }}
                />
              </>
            ) : (
              <Loading label={t("app.openingYourGroup")} />
            )}
          </VStack>
        </>
      );
    }
    if (profile?.aiConsent === false && !joining && !inFamily && (pathname === "/rewind" || pathname === "/rewind/start"))
      return <Suspense fallback={<Loading />}>{pathname === "/rewind/start" ? <RewindStart /> : <Rewind localOnly />}</Suspense>;
    // No AI work before the account agrees, new accounts included; a missing field (older server) is not a refusal.
    if (profile?.aiConsent === false && !joining)
      return (
        <>
          <SpaceKeeper ready={false} />
          <AIConsentGate settings={(close) => <Suspense fallback={<Loading />}><Settings accountOnly onLeave={close} /></Suspense>} />
        </>
      );
    if (profile && !profile.onboarded && !inFamily) {
      return (
        <>
          <SpaceKeeper ready={false} />
          <FamilyNotice setup />
          {joining ? <AppOpening label={t("app.openingYourGroup")} /> : <CompletePersonalSetup />}
        </>
      );
    }
    return (
      <>
        <SpaceKeeper />
        <Shell />
        {!holdPrompts && !inFamily && !joining && profile?.onboarded && needsLinksPrompt(profile) && (
          <ProfileLinksPrompt profile={profile} suggestedName={firstName} />
        )}
      </>
    );
  }
}
function CompletePersonalSetup() {
  const { api } = useSession();
  const cache = useQueryClient();
  const { setSettingUp, settingUpFrom, switchTo } = useActiveOwner();
  const [error, setError] = useState<unknown>();
  const [attempt, setAttempt] = useState(0);
  const started = useRef(-1);
  useEffect(() => {
    if (started.current === attempt) return;
    started.current = attempt;
    void saveProfile(api, cache, { onboarded: true, linksPrompted: true }).then((profile) => {
      if (api.controller.signal.aborted) return;
      if (!profile.onboarded) throw new Error(t("app.couldnTOpenYourChat"));
      setSettingUp(false);
    }).catch((cause: unknown) => {
      if (!api.controller.signal.aborted) setError(cause);
    });
  }, [api, cache, attempt, setSettingUp]);

  return error ? (
    <VStack className="onboarding" hAlign="center" vAlign="center" gap={3}>
      <ErrorNotice error={error} retry={() => { setError(undefined); setAttempt(attempt + 1); }} />
      {settingUpFrom && <Button label={t("aIConsent.notNow")} variant="secondary" onClick={() => switchTo(settingUpFrom)} />}
    </VStack>
  ) : <AppOpening label={t("app.openingYourChat")} />;
}
/**
 * Keeps this device's look of each space up to date and lets this launch's reads take away what they no longer list
 * (contracts/family-everyday.md, The switch's look). `ready` says whether the app itself shows, so a cold start knows
 * whether to open it before the profile answers.
 */
function SpaceKeeper({ ready = true }: { ready?: boolean }) {
  const profile = useProfile();
  const { owner, spaces, keep, switchTo, showNotice, dropFamily, keepMemberships } = useActiveOwner();
  const shown = useFamilyShown();
  const contexts = useContexts(shown);
  const accountUnread = useAccountUnread();
  const activity = accountUnread?.groupActivity;
  const messageSync = useMessageSyncState();
  const engine = useMessageSync();
  const messageRows = accountUnread?.spaces;
  const messageContexts = accountUnread?.groupContexts;
  const chatReader = profile.data?.accountId ?? messageRows?.[0]?.ownerId ??
    messageContexts?.find((context) => context.kind === "personal")?.ownerId;
  const read = useFamily(shown && (!!owner || ready));
  const members = useFamilyMembers(shown && (!!owner || (ready && !!read.data?.family)));
  const switchShown = useOwnerSwitchShown();
  // Read when the Family goes, so the effects below do not run again for every profile or kept-state change.
  const personal = useRef(true);
  personal.current = hasPersonal(profile.data, spaces.familyOnly);
  const fallBack = useCallback(() => {
    switchTo(undefined);
    showNotice(lostFamilyNotice("unavailable"));
  }, [switchTo, showNotice]);
  useEffect(() => {
    if (!profile.data) return;
    const data = profile.data;
    keep((spaces) => {
      let next = takenByProfile(spaces, data);
      if (owner && familyEnabled(data)) next = keepFamily(next, owner, { familyChat: mainChatPreview(data) });
      return keepFlags(next, { familyOnly: familyOnlyProfile(data), ready, switch: switchShown });
    });
    // The gate closed: the open Family goes, with the notice.
    if (!familyEnabled(data) && profile.isFetchedAfterMount) {
      keepMemberships([]);
      if (owner) {
        dropFamily(owner);
        fallBack();
      }
    }
  }, [profile.data, profile.isFetchedAfterMount, owner, ready, switchShown, keep, fallBack, dropFamily, keepMemberships]);
  useEffect(() => {
    const listed = contexts.data?.contexts;
    if (!shown || !listed || !contexts.isSuccess || !contexts.isFetchedAfterMount) return;
    keepMemberships(listed);
    if (!stillListed(owner, listed)) fallBack();
  }, [shown, contexts.data, contexts.isSuccess, contexts.isFetchedAfterMount, owner, keepMemberships, fallBack]);
  useEffect(() => {
    keep((spaces) => keepGroupActivity(spaces, activity));
  }, [activity, contexts.data, keep]);
  useEffect(() => {
    const messages = messageSync.complete
      ? new Map(Object.keys(spaces.chatPreviews ?? {}).map((key) => [key, null]))
      : spaceLastMessages(messageRows, messageContexts);
    keep((spaces) => keepSpaceLastMessages(spaces, messages, chatReader));
  }, [messageRows, messageContexts, contexts.data, chatReader, keep, messageSync.complete, spaces.chatPreviews]);
  useEffect(() => {
    if (!messageSync.confirmed) return;
    for (const id of Object.keys(spaces.families)) {
      if (engine?.revoked(id)) dropFamily(id);
    }
    if (owner && engine?.revoked(owner)) fallBack();
  }, [engine, messageSync.confirmed, messageSync.spaces, spaces.families, owner, dropFamily, fallBack]);
  useEffect(() => {
    const family = read.data?.family;
    const list = members.data?.members;
    keep((spaces) => {
      let next = list ? keepMembers(spaces, owner, family?.id, list) : spaces;
      if (owner && family && sameOwner(family.id, owner)) {
        const count = !list || read.dataUpdatedAt > members.dataUpdatedAt ? family.members : undefined;
        next = keepFamily(next, owner, {
          name: family.name, role: family.role, count, picture: parseGroupPicture(family.picture),
          ...(typeof family.boosted === "boolean" ? { boosted: family.boosted } : {}),
        });
      }
      return next;
    });
  }, [members.data, members.dataUpdatedAt, read.data, read.dataUpdatedAt, owner, keep]);
  return null;
}
/** True while the add-phone prompt is open, so the links prompt waits for it. */
const PromptsHeld = createContext(false);
/** The Families that refused this person during this launch; the Family-only auto-enter skips them (family.ts). */
const Refusals = createContext<RefusedFamilies>(noRefusals);
/** A join, or someone with only a Family, sees no add-phone prompt while it runs. */
const HoldPhonePrompt = createContext<(hold: boolean) => void>(() => {});
function Account({ session }: { session: Session }) {
  const [queries] = useState(() => new OwnerQueries(session.fixture ? undefined : session.account));
  const automaticPro = chineseInterface(useInterfaceLanguage().language);
  const previousAutomaticPro = useRef(automaticPro);
  useEffect(() => {
    if (previousAutomaticPro.current === automaticPro) return;
    previousAutomaticPro.current = automaticPro;
    void queries.refreshModelPreferences(session.api.controller.signal);
  }, [automaticPro, queries, session.api]);
  useLayoutEffect(() => () => closeChatDelivery(session.api), [session.api]);
  const purgeFile = useCallback((owner: string | undefined, fileId: string) => {
    queries.purgeChatFile(owner, fileId);
    forgetSentFile(session.account, fileId);
    return removeDownloads(ownerScope(session.account, owner), [fileId]);
  }, [queries, session.account]);
  return <MessageSyncProvider api={session.api} enabled={!session.fixture} purgeFile={purgeFile}>
    <DriveWritingProvider api={session.api} queries={queries}>
      <AccountSpaces session={session} queries={queries} />
    </DriveWritingProvider>
  </MessageSyncProvider>;
}

function AccountSpaces({ session, queries }: { session: Session; queries: OwnerQueries }) {
  const messageSync = useMessageSync();
  const driveWriting = useDriveWritingStore();
  const navigate = useNavigate();
  const [spaces, setSpaces] = useState<KeptSpaces>(() => readSpaces(session.account, browserStorage()));
  const [owner, setOwner] = useState<string | undefined>(() => launchOwner(spaces));
  const currentSpaces = useRef(spaces);
  currentSpaces.current = spaces;
  const groupScroll = useRef(0);
  const columnMemory = useMemo(() => ({
    scroll: groupScroll,
  }), []);
  useEffect(() => {
    queries.account.mount();
    return () => {
      queries.account.unmount();
      queries.clear();
    };
  }, [queries]);
  const cacheForOwner = useCallback((id?: string) => queries.forOwner(id), [queries]);
  const [storageGeneration, setStorageGeneration] = useState(0);
  const clients = useMemo(() => new OwnerClients(session.api), [session.api, storageGeneration]);
  const dropFamily = useCallback((id: string) => {
    const group = id.toLowerCase();
    revokeChatOwner(session.api, group);
    clients.drop(group);
    driveWriting?.holdOwner(group);
    queries.drop(id);
    forgetDriveScope(ownerScope(session.account, group));
    setSpaces((current) => forgetFamily(rememberGroupRecovery(current, group), group));
  }, [queries, session.api, session.account, driveWriting, clients]);
  const keepMemberships = useCallback((contexts: OwnerContext[]) => {
    const owners = familyContexts(contexts).map((context) => context.ownerId);
    const lost = new Set(Object.keys(currentSpaces.current.families).filter((id) => !stillListed(id, contexts)));
    try {
      for (const id of unlistedChatGroups(localStorage, session.account, owners))
        if (!Object.hasOwn(currentSpaces.current.recoveryGroups ?? {}, id)) lost.add(id);
    } catch {}
    for (const id of lost) dropFamily(id);
    queries.retainGroups(owners);
    pruneGroupDrives(session.account, owners);
    setSpaces((current) => {
      const known = keepContexts(current, contexts);
      return known.membershipsKnown ? known : { ...known, membershipsKnown: true };
    });
  }, [queries, session.account, dropFamily]);
  const [desktopReady, setDesktopReady] = useState(false);
  const [notice, setNotice] = useState<string>();
  const [newCircle, setNewCircle] = useState<Family>();
  const [settingUp, setSettingUp] = useState(false);
  const [settingUpFrom, setSettingUpFrom] = useState<string>();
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
    setNewCircle((circle) => circle && sameOwner(circle.id, next) ? circle : undefined);
    setOwner((current) => (sameOwner(current, next) ? current : next));
    setSpaces((current) => keepOwner(current, next));
    // Every switch into a Family is an explicit way in (the auto-enter never picks a refused one): it may try again.
    if (next) setRefused((current) => allow(current, next));
    // Opening a Family ends the setup the switch started; finishing it stays in Personal.
    if (next) {
      setSettingUp(false);
      setSettingUpFrom(undefined);
    }
  }, []);
  const joinFamily = useCallback((family: Family) => {
    messageSync?.joined(family.id);
    queries.drop(family.id);
    void queries.account.invalidateQueries({ queryKey: ["family", "contexts"] });
    void queries.account.invalidateQueries({ queryKey: ["family-invites"] });
    const joined = queries.forOwner(family.id);
    joined.setQueryData<FamilyRead>(["family", "family"], { family });
    void joined.invalidateQueries({ refetchType: "none" });
    switchTo(family.id);
    setSpaces((current) => keepJoinedFamily(current, family));
  }, [messageSync, queries, switchTo]);
  const showNotice = useCallback((text: string) => setNotice(text), []);
  const setUp = useCallback((on: boolean) => {
    setSettingUp(on);
    setSettingUpFrom(on ? owner : undefined);
  }, [owner]);
  const active = useMemo<ActiveOwner>(
    () => ({
      owner,
      switchTo,
      joinFamily,
      dropFamily,
      keepMemberships,
      cacheForOwner,
      newCircle,
      setNewCircle,
      notice,
      showNotice,
      dismissNotice: () => setNotice(undefined),
      spaces,
      keep,
      settingUp,
      settingUpFrom,
      setSettingUp: setUp,
    }),
    [owner, switchTo, joinFamily, dropFamily, keepMemberships, cacheForOwner, newCircle, notice, showNotice, spaces, keep, settingUp, settingUpFrom, setUp],
  );
  const ownedApi = useMemo(() => clients.get(owner), [clients, owner]);
  const storageActions = useMemo(() => ({
    clearFiles: async () => {
      const clear = clearDownloads(session.account);
      forgetSentFiles();
      stickerStore.clearDownloads();
      await Promise.all([clear, queries.discardDownloads()]);
    },
    resetChats: async () => {
      clients.close();
      try { await resetAccountChatStorage(session.account); await messageSync?.resetLocal(); }
      finally { setStorageGeneration((value) => value + 1); }
    },
  }), [messageSync, clients, session.account, queries]);
  useEffect(() => {
    const trim = () => {
      if (document.visibilityState === "hidden") void trimDownloads().catch(() => {});
    };
    document.addEventListener("visibilitychange", trim);
    return () => document.removeEventListener("visibilitychange", trim);
  }, []);
  useEffect(() => {
    const close = () => clients.close();
    session.api.controller.signal.addEventListener("abort", close, { once: true });
    return () => {
      session.api.controller.signal.removeEventListener("abort", close);
      close();
    };
  }, [clients, session.api]);
  useEffect(() => {
    if (session.api.controller.signal.aborted) return;
    const writing = chatDeliveryClient(session.api, owner);
    writing.onAiConsentRequired = () => ownedApi.onAiConsentRequired?.();
    const chat = owner ? chatOutgoingCommands(session.api, owner, "main") : undefined;
    return () => {
      writing.onAiConsentRequired = undefined;
      chat?.leave();
    };
  }, [session.api, owner, ownedApi]);
  const ownedSession = useMemo<Session>(() => ({ ...session, api: ownedApi }), [session, ownedApi]);
  // A refused request has no profile here: the kept state says whether the person had only a Family.
  const unavailable = () => {
    if (owner) {
      setRefused((current) => refuse(current, owner));
      dropFamily(owner);
    }
    switchTo(undefined);
    navigate("/", { replace: true });
    setNotice(lostFamilyNotice("unavailable"));
  };
  const fallBack = useRef(unavailable);
  fallBack.current = unavailable;
  const currentOwner = useRef(owner);
  currentOwner.current = owner;
  useLayoutEffect(() => {
    const onLoss = (group: string) => {
      if (sameOwner(currentOwner.current, group)) fallBack.current();
      else dropFamily(group);
    };
    const stop = watchUnavailableChatOwner(session.api, onLoss);
    if (driveWriting) driveWriting.onOwnerUnavailable = onLoss;
    return () => {
      stop();
      if (driveWriting?.onOwnerUnavailable === onLoss) driveWriting.onOwnerUnavailable = undefined;
    };
  }, [session.api, driveWriting, dropFamily]);
  const activeClient = useRef(ownedSession.api);
  activeClient.current = ownedSession.api;
  useEffect(() => {
    if (!owner) return;
    const { api } = ownedSession;
    api.onOwnerUnavailable = () => {
      if (activeClient.current !== api || api.controller.signal.aborted) return;
      api.onOwnerUnavailable = undefined;
      fallBack.current();
    };
    return () => { api.onOwnerUnavailable = undefined; };
  }, [ownedSession, owner]);
  const cache = cacheForOwner(owner);
  const accountRequests = useMemo(() => ({ api: session.api, cache: queries.account }), [session.api, queries]);
  return (
    <>
      <SessionContext.Provider value={session}>
        <DesktopSession onReady={setDesktopReady} />
        <NotificationPreferenceSync api={session.api} cache={queries.account} />
      </SessionContext.Provider>
      <AccountRequestsContext.Provider value={accountRequests}>
      <ActiveOwnerProvider value={active}>
        <AccountUnreadProvider value={unread}>
          <Refusals.Provider value={refused}>
            <DesktopRewindProvider ready={desktopReady}>
              <SpacesColumnMemory.Provider value={columnMemory}>
                <PresenceProvider api={session.api}>
                  <LocalStorageActions.Provider value={storageActions}>
                    <AccountColumn column={
                      <SessionContext.Provider value={ownedSession}>
                        <QueryClientProvider client={cache}>
                          <SpacesColumn />
                        </QueryClientProvider>
                      </SessionContext.Provider>
                    }>
                      <OwnedAccount key={`${storageGeneration}:${owner ?? "personal"}`} session={ownedSession} cache={cache} queries={queries} />
                    </AccountColumn>
                  </LocalStorageActions.Provider>
                </PresenceProvider>
              </SpacesColumnMemory.Provider>
              <DesktopRewindWindow />
            </DesktopRewindProvider>
          </Refusals.Provider>
        </AccountUnreadProvider>
      </ActiveOwnerProvider>
      </AccountRequestsContext.Provider>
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
function OwnedAccount({ session, cache, queries }: { session: Session; cache: QueryClient; queries: OwnerQueries }) {
  // Another device withdrew AI consent: the profile read shows the disclosure (contracts/client-protocol.md).
  useEffect(() => {
    session.api.onAiConsentRequired = () => void cache.invalidateQueries({ queryKey: ["/profile"] });
  }, [session.api, cache]);
  useEffect(
    () => () => {
      queries.suspend(cache);
      forgetSentFiles();
    },
    [session.api, cache, queries],
  );
  return (
    <SessionContext.Provider value={session}>
      <QueryClientProvider client={cache}>
        {!session.api.owner && window.impoDesktop && <DesktopRewindCache />}
        <AccountSync>
          <DriveUploadsProvider>
            <DriveWritingReconnect />
            <AccountRecovery>
              <ProfileGate />
            </AccountRecovery>
          </DriveUploadsProvider>
        </AccountSync>
      </QueryClientProvider>
    </SessionContext.Provider>
  );
}
type ClerkLogin = {
  identity: KeptLogin;
  clerk: ReturnType<typeof useClerk>;
  getToken: ReturnType<typeof personalSessionToken>;
  user: ReturnType<typeof useUser>["user"];
};

function SignedInAccount({ identity, login, awaitLogin, restoring, openPhone, clearLogin }: {
  identity: KeptLogin;
  login?: ClerkLogin;
  awaitLogin: () => Promise<ClerkLogin | undefined>;
  restoring: boolean;
  openPhone: () => void;
  clearLogin: (identity: KeptLogin) => void;
}) {
  const { account: userId, sessionId } = identity;
  const user = login?.user;
  // Only a verified number counts, as on iOS and Android.
  const verifiedPhones = user?.phoneNumbers.filter(
    (entry) => entry.verification.status === "verified",
  );
  const phone =
    verifiedPhones?.find((entry) => entry.id === user?.primaryPhoneNumberId)
      ?.phoneNumber ||
    verifiedPhones?.[0]?.phoneNumber ||
    "";
  const api = useMemo(() => new ImpoClient(userId, async (refresh) => {
    const current = await awaitLogin();
    if (!current || !matchesLogin(current.identity, identity)) return null;
    const token = await current.getToken(refresh).catch(() => null);
    if (!token || current.clerk.session?.id !== sessionId)
      throw new ApiError(t("client.couldNotReachImpoCheck"));
    return token;
  }), [userId, sessionId, awaitLogin]);
  const session: Session = useMemo(() => ({
    api,
    account: userId,
    email: user?.primaryEmailAddress?.emailAddress || phone,
    phone,
    firstName: user?.firstName?.trim() || "",
    signInName: signInDisplayName(user?.firstName, user?.lastName),
    addPhone: login ? openPhone : undefined,
    fixture: false,
    restoring,
    manageAccount: () => login?.clerk.openUserProfile({
      appearance: { elements: {
        avatarImageActionsUpload: { display: "none" },
        [user?.phoneNumbers.length ? "profileSectionPrimaryButton__phoneNumbers" : "profileSection__phoneNumbers"]: { display: "none" },
      } },
    }),
    signOut: async () => {
      api.close();
      clearLogin(identity);
    },
  }), [api, userId, user, phone, openPhone, login, restoring, clearLogin]);
  const clerkPhoto = user?.hasImage ? user.imageUrl : undefined;
  const [uploadedPhoto, setUploadedPhoto] = useState<{ url: string; previous?: string }>();
  const photoURL = uploadedPhoto && uploadedPhoto.previous === clerkPhoto ? uploadedPhoto.url : clerkPhoto;
  const sameLogin = () => login?.clerk.user?.id === userId && login?.clerk.session?.id === sessionId;
  const accountPhoto = user ? {
    url: photoURL,
    save: async (jpeg: Blob) => {
      if (!sameLogin()) throw new DOMException(undefined, "AbortError");
      const file = new File([jpeg], "avatar.jpg", { type: "image/jpeg" });
      const saved = await user.setProfileImage({ file });
      if (!sameLogin()) return;
      if (saved.publicUrl) setUploadedPhoto({ url: saved.publicUrl, previous: clerkPhoto });
      void user.reload().catch(() => undefined);
      void session.api.get("/contexts").catch(() => undefined);
    },
    remove: async () => {
      if (!sameLogin()) throw new DOMException(undefined, "AbortError");
      await user.setProfileImage({ file: null });
      if (!sameLogin()) return;
      setUploadedPhoto(undefined);
      void user.reload().catch(() => undefined);
      void session.api.get("/contexts").catch(() => undefined);
    },
  } : null;
  return (
    <AccountPhotoContext.Provider value={accountPhoto}>
      <Account key={`${userId}:${sessionId}`} session={session} />
    </AccountPhotoContext.Provider>
  );
}
/** Study launch cover: warm paper, frosted water, the original mark, wordmark and slogan. */
function LaunchCover() {
  const name = t("app.name");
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
        <p>{t("smartGroup.coverSlogan")}</p>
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
function EmailSignIn({ signingUp }: { signingUp: boolean }) {
  const clerk = useClerk();
  const chinese = chineseInterface(useInterfaceLanguage().language);
  useLayoutEffect(() => withoutPhone(clerk), [clerk]);
  useLayoutEffect(() => (chinese ? withoutGoogle(clerk) : undefined), [clerk, chinese]);
  return signingUp ? (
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
          <p className="welcome-slogan">{t("smartGroup.coverSlogan")}</p>
          <h1>{t("app.letSBegin")}</h1>
          <DeletionStatus />
          {join.state.waitingForSignIn && join.state.invite && (
            <VStack gap={2} width="100%" data-testid="join-waiting">
              <p className="lede">{t("app.joinSignIn", { group: join.state.invite.family.name })}</p>
            </VStack>
          )}
          {joinShown ? null : fixtureSignIn ? (
            <Button label={t("app.signAsBobSyntheticFixture")} variant="primary" width="100%" onClick={fixtureSignIn} />
          ) : email ? (
            <VStack gap={3} width="100%">
              <EmailSignIn signingUp={signingUp} />
              <Button
                label={t("app.useYourPhoneNumber")}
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
                <span>{t("app.or")}</span>
                <span className="rule" />
              </HStack>
              <SocialSignIn />
              <Button
                label={t("app.signWithEmail")}
                variant="ghost"
                width="100%"
                onClick={() => setEmail(true)}
              />
            </VStack>
          )}
          {join.state.waitingForSignIn && join.state.invite && (
            <Button
              label={t("app.backInvite")}
              variant="ghost"
              width="100%"
              onClick={() => join.update({ waitingForSignIn: false })}
            />
          )}
          {/* contracts/family-everyday.md, Invite codes: a code from a family invite, before any account exists. */}
          {!join.state.waitingForSignIn && (
            <VStack gap={1} width="100%" hAlign="center">
              <p className="muted">{t("smartGroup.coverInvite")}</p>
              <Button
                label={t("app.iHaveInviteCode")}
                variant="ghost"
                width="100%"
                onClick={() => join.start()}
              />
            </VStack>
          )}
          <p className="legal">
            {rich("app.legal", {
              terms: (text) => <a href="/terms/">{text}</a>,
              privacy: (text) => <a href="/privacy/">{text}</a>,
            })}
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
class ClerkLoadBoundary extends Component<{ retry: () => void; waiting: () => void; children: ReactNode }, { failed: boolean }> {
  state = { failed: false };
  private retryTimer?: number;

  static getDerivedStateFromError() { return { failed: true }; }

  componentDidCatch() {
    this.props.waiting();
    this.retryTimer = window.setTimeout(this.props.retry, 5000);
    window.addEventListener("online", this.props.retry, { once: true });
  }

  componentWillUnmount() {
    window.clearTimeout(this.retryTimer);
    window.removeEventListener("online", this.props.retry);
  }

  render() { return this.state.failed ? null : this.props.children; }
}

function ClerkRestore({ report, retry, waiting, binding, closeBinding, blockedSession }: {
  report: (login: ClerkLogin | null) => void;
  retry: () => void;
  waiting: () => void;
  binding: "prompt" | "settings" | undefined;
  closeBinding: () => void;
  blockedSession?: string;
}) {
  const { isLoaded, isSignedIn, userId, sessionId, getToken } = useAuth();
  const { user } = useUser();
  const clerk = useClerk();
  const token = useRef(getToken);
  token.current = getToken;
  const sessionToken = useMemo(() => personalSessionToken(clerk, (options) => token.current(options)), [clerk]);
  const [status, setStatus] = useState(clerk.status);
  const path = useLocation().pathname;
  useEffect(() => {
    clerk.on("status", setStatus, { notify: true });
    return () => clerk.off("status", setStatus);
  }, [clerk]);
  const decision = clerkRestoreDecision(isLoaded, status, isSignedIn ? userId : null, isSignedIn ? sessionId : null);
  useLayoutEffect(() => {
    if (decision === "signed-in" && userId && sessionId) {
      report({ identity: { account: userId, sessionId }, clerk, getToken: sessionToken, user });
    } else if (decision === "signed-out") report(null);
    else waiting();
  }, [decision, userId, sessionId, user, clerk, sessionToken, report, waiting]);
  useEffect(() => {
    if (decision !== "keep") return;
    const timer = window.setTimeout(retry, status === "error" ? 5000 : 30000);
    window.addEventListener("online", retry, { once: true });
    return () => {
      window.clearTimeout(timer);
      window.removeEventListener("online", retry);
    };
  }, [decision, status, retry]);
  if (decision === "keep") return isLoaded && sessionId === blockedSession && blockedSession ? <Login /> : null;
  if (!isSignedIn && path === ssoCallbackPath)
    return <AuthenticateWithRedirectCallback signInFallbackRedirectUrl="/app/" signUpFallbackRedirectUrl="/app/" />;
  if (!isSignedIn || sessionId === blockedSession) return <Login />;
  return binding ? <PhoneBindingDialog prompt={binding === "prompt"} onClose={closeBinding} /> : null;
}

function Auth({ provider }: { provider: (bridge: ReactNode, attempt: number) => ReactNode }) {
  const path = useLocation().pathname;
  const [kept, setKept] = useState(() => {
    if (["/sign-in", "/sign-up", ssoCallbackPath].includes(path)) return;
    const value = readKeptLogin(browserStorage());
    if (value && !readPendingSignOut(browserStorage(), value) && readSpaces(value.account, browserStorage()).ready) return value;
  });
  const [login, setLogin] = useState<ClerkLogin | null>();
  const current = useRef<ClerkLogin | null>(undefined);
  const waiters = useRef(new Set<(login: ClerkLogin | undefined) => void>());
  const [attempt, setAttempt] = useState(0);
  const [restoring, setRestoring] = useState(true);
  const [binding, setBinding] = useState<"prompt" | "settings">();
  const [held, hold] = useState(true);
  const prompted = useRef<string>(undefined);
  const signOutWork = useRef<PendingSignOut>(undefined);
  const [blockedSession, setBlockedSession] = useState<string>();
  const [remoteLogout, setRemoteLogout] = useState<ClerkLogin>();
  const revoking = useRef(new Set<string>());
  const join = useFamilyJoin();
  const closeLocalSession = useCallback((work: PendingSignOut) => {
    const store = browserStorage();
    signOutWork.current = work;
    if (current.current && matchesLogin(current.current.identity, work)) setRemoteLogout(current.current);
    if (store) void clearAccountStorage(work.account, store).catch(() => {});
    clearLocalPush(work.account);
    closeVoiceStandby();
    void window.impoDesktop?.disconnect(work.account).catch(() => {});
    setBlockedSession(work.sessionId);
    setBinding(undefined);
    setKept(undefined);
    current.current = null;
    for (const waiter of waiters.current) waiter(undefined);
    waiters.current.clear();
    writeKeptLogin(undefined, store);
    setLogin(null);
  }, []);
  const report = useCallback((value: ClerkLogin | null) => {
    if (value) {
      const localWork = signOutWork.current;
      const work = localWork && matchesLogin(localWork, value.identity) ? localWork : readPendingSignOut(browserStorage(), value.identity);
      if (work) {
        if (localWork !== work) closeLocalSession(work);
        setRemoteLogout(value);
        setRestoring(false);
        return;
      }
    }
    const outgoing = current.current?.identity ?? readKeptLogin(browserStorage());
    if (outgoing && outgoing.account !== value?.identity.account) {
      voiceRecordings.clear(outgoing.account);
      void Promise.allSettled([
        clearMessageSyncDatabase({ account: outgoing.account, base: "/api/v1" }),
        clearDownloads(outgoing.account, false),
        resetAccountChatStorage(outgoing.account),
      ]);
    }
    current.current = value;
    setRestoring(false);
    for (const waiter of waiters.current) waiter(value ?? undefined);
    waiters.current.clear();
    writeKeptLogin(value?.identity, browserStorage());
    setLogin(value);
  }, [closeLocalSession]);
  const clearLogin = useCallback((identity: KeptLogin) => {
    if (signOutWork.current && matchesLogin(signOutWork.current, identity)) return;
    const work = { ...identity, push: pendingPushRevocation(identity.account) };
    keepPendingSignOut(browserStorage(), work);
    closeLocalSession(work);
  }, [closeLocalSession]);
  useEffect(() => {
    const noticeSignOut = (event: StorageEvent) => {
      const identity = current.current?.identity ?? kept;
      if (!identity || event.key !== signOutKey(identity.sessionId) || event.newValue === null) return;
      const work = readPendingSignOut(browserStorage(), identity);
      if (work) closeLocalSession(work);
    };
    window.addEventListener("storage", noticeSignOut);
    return () => window.removeEventListener("storage", noticeSignOut);
  }, [kept, closeLocalSession]);
  useEffect(() => {
    if (!remoteLogout) return;
    const { identity, clerk, getToken } = remoteLogout;
    const { account, sessionId } = identity;
    const finish = async () => {
      if (!navigator.onLine || clerk.session?.id !== sessionId || revoking.current.has(sessionId)) return;
      const store = browserStorage();
      const work = readPendingSignOut(store, identity) ?? signOutWork.current;
      if (!work || !matchesLogin(work, identity)) return;
      revoking.current.add(sessionId);
      const logoutApi = new ImpoClient(account, async (refresh) => {
        if (clerk.session?.id !== sessionId) return null;
        const token = await getToken(refresh);
        return clerk.session?.id === sessionId ? token : null;
      });
      try {
        if (work.push) {
          await revokePush(logoutApi, work.push);
          keepPendingSignOut(store, identity);
          if (signOutWork.current && matchesLogin(signOutWork.current, identity)) signOutWork.current = identity;
        }
        await clerk.signOut({ sessionId });
        keepPendingSignOut(store, identity, true);
        setRemoteLogout((login) => login && matchesLogin(login.identity, identity) ? undefined : login);
      } catch {
        return;
      } finally {
        logoutApi.close();
        revoking.current.delete(sessionId);
      }
    };
    const retrySignOut = () => void finish();
    retrySignOut();
    const timer = window.setInterval(retrySignOut, 15000);
    window.addEventListener("online", retrySignOut);
    return () => {
      window.clearInterval(timer);
      window.removeEventListener("online", retrySignOut);
    };
  }, [remoteLogout]);
  const awaitLogin = useCallback(() => current.current !== undefined
    ? Promise.resolve(current.current ?? undefined)
    : new Promise<ClerkLogin | undefined>((resolve) => waiters.current.add(resolve)), []);
  const retry = useCallback(() => setAttempt((value) => value + 1), []);
  const waiting = useCallback(() => setRestoring(true), []);
  const openPhone = useCallback(() => setBinding("settings"), []);
  useEffect(() => {
    const user = login?.user;
    if (!login || !user || prompted.current === login.identity.sessionId) return;
    prompted.current = login.identity.sessionId;
    if (!user.phoneNumbers.some((entry) => entry.verification.status === "verified") && !user.unsafeMetadata[phonePromptSkippedKey])
      setBinding("prompt");
  }, [login]);
  const shownBinding = binding === "prompt" && (held || join.state.open) ? undefined : binding;
  const identity = login === null ? undefined : login?.identity ?? kept;
  return (
    <>
      <ClerkLoadBoundary key={attempt} retry={retry} waiting={waiting}>
        <Suspense fallback={null}>
          {provider(<ClerkRestore report={report} retry={retry} waiting={waiting} binding={shownBinding} blockedSession={blockedSession} closeBinding={() => setBinding(undefined)} />, attempt)}
        </Suspense>
      </ClerkLoadBoundary>
      {identity ? (
        <PromptsHeld.Provider value={!!shownBinding}>
          <HoldPhonePrompt.Provider value={hold}>
            <SignedInAccount identity={identity} login={login ?? undefined} awaitLogin={awaitLogin}
              restoring={restoring} openPhone={openPhone} clearLogin={clearLogin} />
          </HoldPhonePrompt.Provider>
        </PromptsHeld.Provider>
      ) : login === undefined ? <AppOpening label={t("app.gettingImpoReady")} /> : null}
    </>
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
        await clearAccountStorage(account, localStorage);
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
  const { language } = useInterfaceLanguage();
  const controls = controlMessages();
  const { appearance, resolved } = useAppearance();
  // A shared reply, Rewind or post opens without signing in (contracts/shares.md).
  const sharedId = shareIdOf(window.location.pathname);
  const AuthProvider = window.impoDesktop
    ? DesktopClerkProvider
    : ClerkProvider;
  return (
    <Boundary>
      <InternationalizationProvider locale={language} messages={controls.astryx}>
        <Theme theme={impoTheme} mode={appearance}>
          <style>{styles}</style>
          <style>{desktopStyles}</style>
          {macDesktop && <style>{macStyles}</style>}
          {macDesktop && <div className="mac-drag-strip" aria-hidden />}
          <BrowserRouter basename="/app">
            {sharedId ? (
              <SharePage id={sharedId} />
            ) : fixture ? (
              <Fixture />
            ) : (
              <FamilyJoinProvider>
              <Auth provider={(bridge, attempt) => (
                <AuthProvider key={attempt}
                  publishableKey={key}
                  localization={controls.clerk}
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
                  {bridge}
                </AuthProvider>
              )} />
              </FamilyJoinProvider>
            )}
          </BrowserRouter>
          <PerformanceOverlay />
          <StickerPrompts />
        </Theme>
      </InternationalizationProvider>
    </Boundary>
  );
}
