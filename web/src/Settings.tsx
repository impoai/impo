import { DesktopSettings, DesktopUpdateButton } from "./Desktop";
import { useAppearance } from "./appearance";
import { extensions } from "./extensions";
import { useEffect, useRef, useState, type ReactNode } from "react";
import { useLocation, useNavigate } from "react-router";
import {
  SlidersHorizontal,
  Sparkles,
  Newspaper,
  User,
  Monitor,
  Clock3,
  Link2,
  Waypoints,
  Bell,
  Sun,
  Globe,
  ShieldCheck,
  FileText,
  Mail,
  MessageCircle,
  Smartphone,
  ArrowUpRight,
  Trash2,
} from "lucide-react";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { ImpoMark } from "./ImpoMark";
import {
  VStack,
  HStack,
  Button,
  Loading,
  ErrorNotice,
  TextInput,
  Switch,
  Select,
  Dialog,
  DialogHeader,
  DialogBody,
  TopBar,
  Eyebrow,
  Row,
} from "./ui";
import { personalAgentName } from "./personal-agent";
import { useSession, useProfile, useApiQuery } from "./session";
import type { Profile, TodaySettings } from "./api/types";
import { clearAccountStorage } from "./api/outbox";

import { AvatarChoice } from "./AvatarChoice";
import { MobileDownloadDialog } from "./MobileDownloadDialog";
import { useBrowserLauncher } from "./PersonalBrowser";
import type { BrowserStatus } from "./api/browser";

const panels = [
  { id: "account", label: "Account" },
  { id: "agent", label: "Your agent" },
  { id: "notifications", label: "Notifications" },
  { id: "plan", label: "Plan" },
  { id: "appearance", label: "Appearance" },
  { id: "feed", label: "Today" },
  { id: "computer", label: "This computer" },
  { id: "delete-account", label: "Delete account" },
] as const;

const appearanceLabels = { system: "System", light: "Light", dark: "Dark" };

/** iOS planSummary: the server-verified plan in one line. */
function planSummary(plan: Profile["plan"]) {
  if (plan?.tier !== "pro")
    return "Free · Pro adds Power mode and Rewinds up to 8 hours";
  if (!plan.expiresAt) return "Impo Pro";
  return `Impo Pro · ${plan.willRenew === false ? "Ends" : "Renews"} ${new Date(plan.expiresAt).toLocaleDateString()}`;
}

