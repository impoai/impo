import { ModelSettings } from "./ModelSettings";
import { modelSummary, type ModelCatalog } from "./models";
import { StripePlan } from "./StripePlan";
import { DesktopSettings, DesktopUpdateButton } from "./Desktop";
import {
  AnalyticsSetting,
  usageAnalyticsDescription,
} from "./AnalyticsSetting";
import { AIDataSharingSetting } from "./AIConsent";
import { useAppearance } from "./appearance";
import { extensions } from "./extensions";
import { useEffect, useRef, useState, type ReactNode } from "react";
import { useLocation, useNavigate } from "react-router";
import {
  Gauge,
  ChartPie,
  Globe,
  Aperture,
  KeyRound,
  Contrast,
  Lock,
  CircleHelp,
  Info,
  ChevronRight,
  Sparkles,
  Link2,
  Bell,
  Brain,
  ShieldCheck,
  FileText,
  Mail,
  MessageCircle,
  Smartphone,
  ArrowUpRight,
  Trash2,
  Wrench,
  Users,
  Mic,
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
  Switch,
  Dialog,
  DialogHeader,
  DialogBody,
  TopBar,
  Eyebrow,
  Text,
} from "./ui";
import {
  personalAgentName,
} from "./personal-agent";
import {
  saveProfile,
  useSession,
  useProfile,
  useApiQuery,
  usePersonalAPI,
  usePersonalProfile,
  savePersonalProfile,
} from "./session";
import type { Profile, SpeechInput, TodaySettings } from "./api/types";
import { clearAccountStorage } from "./api/outbox";

import { AvatarChoice } from "./AvatarChoice";
import { MobileDownloadDialog } from "./MobileDownloadDialog";
import { SharedLinks } from "./SharedLinks";
import { featureNames } from "./feature-names";
import { MemorySettings, CityForm } from "./AboutYou";
import { SavedLogins, savedLoginsDescription } from "./SavedLogins";
import { CustomInstructionsForm } from "./CustomInstructionsForm";
import { LanguageRegionForm } from "./LanguageRegionForm";
import { ProfileLinksEditor } from "./ProfileLinks";
import type { VaultList } from "./vault";
import type { Share } from "./ShareDialog";
import { Token } from "@astryxdesign/core/Token";
import { RadioList, RadioListItem } from "@astryxdesign/core/RadioList";
import { useMediaQuery, wideLayoutQuery } from "./AppSidebar";
import {
  settingsPanel,
  spacePanels,
  spaceHeading,
  spaceFooter,
  countSummary,
  languageSummary,
  notificationSummary,
  usageSummary,
  speechInputChoices,
  speechInputFooter,
  speechInputSummary,
  type SettingsPanel,
} from "./settings-logic";
import { UsageSettings, useUsage } from "./UsageSettings";
import { disablePush, enablePush, pushState } from "./push";
import { FamilySettings } from "./FamilySettings";
import {
  PersonAvatar,
  useActiveFamilyName,
  useFamily,
  useFamilyInvites,
} from "./FamilyContext";
import {
  canCreateFamily,
  familyEnabled,
  isFamilyOwnerDeletion,
  settingsText,
} from "./family";
import { DebugSettings } from "./DebugSettings";
import { debugTapCounter, useDebugMode } from "./debug-mode";

function planSummary(plan: Profile["plan"]) {
  if (plan?.tier !== "pro")
    return "Free · Pro adds Power mode, better images and Rewinds up to 8 hours";
  if (!plan.expiresAt) return "Impo Pro";
  return `Impo Pro · ${plan.willRenew === false ? "Ends" : "Renews"} ${new Date(plan.expiresAt).toLocaleDateString()}`;
}

const appearanceLabels = { system: "System", light: "Light", dark: "Dark" };

