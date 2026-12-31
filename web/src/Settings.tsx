import { groupPermissions } from "./group-permissions";
import { deleteGameStorage } from "./mini-game-storage";
import { useOpenGroupRole } from "./FamilyContext";
import { debugFetch } from "./network-debug";
import { appLanguageChoices, interfaceLanguages, languageChoice } from "./i18n/languages";
import { acceptLanguage, selectLanguage, t } from "./i18n/runtime";
import { useInterfaceLanguage } from "./i18n/react";
import { ModelSettings } from "./ModelSettings";
import { modelSummary } from "./models";
import { BoostPage } from "./BoostPage";
import { AccountPlan } from "./AccountPlan";
import { StripePlan } from "./StripePlan";
import { DesktopAppUpdates, DesktopSettings, DesktopUpdateButton, useDesktopAppInfo, useDesktopUpdate } from "./Desktop";
import { AnalyticsSetting } from "./AnalyticsSetting";
import { AIDataSharingSetting } from "./AIConsent";
import { RewindAudioSetting } from "./RewindAudioChoice";
import { useAppearance } from "./appearance";
import { extensions } from "./extensions";
import { showDeletionOnSignOut } from "./account-deletion-notice";
import { useContext, useEffect, useRef, useState, type ReactNode } from "react";
import { useLocation, useNavigate } from "react-router";
import {
  Gauge,
  ChartPie,
  Crown,
  Globe,
  KeyRound,
  Contrast,
  Lock,
  CircleHelp,
  Info,
  ChevronRight,
  ArrowLeft,
  Smile,
  Link2,
  Plug,
  Bell,
  ShieldCheck,
  FileText,
  Folder,
  Download,
  Mail,
  MessageCircle,
  Smartphone,
  ArrowUpRight,
  Trash2,
  Wrench,
  Mic,
  Volume2,
  Check,
} from "lucide-react";
import type { LucideIcon } from "lucide-react";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import {
  VStack,
  HStack,
  Button,
  Loading,
  ErrorNotice,
  TextInput,
  Select,
  Switch,
  TopBar,
  Eyebrow,
  Text,
  SegmentedControl,
  SegmentedControlItem,
} from "./ui";
import {
  personalAgentName,
} from "./personal-agent";
import {
  AccountPhotoContext,
  useSession,
  useProfile,
  useApiQuery,
  useModelCatalog,
  usePersonalAPI,
  usePersonalProfile,
  savePersonalProfile,
} from "./session";
import type { Profile, SpeechInput, TodaySettings } from "./api/types";
import { validDisplayName } from "./display-name";

import { AvatarPhotoPicker } from "./AvatarPhotoPicker";
import { MobileDownloadDialog } from "./MobileDownloadDialog";
import { SharedLinks } from "./SharedLinks";
import { featureNames } from "./feature-names";
import { MemorySettings, CityForm } from "./AboutYou";
import { SavedLogins, savedLoginsDescription } from "./SavedLogins";
import { CustomInstructionsForm } from "./CustomInstructionsForm";
import { LanguageRegionForm } from "./LanguageRegionForm";
import { localeName } from "./language-region";
import { ProfileLinksEditor } from "./ProfileLinks";
import { circleTab, spaceSettingsRoute } from "./wide-navigation";
import { BookOpen } from "lucide-react";
import { useMediaQuery, wideLayoutQuery } from "./AppSidebar";
import {
  deletionSubscriptionTexts,
  settingsPanel,
  settingsParent,
  planTierLabel,
  spacePanels,
  spaceHeading,
  languageSummary,
  notificationSummary,
  speechInputChoices,
  speechInputFooter,
  speechInputSummary,
  type SettingsPanel,
} from "./settings-logic";
import { UsageSettings } from "./UsageSettings";
import { autoRead, useAutoRead } from "./auto-read";
import { stopReading } from "./read-aloud";
import { useBrowserLauncher } from "./PersonalBrowser";
import type { BrowserStatus } from "./api/browser";
import { ApiError } from "./api/client";
import { unsentMessages } from "./api/outbox";
import { keepBrowserAvailability } from "./spaces";
import { expiredCount, useConnectors } from "./connectors";
import { disablePush, enablePush, pushState } from "./push";
import { useNotificationPreferences } from "./notification-preferences";
import type { AlertCategory, PushSwitch } from "./push-logic";
import { FamilySettings } from "./FamilySettings";
import {
  PersonAvatar,
  useActiveFamilyName,
  useActiveOwner,
  useContexts,
} from "./FamilyContext";
import { familyEnabled, isFamilyOwnerDeletion } from "./family";
import { DebugSettings } from "./DebugSettings";
import { useDebugMode } from "./debug-mode";
import { useSavedFeedback } from "./use-saved-feedback";
import { StorageSettings } from "./StorageSettings";
import { macDesktop, useNativeConfirm } from "./desktop-chrome";

const appearanceLabels = { get system() { return t("common.system"); }, get light() { return t("settings.light"); }, get dark() { return t("settings.dark"); } };

const panelLabels = {
  get account() { return t("settings.account"); },
  get plan() { return t("settings.plan"); },
  get "plan-usage"() { return t("settings.usage"); },
  get agent() { return t("settings.agent"); },
  get instructions() { return t("personality.title"); },
  get model() { return t("settings.model"); },
  get boost() { return t("boost.title"); },
  get usage() { return t("settings.usage"); },
  get language() { return t("settings.languageRegion"); },
  get today() { return featureNames.moments; },
  get memory() { return t("settings.memory"); },
  get logins() { return t("settings.savedLogins"); },
  get shares() { return t("settings.sharedLinks"); },
  get notifications() { return t("settings.notifications"); },
  get privacy() { return t("settings.privacyAiData"); },
  get voice() { return t("settings.voiceInput"); },
  get family() { return t("spaceMore.groupInfo"); },
  get appearance() { return t("settings.appearance"); },
  get "device-language"() { return t("settings.deviceLanguage"); },
  get computer() { return t("settings.computerAccess"); },
  get storage() { return t("storage.title"); },
  get "app-updates"() { return t("appUpdates.title"); },
  get debug() { return t("settings.debug"); },
  get support() { return t("settings.helpSupport"); },
  get about() { return t("settings.aboutImpo"); },
  get "delete-account"() { return t("settings.deleteAccount"); },
} as const;