export default function Settings() {
  const profile = useProfile();
  const { api, account, email, signOut, manageAccount } = useSession();
  const { appearance } = useAppearance();
  const location = useLocation();
  const navigate = useNavigate();
  const [phoneDownload, setPhoneDownload] = useState<{
    trigger: HTMLElement | null;
    locationKey: string;
    account: string;
  }>();
  const launchBrowser = useBrowserLauncher();
  const currentContext = useRef({ locationKey: location.key, account });
  currentContext.current = { locationKey: location.key, account };
  const phoneDownloadOpen =
    !!phoneDownload &&
    phoneDownload.locationKey === location.key &&
    phoneDownload.account === account;
  const scrollPane = useRef<HTMLDivElement>(null);
  const available = panels.filter(
    (panel) => panel.id !== "computer" || window.impoDesktop,
  );
  const active =
    available.find((panel) => panel.id === location.hash.slice(1))?.id || "";
  const browser = useQuery({
    queryKey: ["/browser"],
    queryFn: ({ signal }) => api.get<BrowserStatus>("/browser", signal),
    enabled: !active,
    staleTime: 300_000,
  });
  useEffect(() => setPhoneDownload(undefined), [location.key, account]);
  useEffect(
    () =>
      window.impoDesktop?.onOpenSettings?.(() => {
        setPhoneDownload(undefined);
      }),
    [],
  );
  function closePhoneDownload() {
    const opener = phoneDownload;
    setPhoneDownload(undefined);
    requestAnimationFrame(() => {
      if (
        opener?.trigger &&
        opener.locationKey === currentContext.current.locationKey &&
        opener.account === currentContext.current.account &&
        opener.trigger.isConnected &&
        opener.trigger.checkVisibility()
      ) {
        opener.trigger.focus({ preventScroll: true });
      }
    });
  }
  useEffect(() => {
    scrollPane.current?.closest("#astryx-app-shell-main")?.scrollTo(0, 0);
  }, [active]);
  function selectPanel(id: string) {
    navigate({ ...location, hash: `#${id}` }, { state: { fromIndex: true } });
  }
  // A panel opened from the index returns to that entry; a panel opened directly
  // (a link, a native request or a reload) replaces itself with the index.
  function closePanel() {
    if ((location.state as { fromIndex?: boolean } | null)?.fromIndex)
      navigate(-1);
    else navigate({ ...location, hash: "" }, { replace: true });
  }
  function leaveSettings() {
    if (((history.state as { idx?: number } | null)?.idx ?? 0) > 0)
      navigate(-1);
    else navigate("/");
  }
  function panel(
    id: string,
    title: string,
    content: ReactNode,
    description?: string,
  ) {
    // Keep each form mounted so category changes do not discard unsaved edits.
    return (
      <VStack
        as="section"
        className="settings-panel"
        hidden={active !== id}
        aria-labelledby={`settings-${id}-title`}
        gap={6}
      >
        <VStack gap={2} className="page-heading">
          <h2 className="page-title" id={`settings-${id}-title`}>
            {title}
          </h2>
          {description && <p className="lede">{description}</p>}
        </VStack>
        {content}
      </VStack>
    );
  }
  const owner = profile.data?.displayName?.trim();
  const agent = personalAgentName(profile.data);
  return (
    <>
      <TopBar
        title={
          available.find((p) => p.id === active)?.label ?? "Settings"
        }
        onBack={active ? closePanel : leaveSettings}
        trailing={null}
      />
      <VStack className="page settings-page" gap={6} ref={scrollPane}>
        <VStack
          gap={6}
          as="section"
          aria-labelledby="settings-title"
          hidden={!!active}
          className="settings-index"
        >
          <VStack gap={2} className="page-heading">
            <h2 className="page-title" id="settings-title">
              Settings
            </h2>
          </VStack>
          <Row
            title={owner || "Account"}
            detail={email}
            icon={User}
            onClick={() => selectPanel("account")}
          />
          <Eyebrow>Your Impo</Eyebrow>
          <Row
            title="Your agent"
            detail={[agent, profile.data?.mode].filter(Boolean).join(" · ")}
            icon={Sparkles}
            onClick={() => selectPanel("agent")}
          />
          <Row
            title="Connections"
            detail="Manage the apps and accounts your agent can use."
            icon={Link2}
            href="/connections"
          />
          <Row
            title="Gadgets"
            detail={`Set up hardware that talks to ${agent}`}
            icon={Waypoints}
            href="/gadgets"
          />
          <Row
            title="Triggers"
            detail="Choose when your agent starts a conversation."
            icon={Clock3}
            href="/triggers"
          />
          {browser.data?.enabled && launchBrowser && (
            <Row
              title="Browser"
              detail="Open the browser your agent uses with you."
              icon={Globe}
              onClick={launchBrowser}
            />
          )}
          <Row
            title="Notifications"
            detail="Conversations, triggers and Today"
            icon={Bell}
            onClick={() => selectPanel("notifications")}
          />
          {profile.data && (
            <Row
              title="Plan"
              detail={planSummary(profile.data.plan)}
              icon={Sun}
              onClick={() => selectPanel("plan")}
            />
          )}
          <Eyebrow>Preferences</Eyebrow>
          <Row
            title="Appearance"
            detail={appearanceLabels[appearance]}
            icon={SlidersHorizontal}
            onClick={() => selectPanel("appearance")}
          />
          <Row
            title="Today"
            detail="Morning Brief"
            icon={Newspaper}
            onClick={() => selectPanel("feed")}
          />
          {window.impoDesktop && (
            <Row
              title="This computer"
              icon={Monitor}
              onClick={() => selectPanel("computer")}
            />
          )}
          <Eyebrow>Apps</Eyebrow>
          <Row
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
          <Eyebrow>About</Eyebrow>
          <LinkRow title="Privacy Policy" icon={ShieldCheck} href="/privacy/" />
          <LinkRow title="Terms of Service" icon={FileText} href="/terms/" />
          <LinkRow
            title="Contact support"
            detail="info@impo.ai"
            icon={Mail}
            href="mailto:info@impo.ai"
          />
          <LinkRow
            title="Discord support"
            detail="Get help from the Impo community"
            icon={MessageCircle}
            href="https://discord.gg/84ZYn3xcGV"
          />
          {extensions.settingsRows.map((SettingsRow, i) => (
            <SettingsRow key={i} />
          ))}
          <InlineConfirm
            label="Sign out"
            title="Sign out of Impo?"
            description="Your conversations and memories stay in your account. Drafts on this browser will be cleared."
            action={signOut}
          />
          <Button
            label="Delete account"
            variant="ghost"
            width="100%"
            className="settings-action"
            onClick={() => selectPanel("delete-account")}
          />
        </VStack>
        {panel(
          "account",
          "Account",
          <VStack gap={4} className="settings-group">
            <Eyebrow>Sign-in and security</Eyebrow>
            <p className="settings-email">{email}</p>
            <HStack gap={2} wrap="wrap">
              <Button
                label="Manage sign-in and security"
                variant="secondary"
                onClick={manageAccount}
              />
            </HStack>
          </VStack>,
        )}
        {panel(
          "agent",
          "Your agent",
          profile.isPending ? (
            <Loading />
          ) : profile.error ? (
            <ErrorNotice
              error={profile.error}
              retry={() => void profile.refetch()}
            />
          ) : (
            <ProfileForm profile={profile.data} />
          ),
        )}
        {panel("notifications", "Notifications", <NotificationSettings />)}
        {panel(
          "plan",
          "Plan",
          <VStack className="surface" gap={4}>
            <span className="brand-mark settings-plan-mark">
              <ImpoMark />
            </span>
            <h3>{profile.data?.plan?.tier === "pro" ? "Impo Pro" : "Free"}</h3>
            <p data-testid="settings-plan">
              {profile.data?.plan?.tier === "pro"
                ? `You're on Impo Pro${profile.data.plan.expiresAt ? ` · ${profile.data.plan.willRenew === false ? "ends" : "renews"} ${new Date(profile.data.plan.expiresAt).toLocaleDateString()}` : ""}. Your plan applies on every device.`
                : "Free · Pro adds Power mode and Rewinds up to 8 hours. Subscribe in the Impo app for iPhone or Android; your account's plan applies on every device."}
            </p>
          </VStack>,
        )}
        {panel("appearance", "Appearance", <ThemeChoices />)}
        {panel("feed", "Today", <FeedSettings />)}
        {window.impoDesktop &&
          panel("computer", "This computer", <DesktopSettings />)}
        {active === "delete-account" && (
          <DeleteAccount close={closePanel} />
        )}
      </VStack>
      {phoneDownloadOpen && (
        <MobileDownloadDialog onClose={closePhoneDownload} />
      )}
    </>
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
    <a
      className="row"
      href={href}
      target={href.startsWith("mailto:") ? undefined : "_blank"}
      rel="noreferrer"
    >
      <HStack gap={3} vAlign="center" className="row-inner">
        <Icon className="row-icon" strokeWidth={1.5} />
        <VStack gap={1} className="grow">
          <span className="row-title">{title}</span>
          {detail && <small className="row-detail">{detail}</small>}
        </VStack>
        <ArrowUpRight className="row-chevron" strokeWidth={1.5} />
      </HStack>
    </a>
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
        Choose a look for this computer. System follows your device settings.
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
}: {
  label: string;
  title: string;
  description: string;
  action: () => Promise<unknown>;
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
          className="settings-action"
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
function ProfileForm({ profile }: { profile: Profile }) {
  const { api } = useSession();
  const cache = useQueryClient();
  const [name, setName] = useState(profile.assistantName || "");
  const [avatar, setAvatar] = useState(profile.avatarIndex);
  const [mode, setMode] = useState(profile.mode || "Balanced");
  const [error, setError] = useState<unknown>();
  const [saved, setSaved] = useState(false);
  return (
    <VStack gap={6}>
      <VStack gap={4} className="settings-agent-intro">
        <AvatarChoice value={avatar} onChange={setAvatar} />
        {avatar === 6 && (
          <p className="muted">
            Your custom photo is stored on your phone. Choose a shared avatar
            above to show the same image on the web.
          </p>
        )}
        <p className="muted">
          This is a place for your agent’s character to take shape. Your name
          and appearance choices are saved to your account.
        </p>
      </VStack>
      <TextInput
        label="What should I call your agent?"
        width="100%"
        placeholder="Name your agent..."
        value={name}
        onChange={setName}
      />
      <Choices
        label="Mode"
        id="settings-mode-label"
        value={mode}
        onChange={setMode}
        options={[
          { value: "Balanced", label: "Balanced" },
          { value: "Power", label: "Power · Pro" },
        ]}
      />
      <VStack className="surface" gap={2}>
        <h3>{mode}</h3>
        <p>
          {mode === "Power"
            ? "More capable for reasoning and detailed work."
            : "Fast and economical for everyday tasks."}
        </p>
      </VStack>
      <p className="muted settings-help">
        Applies to your next conversation reply and Brief on all your devices.
        Work already running keeps its current model.
      </p>
      {!!error && <ErrorNotice error={error} />}
      <VStack gap={2}>
        <Button
          label="Save"
          variant="primary"
          width="100%"
          className="settings-action"
          isDisabled={!name.trim() || avatar === undefined}
          clickAction={async () => {
            setError(undefined);
            setSaved(false);
            try {
              const savedProfile = await api.mutate<Profile>(
                "/profile",
                { assistantName: name, avatarIndex: avatar, mode },
                "PATCH",
              );
              cache.setQueryData(["/profile"], savedProfile);
              setName(savedProfile.assistantName || "");
              setAvatar(savedProfile.avatarIndex);
              setSaved(true);
            } catch (e) {
              setError(e);
            }
          }}
        />
        {saved && (
          <p role="status" className="muted settings-help">
            Saved
          </p>
        )}
      </VStack>
      <hr className="rule" />
      <Row
        title="About you"
        detail="Your name and what your agent knows about you"
        icon={User}
        href="/about-you"
      />
    </VStack>
  );
}
function FeedSettings() {
  const q = useApiQuery<{ settings: TodaySettings | null }>("/today/settings");
  return q.isPending ? (
    <Loading />
  ) : q.error ? (
    <ErrorNotice error={q.error} retry={() => void q.refetch()} />
  ) : (
    <FeedForm
      key={q.data.settings ? "configured" : "new"}
      initial={q.data.settings}
    />
  );
}
function FeedForm({ initial }: { initial: TodaySettings | null }) {
  const { api } = useSession();
  const cache = useQueryClient();
  const [v, setV] = useState<TodaySettings>(
    initial
      ? {
          timeZone: initial.timeZone,
          locale: initial.locale,
          displayName: initial.displayName || "",
          slots: initial.slots.some((slot) => slot.id === "morning")
            ? initial.slots.filter((slot) => slot.id === "morning")
            : [
                {
                  id: "morning",
                  label: "Morning Brief",
                  hour: 8,
                  enabled: false,
                },
              ],
          location: initial.location,
          contentPreferences: initial.contentPreferences,
        }
      : {
          timeZone: Intl.DateTimeFormat().resolvedOptions().timeZone,
          locale: navigator.language,
          displayName: "",
          slots: [{ id: "morning", label: "Morning", hour: 8, enabled: true }],
        },
  );
  const [city, setCity] = useState(initial?.location?.city || "");
  const [country, setCountry] = useState(initial?.location?.country || "");
  const [error, setError] = useState<unknown>();
  const [saved, setSaved] = useState(false);
  const setSlot = (index: number, patch: Partial<TodaySettings["slots"][number]>) =>
    setV({
      ...v,
      slots: v.slots.map((item, i) => (i === index ? { ...item, ...patch } : item)),
    });
  return (
    <VStack gap={6}>
      <VStack gap={3}>
        {v.slots.map((slot, index) => (
          <VStack className="surface" gap={4} key={slot.id}>
            <Switch
              label={slot.label}
              labelPosition="start"
              labelSpacing="spread"
              width="100%"
              value={slot.enabled}
              onChange={(enabled) => setSlot(index, { enabled })}
            />
            <Select
              label={`${slot.label} delivery time`}
              isLabelHidden
              width={140}
              value={String(slot.hour)}
              onChange={(hour) => setSlot(index, { hour: Number(hour) })}
              options={Array.from({ length: 24 }, (_, hour) => ({
                value: String(hour),
                label: `${String(hour).padStart(2, "0")}:00`,
              }))}
            />
          </VStack>
        ))}
        <p className="muted settings-help">
          Once each day, on the first check within three hours of this time.
          Checks run about an hour apart.
        </p>
      </VStack>
      <VStack gap={6} className="settings-group">
        <Eyebrow>What appears in Today</Eyebrow>
        {Object.entries({
          suggestion: "Next steps",
          connect: "Connection suggestions",
          recap: "Earlier brief updates",
        }).map(([key, label]) => (
          <Switch
            key={key}
            label={label}
            labelPosition="start"
            labelSpacing="spread"
            width="100%"
            value={v.contentPreferences?.categories[key] ?? true}
            onChange={(enabled) =>
              setV({
                ...v,
                contentPreferences: {
                  occasionCalendar:
                    v.contentPreferences?.occasionCalendar || "none",
                  categories: {
                    suggestion: true,
                    recap: true,
                    connect: true,
                    feature: true,
                    occasion: true,
                    ...v.contentPreferences?.categories,
                    [key]: enabled,
                  },
                },
              })
            }
          />
        ))}
        <InlineConfirm
          label="Restore hidden suggestions"
          title="Restore hidden suggestions?"
          description="Dismissed and snoozed topics may appear in future Briefs again."
          action={() => api.mutate("/today/topics/reset")}
        />
        <p className="muted settings-help">
          Show or hide historical summaries with Earlier brief updates.
          Rewind-ready posts remain in Today. Manage push alerts in
          Notifications.
        </p>
      </VStack>
      <hr className="rule" />
      <VStack gap={4} className="settings-group">
        <Eyebrow>Your context</Eyebrow>
        <TextInput
          label="Your name"
          width="100%"
          value={v.displayName}
          onChange={(displayName) => setV({ ...v, displayName })}
        />
        <HStack className="form-row" gap={3} wrap="wrap">
          <TextInput
            label="Time zone"
            value={v.timeZone}
            onChange={(timeZone) => setV({ ...v, timeZone })}
          />
          <TextInput
            label="Language"
            value={v.locale}
            onChange={(locale) => setV({ ...v, locale })}
          />
        </HStack>
        <HStack className="form-row" gap={3} wrap="wrap">
          <TextInput label="Chosen city" value={city} onChange={setCity} />
          <TextInput label="Country" value={country} onChange={setCountry} />
        </HStack>
        <p className="muted settings-help">
          Brief uses your city for local context. Chosen by you. Kept until you
          change it.
        </p>
      </VStack>
      {!!error && <ErrorNotice error={error} />}
      <VStack gap={2}>
        <Button
          label="Save"
          variant="primary"
          width="100%"
          className="settings-action"
          clickAction={async () => {
            setError(undefined);
            setSaved(false);
            try {
              await api.mutate(
                "/today/settings",
                {
                  ...v,
                  briefClientVersion: 3,
                  location: city.trim()
                    ? {
                        city: city.trim(),
                        country,
                        capturedAt: new Date().toISOString(),
                        source: "manual",
                      }
                    : null,
                },
                "PUT",
              );
              await cache.invalidateQueries({ queryKey: ["/today/settings"] });
              await cache.invalidateQueries({ queryKey: ["/profile"] });
              setSaved(true);
            } catch (e) {
              setError(e);
            }
          }}
        />
        {saved && (
          <p role="status" className="muted settings-help">
            Saved
          </p>
        )}
      </VStack>
    </VStack>
  );
}
function NotificationSettings() {
  const { api } = useSession();
  const q = useApiQuery<Record<string, boolean>>("/notifications/settings");
  const [error, setError] = useState<unknown>();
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
          brief: "Today",
          scheduledTasks: "Triggers",
        }).map(([key, label]) => (
          <Switch
            key={key}
            label={label}
            labelPosition="start"
            labelSpacing="spread"
            width="100%"
            value={q.data[key]}
            changeAction={async (checked) => {
              try {
                await api.mutate(
                  "/notifications/settings",
                  { [key]: checked },
                  "PATCH",
                );
                await q.refetch();
              } catch (e) {
                setError(e);
              }
            }}
          />
        ))
      )}
      {!!error && <ErrorNotice error={error} />}
      <p className="muted settings-help">
        These preferences sync across your devices. Conversation alerts stay
        quiet while you're using Impo. Turning off Today alerts keeps your
        morning Brief generation plan. Alerts are delivered to your registered
        phones; this computer does not show push notifications.
      </p>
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
      {!!error && <ErrorNotice error={error} />}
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