const panelLabels = {
  account: "Account",
  agent: "Agent",
  model: "Model",
  usage: "Usage",
  language: "Language & region",
  today: featureNames.moments,
  memory: "Memory",
  logins: "Saved logins",
  shares: "Shared links",
  notifications: "Notifications",
  privacy: "Privacy & AI data",
  voice: "Voice input",
  family: "Group",
  appearance: "Appearance",
  computer: "Computer access",
  debug: "Debug",
  support: "Help & support",
  about: "About Impo",
  "delete-account": "Delete account",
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

export default function Settings() {
  const profile = useProfile();
  const personal = usePersonalProfile();
  const { api, account, email, phone, addPhone, signOut, manageAccount } =
    useSession();
  const models = useApiQuery<ModelCatalog>("/models");
  const today = useApiQuery<{ settings: TodaySettings | null }>(
    "/today/settings",
  );
  const memories = useApiQuery<{ total: number }>("/memories/summary");
  const usage = useUsage();
  const vault = useApiQuery<VaultList>("/vault");
  const shares = useQuery({
    queryKey: ["shares"],
    queryFn: ({ signal }) => api.get<{ shares: Share[] }>("/shares", signal),
  });
  const notifications = useApiQuery<Record<string, boolean>>(
    "/notifications/settings",
  );
  const family = useFamily();
  const invites = useFamilyInvites();
  const familyName = useActiveFamilyName();
  const inFamily = !!api.owner;
  const spaceName = inFamily ? (familyName ?? "Group") : undefined;
  const wide = useMediaQuery(wideLayoutQuery);
  const desktop = !!window.impoDesktop;
  const device = desktop ? "This Mac" : "This browser";
  const { appearance } = useAppearance();
  const location = useLocation();
  const navigate = useNavigate();
  const debug = useDebugMode();
  const active = settingsPanel(location.hash, desktop, debug) || (wide ? "account" : "");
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
  function selectPanel(id: string) {
    navigate({ ...location, hash: `#${id}` }, { state: { fromIndex: true } });
  }
  function closePanel() {
    navigate({ ...location, hash: "" }, { replace: true });
  }
  function leaveSettings() {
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
      selected={active === id}
      onClick={() => selectPanel(id)}
    />
  );
  const panel = (id: SettingsPanel, content: ReactNode) => (
    <VStack
      as="section"
      className="settings-panel"
      hidden={active !== id}
      aria-labelledby={`settings-${id}-title`}
      gap={6}
    >
      <VStack gap={2} className="page-heading">
        <h2 className="page-title" id={`settings-${id}-title`}>
          {panelLabels[id]}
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
      className={title === "Internal" ? "settings-internal-group" : undefined}
    >
      <Eyebrow>{title}</Eyebrow>
      <VStack className="settings-list-group" gap={0}>
        {content}
      </VStack>
      {footer && <small className="settings-help">{footer}</small>}
    </VStack>
  );
  const accountName = personal.data?.displayName?.trim() || "Account";
  const agent = personalAgentName();
  return (
    <>
      <TopBar
        title={wide || !active ? "Settings" : panelLabels[active]}
        onBack={!wide && active ? closePanel : leaveSettings}
        trailing={null}
      />
      <HStack className="settings-layout" gap={6} vAlign="start">
        <VStack
          as="nav"
          aria-label="Settings"
          className="settings-index"
          hidden={!wide && !!active}
          gap={6}
        >
          <h2 className="page-title">Settings</h2>
          <VStack className="settings-list-group" gap={0}>
            <Button
              label="Account"
              variant="row"
              width="100%"
              className="settings-account-card"
              aria-current={active === "account" ? "page" : undefined}
              onClick={() => selectPanel("account")}
            >
              <HStack gap={3} vAlign="center" className="row-inner">
                <PersonAvatar name={accountName.slice(0, 1)} size={44} />
                <VStack className="grow" gap={1}>
                  <HStack gap={2} vAlign="center" width="100%">
                    <VStack className="settings-account-name" gap={0}>
                      <Text maxLines={1}>{accountName}</Text>
                    </VStack>
                    {personal.data?.plan?.tier === "pro" && (
                      <HStack className="settings-account-plan">
                        <Token label="PRO" size="sm" />
                      </HStack>
                    )}
                  </HStack>
                  <small className="settings-email">{phone || email}</small>
                </VStack>
                <ChevronRight className="row-chevron" />
              </HStack>
            </Button>
          </VStack>
          {group(
            spaceHeading(spaceName),
            <>
              {row("agent", Sparkles, personalAgentName())}
              {row("model", Gauge, modelSummary(profile.data, models.data))}
              {row(
                "usage",
                ChartPie,
                usageSummary(usage.data?.percent, !!usage.error),
              )}
              {row(
                "language",
                Globe,
                profile.error
                  ? "Unavailable"
                  : profile.data
                    ? languageSummary(profile.data.languages)
                    : "Loading…",
              )}
              {row(
                "today",
                Aperture,
                today.error
                  ? "Unavailable"
                  : today.data
                    ? `Suggestions ${today.data.settings?.enabled === false ? "off" : "on"}`
                    : "Loading…",
              )}
              {row(
                "memory",
                Brain,
                memories.error
                  ? "Unavailable"
                  : countSummary(memories.data?.total, true),
              )}
              {row(
                "logins",
                KeyRound,
                vault.error || vault.data?.enabled === false
                  ? "Unavailable"
                  : countSummary(vault.data?.logins.length),
              )}
              {row(
                "shares",
                Link2,
                shares.error
                  ? "Unavailable"
                  : countSummary(shares.data?.shares.length),
              )}
            </>,
            spaceFooter(
              spaceName,
              inFamily ? family.data?.family?.members : undefined,
            ),
          )}
          {group(
            "You",
            <>
              {row(
                "notifications",
                Bell,
                notifications.error
                  ? "Unavailable"
                  : notificationSummary(
                      notifications.data,
                      familyEnabled(profile.data),
                    ),
              )}
              {row(
                "privacy",
                ShieldCheck,
                personal.isPending
                  ? "Loading…"
                  : personal.error
                    ? "Unavailable"
                    : personal.data?.aiConsent
                      ? "Allowed"
                      : "Not allowed",
              )}
              {(!personal.data || personal.data.speechInput) &&
                row(
                  "voice",
                  Mic,
                  personal.isPending
                    ? "Loading…"
                    : personal.error
                      ? "Unavailable"
                      : speechInputSummary(personal.data?.speechInput),
                )}
              {row(
                "family",
                Users,
                familyEnabled(profile.data)
                  ? settingsText.familyDetail(
                      family.data?.family,
                      invites.data?.invites.length ?? 0,
                      canCreateFamily(family.data),
                    )
                  : "Enter an invite code",
              )}
            </>,
            "Yours in every space and on all your devices.",
          )}
          {group(
            device,
            <>
              {row("appearance", Contrast, appearanceLabels[appearance])}
              {desktop && row("computer", Lock)}
              <VStack padding={3} gap={0}>
                <AnalyticsSetting compact />
              </VStack>
              {debug && row("debug", Wrench)}
            </>,
            `Only ${desktop ? "this Mac" : "this browser"}. ${usageAnalyticsDescription}`,
          )}
          {group(
            "Help",
            <>
              {row("support", CircleHelp)}
              {row("about", Info, "Apps and policies")}
            </>,
          )}
          {!!extensions.settingsRows.length &&
            group(
              "Internal",
              extensions.settingsRows.map((SettingsRow, i) => (
                <SettingsRow key={i} />
              )),
            )}
          <VStack className="settings-list-group" gap={0}>
            <InlineConfirm
              label="Sign out"
              title="Sign out of Impo?"
              description={`Your conversations and memories stay in your account. Drafts on ${desktop ? "this Mac" : "this browser"} will be cleared.`}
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
                <PersonalNameForm key={account} profile={personal.data} />
                <VStack className="settings-group" gap={4}>
                  <Eyebrow>Sign-in and security</Eyebrow>
                  <p className="settings-email">{email}</p>
                  {phone && phone !== email && <p>{phone}</p>}
                  <HStack gap={2} wrap="wrap">
                    {!phone && addPhone && (
                      <Button
                        label="Add phone number"
                        variant="secondary"
                        onClick={addPhone}
                      />
                    )}
                    <Button
                      label="Manage sign-in and security"
                      variant="secondary"
                      onClick={manageAccount}
                    />
                  </HStack>
                </VStack>
                <VStack className="settings-group" gap={4}>
                  <Eyebrow>Plan</Eyebrow>
                  <h3>
                    {personal.data.plan?.tier === "pro" ? "Impo Pro" : "Free"}
                  </h3>
                  <p data-testid="settings-plan">
                    {planSummary(personal.data.plan)}
                  </p>
                  <StripePlan plan={personal.data.plan} />
                </VStack>
                {!inFamily && (
                  <VStack className="settings-group" gap={3}>
                    <Eyebrow>Public profile links</Eyebrow>
                    <ProfileLinksEditor
                      profile={personal.data}
                      includeName={false}
                    />
                  </VStack>
                )}
                <Button
                  label="Delete account"
                  variant="destructive"
                  onClick={() => selectPanel("delete-account")}
                />
              </VStack>
            ),
          )}
          {panel(
            "agent",
            profile.isPending ? (
              <Loading />
            ) : profile.error || !profile.data ? (
              <ErrorNotice
                error={profile.error}
                retry={() => void profile.refetch()}
              />
            ) : (
              <VStack gap={6}>
                <ProfileForm
                  key={api.scope}
                  profile={profile.data}
                  family={spaceName}
                />
                <CustomInstructionsForm
                  key={api.scope + "instructions"}
                  profile={profile.data}
                />
              </VStack>
            ),
          )}
          {panel("model", <ModelSettings active={active === "model"} />)}
          {panel(
            "usage",
            active === "usage" ? (
              <UsageSettings pro={profile.data?.plan?.tier === "pro"} />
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
            ) : (
              <VStack gap={6}>
                <LanguageRegionForm key={api.scope} profile={profile.data} />
                <CityForm
                  key={api.scope + (profile.data.location?.capturedAt ?? "")}
                  profile={profile.data}
                  agent={agent}
                />
              </VStack>
            ),
          )}
          {panel("today", <FeedSettings />)}
          {panel("memory", active === "memory" ? <MemorySettings /> : null)}
          {panel(
            "logins",
            active === "logins" ? (
              <VStack gap={4}>
                <p className="muted settings-help">{savedLoginsDescription}</p>
                <SavedLogins />
              </VStack>
            ) : null,
          )}
          {panel("shares", <SharedLinks active={active === "shares"} />)}
          {panel("notifications", <NotificationSettings />)}
          {panel("privacy", <AIDataSharingSetting />)}
          {panel("voice", <SpeechInputSetting />)}
          {panel("family", active === "family" ? <FamilySettings /> : null)}
          {panel("appearance", <ThemeChoices />)}
          {desktop && panel("computer", <DesktopSettings />)}
          {debug && panel("debug", <DebugSettings />)}
          {panel(
            "support",
            <VStack className="settings-group" gap={4}>
              <LinkRow
                title="Contact support"
                icon={Mail}
                href="mailto:info@impo.ai"
                detail="info@impo.ai"
              />
              <LinkRow
                title="Discord support"
                icon={MessageCircle}
                href="https://discord.gg/84ZYn3xcGV"
                detail="Get help from the Impo community"
              />
            </VStack>,
          )}
          {panel(
            "about",
            <VStack className="settings-group" gap={4}>
              <SettingRow
                title="Impo on your phone"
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
              <LinkRow
                title="Privacy Policy"
                icon={ShieldCheck}
                href="/privacy/"
              />
              <LinkRow
                title="Terms of Service"
                icon={FileText}
                href="/terms/"
              />
              <LinkRow
                title="Open-source notices"
                icon={FileText}
                href="/app/licenses/third-party-notices.md"
              />
              <LinkRow
                title="Model maker notices"
                icon={FileText}
                href="/app/assets/model-makers/NOTICE.txt"
              />
              <LinkRow
                title="Impo license"
                icon={FileText}
                href="/app/licenses/impo.txt"
              />
              <LinkRow
                title="Generated UI notices"
                icon={FileText}
                href="/app/licenses/agenui-web.txt"
              />
              <LinkRow
                title="Conversation list license"
                icon={FileText}
                href="/app/licenses/react-virtuoso.txt"
              />
              {desktop && (
                <>
                  <LinkRow
                    title="Desktop license (GPL-3.0)"
                    icon={FileText}
                    href="/app/licenses/desktop-gpl-3.0.txt"
                  />
                  <LinkRow
                    title="Desktop notices"
                    icon={FileText}
                    href="/app/licenses/desktop-notice.txt"
                  />
                </>
              )}
              <WebVersionLine />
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
  const [saved, setSaved] = useState(false);
  const [error, setError] = useState<unknown>();
  return (
    <VStack className="settings-group" gap={3}>
      <TextInput
        label="Your name"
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
        label="Save"
        variant="primary"
        isLoading={busy}
        isDisabled={name.length > 100}
        onClick={async () => {
          setBusy(true);
          setError(undefined);
          setSaved(false);
          try {
            await savePersonalProfile(api, cache, { displayName: name.trim() });
            setSaved(true);
          } catch (cause) {
            setError(cause);
          } finally {
            setBusy(false);
          }
        }}
      />
      {saved && (
        <p role="status" className="muted">
          Saved
        </p>
      )}
    </VStack>
  );
}

declare const __IMPO_WEB_BUILD__: string;
declare const __IMPO_WEB_VERSION__: string;

/** The Web build's version line; seven taps switch Debug mode (contracts/internal/debug.md). The Mac app shows its own in DesktopUpdateButton. */
function WebVersionLine() {
  const [debugTap] = useState(debugTapCounter);
  const [debugNotice, setDebugNotice] = useState<string>();
  if (window.impoDesktop) return null;
  return (
    <VStack gap={2}>
      <Button
        label={`Impo ${__IMPO_WEB_VERSION__} (${__IMPO_WEB_BUILD__})`}
        variant="ghost"
        className="muted"
        data-testid="settings-version"
        onClick={() => {
          const on = debugTap();
          if (on !== undefined)
            setDebugNotice(on ? "Debug mode on" : "Debug mode off");
        }}
      >
        Impo {__IMPO_WEB_VERSION__} ({__IMPO_WEB_BUILD__})
      </Button>
      {debugNotice && (
        <p className="muted" data-testid="settings-debug-notice">
          {debugNotice}
        </p>
      )}
    </VStack>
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

/** Study choice chips: a capsule per option, the selected one filled. */
function Choices<T extends string>({
  label,
  id,
  options,
  value,
  onChange,
  describedBy,
}: {
  label: string;
  id: string;
  options: readonly { value: T; label: string }[];
  value: T;
  onChange: (value: T) => void;
  describedBy?: (value: T) => string | undefined;
}) {
  return (
    <VStack gap={2}>
      <p className="settings-choice-label" id={id}>
        {label}
      </p>
      <HStack
        gap={2}
        wrap="wrap"
        role="group"
        aria-labelledby={id}
        className="choice-chips"
      >
        {options.map((option) => (
          <Button
            key={option.value}
            label={option.label}
            variant={option.value === value ? "primary" : "secondary"}
            aria-pressed={option.value === value}
            aria-describedby={describedBy?.(option.value)}
            onClick={() => onChange(option.value)}
          />
        ))}
      </HStack>
    </VStack>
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
        error={personal.error ?? new Error("Voice input settings are unavailable.")}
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
      <VStack className="surface" gap={3}>
        <RadioList
          label="Voice input"
          isLabelHidden
          value={personal.data.speechInput}
          onChange={(value) => void choose(value as SpeechInput)}
          isDisabled={busy}
          width="100%"
        >
          {speechInputChoices.map((choice) => (
            <RadioListItem key={choice.value} value={choice.value} label={choice.label} />
          ))}
        </RadioList>
      </VStack>
      {!!error && <ErrorNotice error={error} />}
      <p className="muted settings-help">{speechInputFooter}</p>
    </VStack>
  );
}

function ThemeChoices() {
  const { appearance, setAppearance } = useAppearance();
  return (
    <VStack gap={3}>
      <Choices
        label="Theme"
        id="settings-theme-label"
        value={appearance}
        onChange={setAppearance}
        describedBy={(value) =>
          value === "system" ? "settings-system-description" : undefined
        }
        options={[
          { value: "system", label: "System" },
          { value: "light", label: "Light" },
          { value: "dark", label: "Dark" },
        ]}
      />
      <p className="muted settings-help" id="settings-system-description">
        Choose a look for this device. System follows your device settings.
      </p>
    </VStack>
  );
}

// Keep confirmations in the settings pane instead of stacking modal dialogs.
function InlineConfirm({
  label,
  title,
  description,
  action,
  destructive = false,
}: {
  label: string;
  title: string;
  description: string;
  action: () => Promise<unknown>;
  destructive?: boolean;
}) {
  const [open, setOpen] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>();
  return (
    <VStack gap={3}>
      {!open ? (
        <Button
          label={label}
          variant="ghost"
          width="100%"
          className={`settings-action${destructive ? " settings-signout" : ""}`}
          onClick={() => setOpen(true)}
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
          {!!error && <ErrorNotice error={error} />}
          <HStack gap={2} wrap="wrap">
            <Button
              label="Cancel"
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
function ProfileForm({
  profile,
  family,
}: {
  profile: Profile;
  family?: string;
}) {
  const { api } = useSession();
  const cache = useQueryClient();
  const avatar = profile.avatarIndex ?? 3;
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>();
  return (
    <VStack gap={4} className="settings-agent-intro">
      <AvatarChoice
        value={avatar}
        isDisabled={busy}
        onChange={async (avatarIndex) => {
          setBusy(true);
          setError(undefined);
          try {
            await saveProfile(api, cache, { avatarIndex });
          } catch (cause) {
            setError(cause);
          } finally {
            setBusy(false);
          }
        }}
      />
      {busy && <p role="status" className="muted">Saving avatar…</p>}
      {!!error && <ErrorNotice error={error} />}
      {avatar === 6 && (
        <p className="muted">
          Your custom photo is stored on your phone. Choose a shared avatar
          above to show the same image here.
        </p>
      )}
      <p className="muted">{family ? `Choose an avatar for impo in ${family}.` : "Choose an avatar for impo."}</p>
    </VStack>
  );
}
function FeedSettings() {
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
          label={`Suggestions in ${featureNames.moments}`}
          labelPosition="start"
          labelSpacing="spread"
          width="100%"
          value={q.data.settings?.enabled ?? true}
          isDisabled={busy}
          onChange={async (enabled) => {
            if (busy) return;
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
            Saving…
          </p>
        )}
        {!!error && <ErrorNotice error={error} />}
        <p className="muted settings-help">
          Impo checks your calendar, mail, task apps, Rewinds and chats every
          four hours during the day, and adds something only when it is worth
          your attention. Nothing is sent between 23:00 and 07:00.
        </p>
      </VStack>
      <VStack className="settings-group" gap={4}>
        <Eyebrow>Hidden suggestions</Eyebrow>
        <InlineConfirm
          label="Restore hidden suggestions"
          title="Restore hidden suggestions?"
          description={`Dismissed and snoozed topics may appear in ${featureNames.moments} again.`}
          action={() => api.mutate("/today/topics/reset")}
        />
        <p className="muted settings-help">
          Manage push alerts in Notifications.
        </p>
      </VStack>
    </VStack>
  );
}
function NotificationSettings() {
  const { api } = useSession();
  const familyGate = familyEnabled(useProfile().data);
  const q = useApiQuery<Record<string, boolean>>("/notifications/settings");
  const [error, setError] = useState<unknown>();
  const [saving, setSaving] = useState<string>();
  const errorRegion = useRef<HTMLDivElement>(null);
  useEffect(() => {
    if (error)
      errorRegion.current?.scrollIntoView({
        block: "center",
        behavior: "instant",
      });
  }, [error]);
  return (
    <VStack gap={6}>
      <Eyebrow>Notify me about</Eyebrow>
      {q.isPending ? (
        <Loading />
      ) : q.error ? (
        <ErrorNotice error={q.error} retry={() => void q.refetch()} />
      ) : (
        Object.entries({
          chat: "Main Chat replies",
          tasks: "Conversation replies",
          brief: featureNames.moments,
          scheduledTasks: "Triggers",
          reminders: "Reminders",
          gadgets: "Shared gadgets",
          // contracts/family.md, Notifications: invites and joins, behind the Family gate.
          ...(familyGate && q.data.family !== undefined
            ? { family: "Group" }
            : {}),
        }).map(([key, label]) => (
          <Switch
            key={key}
            label={label}
            labelPosition="start"
            labelSpacing="spread"
            width="100%"
            value={q.data[key]}
            isDisabled={!!saving}
            onChange={async (checked) => {
              setSaving(key);
              setError(undefined);
              try {
                await api.mutate(
                  "/notifications/settings",
                  { [key]: checked },
                  "PATCH",
                );
                await q.refetch();
              } catch (e) {
                setError(e);
              } finally {
                setSaving(undefined);
              }
            }}
          />
        ))
      )}
      {!!error && (
        <VStack ref={errorRegion} gap={0}>
          <ErrorNotice error={error} />
        </VStack>
      )}
      {!!saving && (
        <p role="status" className="muted">
          Saving…
        </p>
      )}
      <BrowserPushSwitch />
      <p className="muted settings-help">
        These preferences sync across your devices. Conversation alerts stay
        quiet while you're using Impo; reminders and shared gadget alerts always
        show. Turning off Moments alerts does not stop suggestions in Moments.
        {" "}
        {window.impoDesktop
          ? "While Impo is open on this Mac, alerts show as notifications."
          : "Alerts are delivered to your registered phones, and to this browser when you turn it on above."}
      </p>
    </VStack>
  );
}
function BrowserPushSwitch() {
  const { api } = useSession();
  const [state, setState] = useState(() => pushState(api.account));
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>();
  if (state === "unsupported") return null;
  return (
    <VStack gap={2}>
      <Eyebrow>This browser</Eyebrow>
      <Switch
        label="Notifications in this browser"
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
          Notifications are blocked for this site. Allow them in your browser's
          site settings, then turn this on.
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
export function DeleteAccount({ close }: { close: () => void }) {
  const { api, account, signOut } = useSession();
  const navigate = useNavigate();
  const [challenge, setChallenge] = useState<Challenge>();
  const [text, setText] = useState("");
  const [error, setError] = useState<unknown>();
  const [busy, setBusy] = useState(false);
  const [receipt, setReceipt] = useState<DeletionReceipt>();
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
      localStorage.setItem(key, JSON.stringify({ ...body, confirmed: true }));
      let result: DeletionReceipt;
      try {
        result = await api.mutate("/account", body, "DELETE");
      } catch (e) {
        const response = await fetch(
          `/api/v1/account/deletions/${challenge.challengeId}`,
          {
            headers: { Authorization: `Bearer ${challenge.token}` },
            credentials: "omit",
            cache: "no-store",
          },
        );
        if (!response.ok) throw e;
        result = await response.json();
      }
      localStorage.setItem(
        "impo:deletion-receipt",
        JSON.stringify({
          ...result,
          receiptToken: result.receiptToken || challenge.token,
        }),
      );
      localStorage.removeItem(key);
      clearAccountStorage(account, localStorage);
      setReceipt(result);
      api.close();
    } catch (e) {
      setError(e);
    } finally {
      setBusy(false);
    }
  }
  if (receipt)
    return (
      <Dialog isOpen onOpenChange={() => {}} purpose="required" width={560}>
        <DialogHeader title="Your account is closed." />
        <DialogBody>
          <p>
            You have been signed out. Your account data is unavailable, and
            cloud cleanup is running. It normally finishes within 24 hours; you
            can check here for confirmation.
          </p>
          {receipt.appleManualRevocationRequired && (
            <p>
              Apple authorization could not be removed automatically. Remove
              Impo from Sign in with Apple in your Apple Account settings. This
              does not delay deletion of your Impo account.
            </p>
          )}
          <Button
            label="Sign out"
            variant="primary"
            onClick={() => void signOut()}
          />
        </DialogBody>
      </Dialog>
    );
  return (
    <VStack
      as="section"
      className="confirmation"
      gap={5}
      aria-labelledby="settings-delete-account-title"
    >
      <Trash2 className="confirmation-icon" strokeWidth={1.5} />
      <h2 id="settings-delete-account-title">
        {challenge ? "One final confirmation" : "Delete your account?"}
      </h2>
      <p className="muted">
        This permanently deletes your conversations, triggers, Briefs, memories
        and Rewinds. Your connected apps will be disconnected.
      </p>
      <p className="muted">
        You will be signed out immediately. Cloud cleanup normally finishes
        within 24 hours. This cannot be undone. Data in your connected apps
        stays in those apps.
      </p>
      <Text type="supporting">
        Deleting your account does not cancel subscriptions. Cancel your
        subscription in the Plan section before deleting your account.
      </Text>
      {!challenge ? (
        <Button
          label="Continue"
          variant="destructive"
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
            label="Type DELETE to confirm"
            width="100%"
            value={text}
            onChange={setText}
          />
          <Button
            label="Permanently delete account"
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
              : "You own a group. Delete it in Group settings before you delete your account."}
          </p>
          <Button
            label="Open Group settings"
            variant="secondary"
            onClick={() => navigate("/settings#family")}
          />
        </VStack>
      ) : (
        !!error && <ErrorNotice error={error} />
      )}
      <Button
        label="Cancel"
        variant="ghost"
        width="100%"
        className="settings-action"
        isDisabled={busy}
        onClick={close}
      />
    </VStack>
  );
}