function SettingRow({
  title,
  detail,
  icon: Icon,
  onClick,
  selected = false,
}: {
  title: string;
  detail?: ReactNode;
  icon: LucideIcon;
  onClick: () => void;
  selected?: boolean;
}) {
  return (
    <Button
      label={title}
      variant="row"
      width="100%"
      className="settings-row"
      aria-current={selected ? "page" : undefined}
      onClick={onClick}
    >
      <HStack gap={3} vAlign="center" className="row-inner">
        <Icon className="row-icon" strokeWidth={1.5} />
        <VStack className="grow" gap={1}>
          <Text>{title}</Text>
          {detail && <small>{detail}</small>}
        </VStack>
        <ChevronRight className="row-chevron" />
      </HStack>
    </Button>
  );
}

const accountPanels: readonly string[] = ["account", "plan", "plan-usage", "notifications", "privacy",
  "voice", "family", "appearance", "device-language", "computer", "storage", "app-updates", "support", "about", "delete-account"];

export default function Settings({ spaceOnly = false, accountOnly = false, onLeave }: {
  spaceOnly?: boolean;
  accountOnly?: boolean;
  onLeave?: () => void;
}) {
  const profile = useProfile();
  const personal = usePersonalProfile();
  const { api, account, email, phone, addPhone, signOut, manageAccount } =
    useSession();
  const accountPhoto = useContext(AccountPhotoContext);
  const models = useModelCatalog(!accountOnly);
  const notifications = useNotificationPreferences();
  const [browserPush, setBrowserPush] = useState(() => pushState(api.account));
  const [desktopPush, setDesktopPush] = useState<boolean>();
  useEffect(() => {
    const update = () => setBrowserPush(pushState(api.account));
    update();
    window.addEventListener("focus", update);
    void window.impoDesktop?.notificationSupported?.().then(setDesktopPush).catch(() => {});
    return () => window.removeEventListener("focus", update);
  }, [api.account]);
  const familyName = useActiveFamilyName();
  const inFamily = !!api.owner;
  const { editsAgent } = groupPermissions(api.owner, useOpenGroupRole());
  const ownerSettings = !editsAgent && <p className="muted">{t("groupRules.ownerOnly")}</p>;
  const spaceName = inFamily ? (familyName ?? "Group") : undefined;
  const wide = useMediaQuery(wideLayoutQuery);
  const desktop = !!window.impoDesktop;
  const desktopUpdate = useDesktopUpdate();
  const { data: desktopAppInfo } = useDesktopAppInfo();
  const updateDetail = desktopUpdate?.version
    ? t("appUpdates.available", { version: desktopUpdate.version }) : desktopAppInfo?.version;
  const device = desktop ? t("settings.thisMac") : t("settings.thisBrowser");
  const notificationDevice = desktop ? (
    desktopPush === true ? t("settings.macAlertsAvailable") :
      desktopPush === false ? t("settings.macAlertsUnavailable") : undefined
  ) : t("settings.browserAlerts", { state: browserPush });
  const notificationDetail = [
    notifications.data ? notificationSummary(notifications.data, familyEnabled(profile.data)) :
      notifications.isError ? t("settings.unavailable") : t("settings.loading"),
    notificationDevice,
  ].filter(Boolean).join(" · ");
  const { appearance } = useAppearance();
  const { language } = useInterfaceLanguage();
  const location = useLocation();
  const navigate = useNavigate();
  const debug = useDebugMode();
  const requested = settingsPanel(location.hash, desktop, location.search);
  const previous = location.state?.fromPanel;
  const modelParent = previous === "family" ? previous : undefined;
  const boostParent = previous === "usage" || previous === "family" || previous === "model" ? previous : undefined;
  const active = requested && (!accountOnly || accountPanels.includes(requested)) ? requested : wide ? "account" : "";
  const search = new URLSearchParams(location.search);
  const familyTitle = search.get("received") === "1" ? t("spacesPage.invitations")
    : t(!accountOnly && search.get("create") === "1" ? "circle.create" : "spaceMore.groupInfo");
  const activeParent = (active === "model" && modelParent) || (active === "boost" && boostParent) || settingsParent(active, inFamily);
  const agentSettingsTitle = t(inFamily ? "spaceMore.groupAgentSettings" : "spaceMore.agentSettings");
  const browserLauncher = useBrowserLauncher();
  const browser = useQuery({
    queryKey: ["/browser"],
    queryFn: ({ signal }) => api.get<BrowserStatus>("/browser", signal),
    enabled: active === "agent",
    staleTime: 0,
  });
  const { owner, spaces, keep } = useActiveOwner();
  const browserRefused = browser.error instanceof ApiError && [401, 403].includes(browser.error.status);
  const verifiedBrowser = browserRefused ? false : browser.isSuccess ? browser.data?.enabled : undefined;
  const keptBrowser = owner ? spaces.families[owner.toLowerCase()]?.browserEnabled : spaces.personal?.browserEnabled;
  const browserAvailable = verifiedBrowser ?? browser.data?.enabled ?? keptBrowser;
  useEffect(() => {
    if (verifiedBrowser !== undefined) keep((state) => keepBrowserAvailability(state, owner, verifiedBrowser));
  }, [verifiedBrowser, keep, owner]);
  const expiredServices = expiredCount(useConnectors(!accountOnly).data);
  const readAloud = useAutoRead();
  const detailPane = useRef<HTMLDivElement>(null);
  const [phoneDownload, setPhoneDownload] = useState<{
    trigger: HTMLElement | null;
    locationKey: string;
    account: string;
  }>();
  const currentContext = useRef({ locationKey: location.key, account });
  currentContext.current = { locationKey: location.key, account };
  const phoneDownloadOpen =
    !!phoneDownload &&
    phoneDownload.locationKey === location.key &&
    phoneDownload.account === account;
  useEffect(() => setPhoneDownload(undefined), [location.key, account]);
  useEffect(
    () =>
      window.impoDesktop?.onOpenSettings?.(() => setPhoneDownload(undefined)),
    [],
  );
  useEffect(() => {
    detailPane.current?.scrollTo(0, 0);
    if (!wide)
      detailPane.current?.closest("#astryx-app-shell-main")?.scrollTo(0, 0);
  }, [active, wide]);
  useEffect(() => {
    if (!onLeave) return;
    const back = (event: KeyboardEvent) => {
      if (event.key !== "Escape" || event.defaultPrevented || event.isComposing) return;
      const covered = Array.from(document.querySelectorAll('[aria-modal="true"], dialog[open], [role="listbox"], [role="menu"]'))
        .some((element) => element.checkVisibility());
      if (covered) return;
      event.preventDefault();
      onLeave();
    };
    window.addEventListener("keydown", back);
    return () => window.removeEventListener("keydown", back);
  }, [onLeave]);
  function panelLocation(id: SettingsPanel | "") {
    const search = new URLSearchParams(location.search);
    search.delete("billing");
    return { ...location, search: search.toString(), hash: id ? `#${id}` : "" };
  }
  function selectPanel(id: SettingsPanel) {
    navigate(panelLocation(id), { replace: accountOnly, state: { fromPanel: active } });
  }
  function closePanel() {
    if ((active === "model" && modelParent) || (active === "boost" && boostParent)) return navigate(-1);
    if (spaceOnly) return leaveSettings();
    if (!accountOnly && activeParent && location.state?.fromPanel === activeParent) navigate(-1);
    else navigate(panelLocation(activeParent), { replace: true });
  }
  function leaveSettings() {
    if (accountOnly && onLeave) {
      navigate(panelLocation(""), { replace: true });
      onLeave();
      return;
    }
    if (((history.state as { idx?: number } | null)?.idx ?? 0) > 0)
      navigate(-1);
    else navigate("/");
  }
  function closePhoneDownload() {
    const opener = phoneDownload;
    setPhoneDownload(undefined);
    requestAnimationFrame(() => {
      if (
        opener?.trigger &&
        opener.locationKey === currentContext.current.locationKey &&
        opener.account === currentContext.current.account &&
        opener.trigger.checkVisibility()
      )
        opener.trigger.focus({ preventScroll: true });
    });
  }
  const row = (id: SettingsPanel, icon: LucideIcon, detail?: ReactNode) => (
    <SettingRow
      title={panelLabels[id]}
      detail={detail}
      icon={icon}
      selected={active === id || activeParent === id}
      onClick={() => selectPanel(id)}
    />
  );
  const panel = (id: SettingsPanel, content: ReactNode) => (!accountOnly || accountPanels.includes(id)) && (
    <VStack
      as="section"
      className="settings-panel"
      hidden={active !== id}
      aria-labelledby={`settings-${id}-title`}
      gap={6}
    >
      <VStack gap={2} className="page-heading">
        {((id === "model" && modelParent) || (id === "boost" && boostParent)) && wide && !spaceOnly && (
          <HStack><Button label={t("ui.back")} icon={<ArrowLeft />} isIconOnly variant="ghost" onClick={closePanel} /></HStack>
        )}
        <h2 className="page-title" id={`settings-${id}-title`}>
          {id === "agent" ? agentSettingsTitle : id === "family" ? familyTitle : panelLabels[id]}
        </h2>
        {(spacePanels as readonly string[]).includes(id) && (
          <Eyebrow>{spaceHeading(spaceName)}</Eyebrow>
        )}
      </VStack>
      {content}
    </VStack>
  );
  const group = (title: string, content: ReactNode, footer?: string) => (
    <VStack
      gap={3}
      as="section"
      aria-label={title}
    >
      <Eyebrow>{title}</Eyebrow>
      <VStack className="settings-list-group" gap={0}>
        {content}
      </VStack>
      {footer && <small className="settings-help">{footer}</small>}
    </VStack>
  );
  const accountName = personal.data?.displayName?.trim() || "Account";
  const personalPlan = personal.data?.plan;
  const languageDetail = profile.data ? languageSummary(profile.data.languages)
    : profile.error ? t("settings.unavailable") : t("settings.loading");
  const agent = personalAgentName();
  return (
    <>
      {(!wide || spaceOnly) && !circleTab(location.pathname, location.search, location.hash, inFamily) && <TopBar
        title={active === "family" ? familyTitle :
            active === "agent" ? agentSettingsTitle : !active ? t("app.settings") : panelLabels[active]}
        onBack={active ? closePanel : leaveSettings}
        trailing={null}
      />}
      <HStack className="settings-layout" gap={6} vAlign="start">
        <VStack
          as="nav"
          aria-label={t("app.settings")}
          className="settings-index"
          hidden={spaceOnly || (!wide && !!active)}
          gap={6}
        >
          {onLeave ? (
            <HStack gap={2} vAlign="center">
              <Button label={t("ui.back")} icon={<ArrowLeft />} isIconOnly variant="ghost" onClick={accountOnly ? leaveSettings : onLeave} />
              <h2 className="page-title">{t("app.settings")}</h2>
            </HStack>
          ) : <h2 className="page-title">{t("app.settings")}</h2>}
          <VStack className="settings-list-group" gap={0}>
            <Button
              label={t("settings.account")}
              variant="row"
              width="100%"
              className="settings-account-card"
              aria-current={active === "account" ? "page" : undefined}
              onClick={() => selectPanel("account")}
            >
              <HStack gap={3} vAlign="center" className="row-inner">
                <PersonAvatar name={accountName.slice(0, 1)} imageUrl={accountPhoto?.url} size={44} />
                <VStack className="grow" gap={1}>
                  <Text maxLines={1}>{accountName}</Text>
                  <small className="settings-email">{phone || email}</small>
                </VStack>
                <HStack className="settings-account-plan" gap={2} vAlign="center">
                  {personalPlan?.tier === "pro" && <span className="pro-badge">{t("settings.pro")}</span>}
                  <ChevronRight className="row-chevron" />
                </HStack>
              </HStack>
            </Button>
          </VStack>
          <VStack className="settings-list-group" gap={0}>
            <SettingRow
              title={t("settings.impoPro")}
              detail={planTierLabel(personalPlan)}
              icon={Crown}
              selected={active === "plan" || activeParent === "plan"}
              onClick={() => selectPanel("plan")}
            />
          </VStack>
          {group(
            t("settings.you"),
            <>
              {row(
                "notifications",
                Bell,
                notificationDetail,
              )}
              {row(
                "privacy",
                ShieldCheck,
                personal.isPending
                  ? t("settings.loading")
                  : personal.error
                    ? t("settings.unavailable")
                    : personal.data?.aiConsent
                      ? t("settings.allowed")
                      : t("settings.notAllowed"),
              )}
              {row(
                "voice",
                Mic,
                personal.data?.speechInput ? speechInputSummary(personal.data.speechInput) : undefined,
              )}
            </>,
            t("settings.yoursEverySpaceAllYour"),
          )}
          {group(
            device,
            <>
              {row("device-language", Globe, interfaceLanguages.find(({ tag }) => tag === language)?.name)}
              {row("appearance", Contrast, appearanceLabels[appearance])}
              <HStack className="settings-switch-row" gap={3} vAlign="center">
                <Volume2 className="row-icon" strokeWidth={1.5} aria-hidden="true" />
                <Switch label={t("autoReadSwitch.readRepliesAloud")} value={readAloud} width="100%"
                  labelPosition="start" labelSpacing="spread" onChange={(enabled) => {
                    autoRead.setEnabled(enabled);
                    if (!enabled) stopReading();
                  }} />
              </HStack>
              {desktop && row("computer", Lock)}
              {row("storage", Folder)}
              {desktop && row("app-updates", Download, updateDetail)}
            </>,
            t("settings.deviceScope", { device: desktop ? 'mac' : 'browser' }),
          )}
          {group(
            t("settings.help"),
            <>
              {row("support", CircleHelp)}
              {row("about", Info, t("settings.appsPolicies"))}
            </>,
          )}
          <VStack className="settings-list-group" gap={0}>
            <InlineConfirm
              label={t("settings.signOut")}
              title={t("settings.signOutImpo")}
              description={t("settings.signOutDetail", { device: desktop ? 'mac' : 'browser' })}
              loses={() => {
                const count = unsentMessages(account, localStorage);
                return count ? t("settings.signOutUnsent", { count }) : undefined;
              }}
              destructive
              action={signOut}
            />
          </VStack>
          <WebVersionLine />
          <DesktopUpdateButton versionOnly />
        </VStack>
        <VStack
          className="settings-detail"
          ref={detailPane}
          hidden={!wide && !active}
          gap={6}
        >
          {panel(
            "account",
            personal.isPending ? (
              <Loading />
            ) : personal.error || !personal.data ? (
              <ErrorNotice
                error={personal.error}
                retry={() => void personal.refetch()}
              />
            ) : (
              <VStack gap={6}>
                {accountPhoto && (
                  <VStack className="settings-group" gap={3}>
                    <Eyebrow>{t("avatarCrop.yourPhoto")}</Eyebrow>
                    <HStack gap={3} vAlign="center" wrap="wrap">
                      <AvatarPhotoPicker onSave={accountPhoto.save}
                        picture={<PersonAvatar name={accountName} imageUrl={accountPhoto.url} size={52} />} />
                      {accountPhoto.url && <RemovePhotoButton remove={accountPhoto.remove} />}
                    </HStack>
                  </VStack>
                )}
                <PersonalNameForm key={account} profile={personal.data} />
                <VStack className="settings-group" gap={4}>
                  <Eyebrow>{t("settings.signSecurity")}</Eyebrow>
                  <p className="settings-email">{email}</p>
                  {phone && phone !== email && <p>{phone}</p>}
                  <HStack gap={2} wrap="wrap">
                    {!phone && addPhone && (
                      <Button
                        label={t("settings.addPhoneNumber")}
                        variant="secondary"
                        onClick={addPhone}
                      />
                    )}
                    <Button
                      label={t("settings.manageSignSecurity")}
                      variant="secondary"
                      onClick={manageAccount}
                    />
                  </HStack>
                </VStack>
                {!accountOnly && (
                  <VStack className="settings-group" gap={3}>
                    <Eyebrow>{t("settings.publicProfileLinks")}</Eyebrow>
                    <ProfileLinksEditor
                      profile={personal.data}
                      includeName={false}
                    />
                  </VStack>
                )}
                <Button
                  label={t("settings.deleteAccount")}
                  variant="secondary"
                  className="settings-signout"
                  onClick={() => selectPanel("delete-account")}
                />
              </VStack>
            ),
          )}
          {panel("plan", active === "plan" ? (
            <>
              <VStack className="settings-group" gap={4}>
                <AccountPlan plan={personalPlan} />
              </VStack>
              <VStack className="settings-list-group" gap={0}>
                <SettingRow title={t("settings.usage")} detail={t("usageSettings.thisWeek")} icon={ChartPie}
                  onClick={() => selectPanel("plan-usage")} />
              </VStack>
            </>
          ) : null)}
          {panel("plan-usage", active === "plan-usage" ? <UsageSettings account openBoost={() => selectPanel("boost")}
            openPlan={() => selectPanel("plan")} /> : null)}
          {panel(
            "agent",
            active === "agent" ? <VStack gap={5}>
              <VStack className="settings-list-group" gap={0}>{row("memory", BookOpen)}</VStack>
              {inFamily && <p className="muted">{t("groupRules.ownerOnly")}</p>}
              <VStack className="settings-list-group" gap={0}>
                {row("language", Globe, languageDetail)}
              </VStack>
              <VStack className="settings-list-group" gap={0}>
                {row("model", Gauge, modelSummary(profile.data, models.data))}
                {row("instructions", Smile)}
              </VStack>
              <VStack className="settings-list-group" gap={0}>
                <SettingRow title={t("app.connections")} icon={Plug}
                  detail={expiredServices > 0 ? <span className="unread-count">{expiredServices}</span> : undefined}
                  onClick={() => navigate("/connections")} />
                {browserAvailable && browserLauncher && <SettingRow title={t("spaceMore.browser")} icon={Globe} onClick={browserLauncher} />}
                {row("logins", KeyRound)}
                {row("usage", ChartPie)}
                {!inFamily && row("shares", Link2)}
              </VStack>
            </VStack> : null,
          )}
          {panel("instructions", active === "instructions" && (profile.data
            ? <CustomInstructionsForm key={api.scope} profile={profile.data} editable={editsAgent} />
            : profile.isPending ? <Loading /> : <ErrorNotice error={profile.error} retry={() => void profile.refetch()} />))}
          {panel("model", active === "model" ? <ModelSettings key={api.scope} openBoost={() => selectPanel("boost")} /> : null)}
          {panel("boost", active === "boost" ? <BoostPage key={api.scope} openPlan={() => selectPanel("plan")} /> : null)}
          {panel(
            "usage",
            active === "usage" ? (
              <UsageSettings openBoost={() => selectPanel("boost")} openPlan={() => selectPanel("plan")} />
            ) : null,
          )}
          {panel(
            "language",
            profile.isPending ? (
              <Loading />
            ) : !profile.data ? (
              <ErrorNotice
                error={profile.error}
                retry={() => void profile.refetch()}
              />
            ) : !editsAgent ? (
              <VStack gap={2}>
                <p className="muted">{t("groupRules.language")}</p>
                <Eyebrow>{t("settings.agentLanguage")}</Eyebrow>
                <Text>{languageSummary(profile.data.languages?.slice(0, 1))}</Text>
                <Eyebrow>{t("languageRegionForm.alsoSpeak")}</Eyebrow>
                <Text>{languageSummary(profile.data.languages?.slice(1))}</Text>
                <Eyebrow>{t("languageRegionForm.regionFormat")}</Eyebrow>
                <Text>{profile.data.locale ? localeName(profile.data.locale) : t("settingsLogic.notSet")}</Text>
                <Eyebrow>{t("languageRegionForm.timeZone")}</Eyebrow>
                <Text>{profile.data.timeZone || t("settingsLogic.notSet")}</Text>
                <Eyebrow>{t("aboutYou.city")}</Eyebrow>
                <Text>{[profile.data.location?.city, profile.data.location?.country].filter(Boolean).join(", ") || t("settingsLogic.notSet")}</Text>
              </VStack>
            ) : (
              <VStack gap={6}>
                <>{inFamily && <p className="muted">{t("groupRules.language")}</p>}<LanguageRegionForm key={api.scope} profile={profile.data} /></>
                <CityForm
                  key={api.scope}
                  profile={profile.data}
                  agent={agent}
                />
              </VStack>
            ),
          )}
          {panel("today", <>{ownerSettings}<FeedSettings editable={editsAgent} /></>)}
          {panel("memory", active === "memory" ? <MemorySettings /> : null)}
          {panel(
            "logins",
            active === "logins" ? (
              <VStack gap={4}>
                <p className="muted settings-help">{savedLoginsDescription()}</p>
                <SavedLogins />
              </VStack>
            ) : null,
          )}
          {panel("shares", <SharedLinks active={active === "shares"} />)}
          {panel("notifications", active === "notifications" && <NotificationSettings
            device={notificationDevice} browserPush={browserPush} setBrowserPush={setBrowserPush} />)}
          {panel(
            "privacy",
            <>
              <AIDataSharingSetting />
              <RewindAudioSetting />
              <VStack className="settings-group" gap={0}>
                <AnalyticsSetting compact />
              </VStack>
            </>,
          )}
          {panel("voice", <SpeechInputSetting />)}
          {panel("family", active === "family" ? <FamilySettings accountOnly={accountOnly}
            openBoost={inFamily && !accountOnly ? () => selectPanel("boost") : undefined} /> : null)}
          {panel("appearance", <ThemeChoices />)}
          {panel("device-language", <DeviceLanguageChoices />)}
          {desktop && panel("computer", <DesktopSettings />)}
          {panel("storage", <StorageSettings />)}
          {desktop && panel("app-updates", active === "app-updates" ? <DesktopAppUpdates update={desktopUpdate} /> : null)}
          {panel("debug", <DebugSettings />)}
          {panel(
            "support",
            <VStack className="settings-group" gap={4}>
              <LinkRow
                title={t("settings.contactSupport")}
                icon={Mail}
                href="mailto:info@impo.ai"
                detail="info@impo.ai"
              />
              <LinkRow
                title={t("settings.discordSupport")}
                icon={MessageCircle}
                href="https://discord.gg/84ZYn3xcGV"
                detail={t("settings.getHelpFromImpoCommunity")}
              />
            </VStack>,
          )}
          {panel(
            "about",
            <VStack gap={5}>
              <VStack className="settings-group" gap={2}>
              <Eyebrow>{t("settings.otherDevices")}</Eyebrow>
              <SettingRow
                title={t("settings.impoYourPhone")}
                icon={Smartphone}
                onClick={() =>
                  setPhoneDownload({
                    trigger: document.activeElement as HTMLElement | null,
                    locationKey: location.key,
                    account,
                  })
                }
              />
              <DesktopUpdateButton />
              </VStack>
              <VStack className="settings-group" gap={2}>
              <Eyebrow>{t("settings.policies")}</Eyebrow>
              <LinkRow
                title={t("settings.privacyPolicy")}
                icon={ShieldCheck}
                href="/privacy/"
              />
              <LinkRow
                title={t("settings.termsService")}
                icon={FileText}
                href="/terms/"
              />
              </VStack>
              <VStack className="settings-group" gap={2}>
              <Eyebrow>{t("settings.openSourceNotices")}</Eyebrow>
              <LinkRow
                title={t("settings.openSourceNotices")}
                icon={FileText}
                href="/app/licenses/third-party-notices.md"
              />
              <LinkRow
                title={t("settings.modelMakerNotices")}
                icon={FileText}
                href="/app/assets/model-makers/NOTICE.txt"
              />
              <LinkRow
                title={t("settings.impoLicense")}
                icon={FileText}
                href="/app/licenses/impo.txt"
              />
              <LinkRow
                title={t("settings.generatedUiNotices")}
                icon={FileText}
                href="/app/licenses/agenui-web.txt"
              />
              <LinkRow
                title={t("settings.taskListLicense")}
                icon={FileText}
                href="/app/licenses/react-virtuoso.txt"
              />
              <LinkRow
                title={t("settings.stickerNotices")}
                icon={FileText}
                href="/app/licenses/stickers.txt"
              />
              {desktop && (
                <>
                  <LinkRow
                    title={t("settings.desktopLicenseGpl30")}
                    icon={FileText}
                    href="/app/licenses/desktop-gpl-3.0.txt"
                  />
                  <LinkRow
                    title={t("settings.desktopNotices")}
                    icon={FileText}
                    href="/app/licenses/desktop-notice.txt"
                  />
                </>
              )}
              </VStack>
              <WebVersionLine />
              {active === "about" && extensions.settingsRows.map((SettingsRow, i) => <SettingsRow key={i} />)}
              {row("debug", Wrench, debug ? t("settings.label") : t("settings.off"))}
            </VStack>,
          )}
          {panel(
            "delete-account",
            active === "delete-account" ? (
              <DeleteAccount close={() => selectPanel("account")} />
            ) : null,
          )}
        </VStack>
      </HStack>
      {phoneDownloadOpen && (
        <MobileDownloadDialog onClose={closePhoneDownload} />
      )}
    </>
  );
}

function PersonalNameForm({ profile }: { profile: Profile }) {
  const api = usePersonalAPI();
  const cache = useQueryClient();
  const [name, setName] = useState(profile.displayName ?? "");
  const [busy, setBusy] = useState(false);
  const [saved, setSaved] = useSavedFeedback();
  const [error, setError] = useState<unknown>();
  const displayName = validDisplayName(name);
  return (
    <VStack className="settings-group" gap={3}>
      <TextInput
        label={t("settings.yourName")}
        value={name}
        onChange={(value) => {
          setName(value);
          setSaved(false);
        }}
        isDisabled={busy}
        width="100%"
      />
      {!!error && <ErrorNotice error={error} />}
      <Button
        label={t("settings.save")}
        variant="primary"
        isLoading={busy}
        isDisabled={!displayName}
        onClick={async () => {
          if (!displayName || busy) return;
          setBusy(true);
          setError(undefined);
          setSaved(false);
          try {
            await savePersonalProfile(api, cache, { displayName });
            setSaved(true);
          } catch (cause) {
            setError(cause);
          } finally {
            setBusy(false);
          }
        }}
      />
      {saved && (
        <p key={saved} role="status" className="muted saved-feedback">
          {t("settings.saved")}
        </p>
      )}
    </VStack>
  );
}

declare const __IMPO_WEB_BUILD__: string;
declare const __IMPO_WEB_VERSION__: string;

function WebVersionLine() {
  if (window.impoDesktop) return null;
  return (
    <p className="muted" data-testid="settings-version">
      {t("settings.version", { product: t("app.name"), version: __IMPO_WEB_VERSION__, build: __IMPO_WEB_BUILD__ })}
    </p>
  );
}

/** Study row for a page outside the app: opens in a new tab with an outward arrow. */
function LinkRow({
  title,
  detail,
  icon: Icon,
  href,
}: {
  title: string;
  detail?: string;
  icon: typeof Mail;
  href: string;
}) {
  return (
    <Button
      label={title}
      className="settings-link-row"
      variant="row"
      href={href}
      target={href.startsWith("mailto:") ? undefined : "_blank"}
      rel="noreferrer"
      width="100%"
    >
      <HStack gap={3} vAlign="center" className="row-inner">
        <Icon className="row-icon" strokeWidth={1.5} />
        <VStack className="grow" gap={1}>
          <Text>{title}</Text>
          {detail && <small>{detail}</small>}
        </VStack>
        <ArrowUpRight className="row-chevron" strokeWidth={1.5} />
      </HStack>
    </Button>
  );
}


function SpeechInputSetting() {
  const api = usePersonalAPI();
  const cache = useQueryClient();
  const personal = usePersonalProfile();
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>();
  const mounted = useRef(true);
  useEffect(() => {
    mounted.current = true;
    return () => {
      mounted.current = false;
    };
  }, []);
  if (personal.isPending) return <Loading />;
  if (!personal.data?.speechInput)
    return (
      <ErrorNotice
        error={personal.error ?? new Error(t("settings.voiceInputSettingsAreUnavailable"))}
        retry={() => void personal.refetch()}
      />
    );
  async function choose(speechInput: SpeechInput) {
    if (busy || speechInput === personal.data?.speechInput) return;
    setBusy(true);
    setError(undefined);
    try {
      await savePersonalProfile(api, cache, { speechInput });
    } catch (cause) {
      if (mounted.current) setError(cause);
    } finally {
      if (mounted.current) setBusy(false);
    }
  }
  return (
    <VStack gap={3}>
      <VStack className="settings-list-group" gap={0} role="radiogroup" aria-label={t("settings.voiceInput")}>
        {speechInputChoices.map((choice) => {
          const chosen = choice.value === personal.data?.speechInput;
          return <Button key={choice.value} label={choice.label} variant="row" width="100%" className="settings-row"
            role="radio" aria-checked={chosen} isDisabled={busy} onClick={() => void choose(choice.value)}>
            <HStack gap={3} vAlign="center" className="row-inner">
              <Text className="grow">{choice.label}</Text>
              {chosen && <Check className="settings-check" aria-hidden="true" />}
            </HStack>
          </Button>;
        })}
      </VStack>
      {!!error && <ErrorNotice error={error} />}
      <p className="muted settings-help">{speechInputFooter()}</p>
    </VStack>
  );
}

function DeviceLanguageChoices() {
  const { choice } = useInterfaceLanguage();
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>();
  return (
    <VStack gap={3}>
      <Select
        label={t("settings.deviceLanguage")}
        description={t("settings.deviceLanguage.description")}
        value={appLanguageChoices.some(({ tag }) => tag === choice) ? choice : "system"}
        width="100%"
        isDisabled={busy}
        options={[
          { value: "system", label: t("common.system") },
          ...appLanguageChoices.map(({ tag, name }) => ({ value: tag, label: name })),
        ]}
        onChange={(value) => {
          setBusy(true);
          setError(undefined);
          void selectLanguage(languageChoice(value))
            .catch(() => setError(t("desktop.startError.Unavailable")))
            .finally(() => setBusy(false));
        }}
      />
      {!!error && <ErrorNotice error={error} />}
    </VStack>
  );
}

function ThemeChoices() {
  const { appearance, setAppearance } = useAppearance();
  return (
    <VStack gap={3}>
      <SegmentedControl label={t("settings.theme")} value={appearance} layout="fill"
        onChange={(value) => setAppearance(value as typeof appearance)} aria-describedby="settings-system-description">
        {(["system", "light", "dark"] as const).map((value) =>
          <SegmentedControlItem key={value} value={value} label={appearanceLabels[value]} />)}
      </SegmentedControl>
      <p className="muted settings-help" id="settings-system-description">
        {t("settings.chooseLookThisDeviceSystem")}
      </p>
    </VStack>
  );
}

// Keep confirmations in the settings pane instead of stacking modal dialogs.
function InlineConfirm({
  label,
  title,
  description,
  loses,
  action,
  destructive = false,
}: {
  label: string;
  title: string;
  description: string;
  loses?: () => string | undefined;
  action: () => Promise<unknown>;
  destructive?: boolean;
}) {
  const [open, setOpen] = useState(false);
  const [loss, setLoss] = useState<string>();
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>();
  useNativeConfirm(open && macDesktop, { title, detail: loss ? `${description}\n\n${loss}` : description, confirm: label }, action, () => setOpen(false));
  return (
    <VStack gap={3}>
      {!open || macDesktop ? (
        <Button
          label={label}
          variant={destructive ? "ghost" : "secondary"}
          width="100%"
          className={`settings-action${destructive ? " settings-signout fills-width" : ""}`}
          onClick={() => {
            setLoss(loses?.());
            setOpen(true);
          }}
        />
      ) : (
        <VStack
          gap={3}
          role="group"
          aria-label={title}
          className="settings-confirm"
          padding={4}
        >
          <h3>{title}</h3>
          <p className="muted">{description}</p>
          {!!loss && <p className="status attention" role="alert">{loss}</p>}
          {!!error && <ErrorNotice error={error} />}
          <HStack gap={2} wrap="wrap">
            <Button
              label={t("settings.cancel")}
              isDisabled={busy}
              onClick={() => {
                setOpen(false);
                setError(undefined);
              }}
            />
            <Button
              label={label}
              variant="destructive"
              isLoading={busy}
              onClick={async () => {
                setBusy(true);
                setError(undefined);
                try {
                  await action();
                  setOpen(false);
                } catch (e) {
                  setError(e);
                } finally {
                  setBusy(false);
                }
              }}
            />
          </HStack>
        </VStack>
      )}
    </VStack>
  );
}
function RemovePhotoButton({ remove }: { remove: () => Promise<void> }) {
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>();
  return <>
    <Button label={t("avatarCrop.removePhoto")} variant="ghost" icon={<Trash2 />} isLoading={busy} className="settings-remove-photo"
      onClick={() => {
        setBusy(true);
        setError(undefined);
        void remove().catch((cause) => { if (!(cause instanceof DOMException && cause.name === "AbortError")) setError(cause); })
          .finally(() => setBusy(false));
      }} />
    {!!error && <ErrorNotice error={error} />}
  </>;
}
function FeedSettings({ editable }: { editable: boolean }) {
  const { api } = useSession();
  const q = useApiQuery<{ settings: TodaySettings | null }>("/today/settings");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>();
  if (q.isPending) return <Loading />;
  if (!q.data)
    return <ErrorNotice error={q.error} retry={() => void q.refetch()} />;
  return (
    <VStack gap={6}>
      <VStack className="settings-group" gap={3}>
        <Switch
          label={t("settings.suggestionsMoments", { moments: featureNames.moments })}
          labelPosition="start"
          labelSpacing="spread"
          width="100%"
          value={q.data.settings?.enabled ?? true}
          isDisabled={busy || !editable}
          onChange={async (enabled) => {
            if (busy || !editable) return;
            setBusy(true);
            setError(undefined);
            try {
              await api.mutate("/today/settings", { enabled }, "PUT");
              await q.refetch();
            } catch (cause) {
              setError(cause);
            } finally {
              setBusy(false);
            }
          }}
        />
        {busy && (
          <p role="status" className="muted">
            {t("languageRegionForm.saving")}
          </p>
        )}
        {!!error && <ErrorNotice error={error} />}
        <p className="muted settings-help">
          {t("settings.impoChecksYourCalendarMail")}
        </p>
      </VStack>
      {editable && <VStack className="settings-group" gap={4}>
        <Eyebrow>{t("settings.hiddenSuggestions")}</Eyebrow>
        <InlineConfirm
          label={t("settings.restoreHiddenSuggestions")}
          title={t("settings.restoreHiddenSuggestions2")}
          description={t("settings.dismissedSnoozedTopicsMayAppear", { moments: featureNames.moments })}
          action={() => api.mutate("/today/topics/reset")}
        />
        <p className="muted settings-help">
          {t("settings.managePushAlertsNotifications")}
        </p>
      </VStack>}
    </VStack>
  );
}
function NotificationSettings({ device, browserPush, setBrowserPush }: {
  device?: string;
  browserPush: PushSwitch;
  setBrowserPush: (value: PushSwitch) => void;
}) {
  const familyGate = familyEnabled(useProfile().data);
  const q = useNotificationPreferences();
  const categories: [AlertCategory, string][] = [
    ["chat", t("settings.mainChatReplies")],
    ["tasks", t("settings.taskReplies")],
    ["brief", featureNames.moments],
    ["scheduledTasks", t("app.triggers")],
    ["reminders", t("settings.reminders")],
    ["gadgets", t("settings.sharedGadgets")],
  ];
  if (familyGate && q.data?.family !== undefined) categories.push(["family", t("settings.group")]);
  return (
    <VStack gap={6}>
      <VStack className="settings-group" gap={3}>
      <Eyebrow>{t("settings.notifyMeAbout")}</Eyebrow>
      {q.isPending ? (
        <Loading />
      ) : !q.data ? (
        <ErrorNotice error={q.error} retry={() => void q.refetch()} />
      ) : (
        categories.map(([key, label]) => (
          <Switch
            key={key}
            label={label}
            labelPosition="start"
            labelSpacing="spread"
            width="100%"
            value={q.data?.[key] === true}
            onChange={(checked) => q.set(key, checked)}
          />
        ))
      )}
      </VStack>
      {!!q.syncError && <ErrorNotice error={q.syncError} retry={q.retry} />}
      {q.waiting && <p role="status" className="muted">{t("settings.notificationChangesPending")}</p>}
      {window.impoDesktop
        ? device && <p className="muted">{device}. {t("settings.macAlertsSystemSettings")}</p>
        : <BrowserPushSwitch state={browserPush} setState={setBrowserPush} />}
      <p className="muted settings-help">
        {t("settings.thesePreferencesSyncAcrossYour")}
        {" "}
        {window.impoDesktop
          ? t("settings.whileImpoOpenThisMac")
          : t("settings.alertsAreDeliveredYourRegistered")}
      </p>
    </VStack>
  );
}
function BrowserPushSwitch({ state, setState }: { state: PushSwitch; setState: (value: PushSwitch) => void }) {
  const { api } = useSession();
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>();
  if (state === "unsupported") return null;
  return (
    <VStack gap={2}>
      <Eyebrow>{t("settings.thisBrowser")}</Eyebrow>
      <Switch
        label={t("settings.notificationsThisBrowser")}
        labelPosition="start"
        labelSpacing="spread"
        width="100%"
        value={state === "on"}
        isDisabled={busy || state === "blocked"}
        onChange={async (checked) => {
          setBusy(true);
          setError(undefined);
          try {
            setState(
              checked
                ? await enablePush(api)
                : await disablePush(api),
            );
          } catch (e) {
            setError(e);
            setState(pushState(api.account));
          } finally {
            setBusy(false);
          }
        }}
      />
      {state === "blocked" && (
        <p className="muted settings-help">
          {t("settings.notificationsAreBlockedThisSite")}
        </p>
      )}
      {!!error && <ErrorNotice error={error} />}
    </VStack>
  );
}
interface Challenge {
  challengeId: string;
  token: string;
  expiresAt: string;
}
interface DeletionReceipt {
  requestId: string;
  receiptToken?: string;
  status: string;
  appleManualRevocationRequired: boolean;
}

function DeleteAccount({ close }: { close: () => void }) {
  const { api, account, signOut } = useSession();
  const { data: profile } = usePersonalProfile();
  const { spaces, switchTo } = useActiveOwner();
  const contexts = useContexts().data?.contexts;
  const ownedGroup = contexts
    ? contexts.find((item) => item.kind === "family" && item.role === "owner")?.ownerId
    : Object.entries(spaces.families).find(([, family]) => family.role === "owner")?.[0];
  const navigate = useNavigate();
  const [challenge, setChallenge] = useState<Challenge>();
  const [text, setText] = useState("");
  const [error, setError] = useState<unknown>();
  const [busy, setBusy] = useState(false);
  const subscriptionTexts = deletionSubscriptionTexts(profile?.plan, !!profile);
  async function remove() {
    if (text !== "DELETE" || !challenge) return;
    setBusy(true);
    setError(undefined);
    const body = {
      challengeId: challenge.challengeId,
      token: challenge.token,
      confirmation: "DELETE",
    };
    const key = `impo:deletion:${encodeURIComponent(account)}`;
    try {
      if (window.impoDesktop?.platform === "darwin")
        await window.impoDesktop.prepareRewindErasure?.({ account, challengeId: challenge.challengeId });
      localStorage.setItem(key, JSON.stringify({ ...body, confirmed: true }));
      let result: DeletionReceipt;
      try {
        result = await api.mutate("/account", body, "DELETE");
      } catch (e) {
        const response = await debugFetch(
          `/api/v1/account/deletions/${challenge.challengeId}`,
          {
            headers: { ...acceptLanguage(), Authorization: `Bearer ${challenge.token}` },
            credentials: "omit",
            cache: "no-store",
          },
        );
        if (!response.ok) throw e;
        result = await response.json();
      }
      if (window.impoDesktop?.platform === "darwin") await window.impoDesktop.eraseDeletedAccountRewinds?.({ account, challengeId: challenge.challengeId });
      localStorage.removeItem(key);
      await deleteGameStorage(account);
      if (api.controller.signal.aborted) return;
      showDeletionOnSignOut({ ...result, receiptToken: result.receiptToken || challenge.token });
      await signOut();
    } catch (e) {
      setError(e);
    } finally {
      setBusy(false);
    }
  }
  return (
    <VStack
      as="section"
      className="confirmation"
      gap={5}
      aria-labelledby="settings-delete-account-title"
    >
      <Trash2 className="confirmation-icon" strokeWidth={1.5} />
      <h2 id="settings-delete-account-title">
        {challenge ? t("settings.oneFinalConfirmation") : t("settings.deleteYourAccount")}
      </h2>
      <p className="muted">
        {t("settings.thisPermanentlyDeletesYourChats")}
      </p>
      <p className="muted">
        {t("settings.youWillBeSignedOut")}
      </p>
      {subscriptionTexts.map((text) => <Text key={text} type="supporting">{text}</Text>)}
      {!challenge && profile?.plan?.tier === "pro" && profile.plan.store &&
        <StripePlan plan={profile.plan} showDetails />}
      {ownedGroup ? (
        <VStack gap={3} className="notice">
          <p>{t("settings.transferOrDeleteGroup")}</p>
          <Button label={t("settings.openGroupSettings")} variant="secondary" onClick={() => {
            switchTo(ownedGroup);
            navigate(spaceSettingsRoute("family"));
          }} />
        </VStack>
      ) : !challenge ? (
        <Button
          label={t("settings.continue")}
          variant="primary"
          width="100%"
          className="settings-action"
          clickAction={async () => {
            try {
              setChallenge(await api.mutate("/account/deletion-challenge"));
            } catch (e) {
              setError(e);
            }
          }}
        />
      ) : (
        <>
          <TextInput
            label={t("settings.typeDeleteConfirm")}
            width="100%"
            value={text}
            onChange={setText}
          />
          <Button
            label={t("settings.permanentlyDeleteAccount")}
            variant="destructive"
            width="100%"
            className="settings-action"
            isLoading={busy}
            isDisabled={text !== "DELETE"}
            onClick={() => void remove()}
          />
        </>
      )}
      {isFamilyOwnerDeletion(error) ? (
        <VStack gap={3} role="alert" className="notice error">
          <p>
            {error instanceof Error && error.message
              ? error.message
              : t("family.youOwnGroupDeleteSettings")}
          </p>
          <Button
            label={t("settings.openGroupSettings")}
            variant="secondary"
            onClick={() => navigate(spaceSettingsRoute("family"))}
          />
        </VStack>
      ) : (
        !!error && <ErrorNotice error={error} />
      )}
      <Button
        label={t("settings.cancel")}
        variant="ghost"
        width="100%"
        className="settings-action"
        isDisabled={busy}
        onClick={close}
      />
    </VStack>
  );
}
