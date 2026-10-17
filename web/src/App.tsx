import { materialColors, interfaceFont } from "./palette";
import { DesktopSession } from "./Desktop";
import { AppearanceProvider, useAppearance } from "./appearance";
import { ImpoMark } from "./ImpoMark";
import {
  Component,
  lazy,
  Suspense,
  useEffect,
  useMemo,
  useRef,
  useState,
  type ReactNode,
} from "react";
import {
  ClerkProvider,
  SignIn,
  SignUp,
  useAuth,
  useClerk,
  useUser,
} from "@clerk/react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import {
  BrowserRouter,
  Routes,
  Route,
  NavLink,
  useLocation,
  useNavigate,
} from "react-router";
import { Theme } from "@astryxdesign/core/theme";
import { AppShell } from "@astryxdesign/core/AppShell";
import { SideNavItem } from "@astryxdesign/core/SideNav";
import {
  MessageCircle,
  Newspaper,
  History,
  Waypoints,
  Settings2,
  List,
  Clock3,
  User,
  Link,
  Menu,
  X,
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
  TextInput,
  Page,
  RewindMark,
} from "./ui";
import { ImpoClient, ApiError } from "./api/client";
import { clearAccountStorage } from "./api/outbox";
import {
  SessionContext,
  useProfile,
  useSession,
  type Session,
} from "./session";
import { AvatarChoice } from "./AvatarChoice";
import { PersonalAgentAvatar } from "./PersonalAgentAvatar";
import { personalAgentName } from "./personal-agent";
import { AccountRecovery, DeletionStatus } from "./AccountRecovery";
import { PersonalBrowserProvider } from "./PersonalBrowser";
import { DesktopRewindStrip } from "./DesktopRewind";
const Chat = lazy(() => import("./Chat"));
const Feed = lazy(() => import("./Feed"));
const Tasks = lazy(() => import("./Tasks"));
const Rewind = lazy(() => import("./Rewind"));
const AboutYouPage = lazy(() => import("./AboutYouPage"));
const Gadgets = lazy(() => import("./Gadgets"));
const Connections = lazy(() => import("./Connections"));
const Settings = lazy(() => import("./Settings"));
const nav = [
  { to: "/", label: "Main Chat", icon: MessageCircle },
  { to: "/feed", label: "Today", icon: Newspaper },
  { to: "/gadgets", label: "Gadgets", icon: Waypoints },
  { to: "/rewind", label: "Rewind", icon: History },
];
const space = [
  { to: "/tasks", label: "Conversations", icon: List },
  { to: "/triggers", label: "Triggers", icon: Clock3 },
  { to: "/about-you", label: "About you", icon: User },
  { to: "/connections", label: "Connections", icon: Link },
];
const routeLabels = [
  ...nav,
  ...space,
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
    <PersonalBrowserProvider>
      <ShellFrame />
    </PersonalBrowserProvider>
  );
}
function ShellFrame() {
  const profile = useProfile();
  const { fixture, api } = useSession();
  const location = useLocation();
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
  useEffect(() => {
    setMenu(false);
    document.title = `${routeLabels.find((n) => (n.to === "/" ? location.pathname === "/" : location.pathname.startsWith(n.to)))?.label || "Impo"} · Impo`;
  }, [location.pathname]);
  useEffect(() => {
    void api.mutate("/today/client", { version: 3 }).catch(() => {});
  }, [api]);
  const item = ({ to, label, icon: Icon }: (typeof nav)[number]) => (
    <SideNavItem
      key={to}
      href={`/app${to}`}
      label={label}
      icon={<Icon className="navigation-icon" strokeWidth={1.5} />}
      isSelected={
        to === "/"
          ? location.pathname === "/"
          : location.pathname.startsWith(to) &&
            !(to === "/tasks" && location.pathname !== "/tasks")
      }
      onClick={(event) => {
        if (
          event.button !== 0 ||
          event.metaKey ||
          event.ctrlKey ||
          event.shiftKey ||
          event.altKey
        )
          return;
        event.preventDefault();
        navigate(to);
      }}
    />
  );
  const owner = profile.data?.displayName?.trim();
  const links = (
    <>
      <VStack gap={1} className="nav-group">
        {nav.map(item)}
      </VStack>
      <VStack gap={1} className="nav-group">
        <p className="eyebrow nav-eyebrow">Your space</p>
        {space.map(item)}
      </VStack>
    </>
  );
  const bottom = (
    <VStack className="sidebar-bottom" gap={3}>
      <Button
        label="Start Rewind"
        variant="glass"
        icon={<RewindMark />}
        onClick={() => navigate("/rewind")}
      />
      <Button
        label={owner ? `${owner} · Settings` : "Settings"}
        variant="navigation-account"
        icon={<Settings2 className="navigation-icon" strokeWidth={1.5} />}
        onClick={() => navigate("/settings")}
      />
    </VStack>
  );
  return (
    <>
      <AppShell
        height="fill"
        variant="section"
        mobileNav={false}
        contentPadding={0}
        sideNav={
          <VStack
            as="nav"
            aria-label="Main navigation"
            className="sidebar"
            gap={0}
          >
            <HStack className="sidebar-heading" vAlign="center">
              <a className="brand" href="/app/">
                <BrandMark />
                Impo
              </a>
            </HStack>
            <VStack gap={0} className="nav-links">
              {links}
            </VStack>
            {bottom}
          </VStack>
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
          {location.pathname === "/" ? (
            <NavLink className="mobile-agent-name" to="/settings#agent">
              <PersonalAgentAvatar profile={profile.data} />
              <b>{personalAgentName(profile.data)}</b>
            </NavLink>
          ) : (
            <a className="brand" href="/app/">
              <BrandMark />
              Impo
            </a>
          )}
          <Button
            label={menu ? "Close navigation" : "More navigation"}
            id="mobile-menu-button"
            isIconOnly
            icon={menu ? <X /> : <Menu />}
            variant="ghost"
            aria-expanded={menu}
            aria-controls="mobile-navigation-menu"
            onClick={() => setMenu(!menu)}
          />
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
            {links}
            {bottom}
          </VStack>
        )}
        <DesktopRewindStrip />
        <Suspense fallback={<Loading />}>
          <Routes>
            <Route path="/" element={<Chat key="chat" />} />
            <Route path="/feed" element={<Feed />} />
            <Route path="/tasks" element={<Tasks key="conversations" />} />
            <Route
              path="/triggers"
              element={<Tasks key="triggers" triggers />}
            />
            <Route path="/gadgets" element={<Gadgets />} />
            <Route path="/gadgets/:pairingId" element={<Gadgets />} />
            <Route
              path="/tasks/new"
              element={<Chat key="new-task" newTask />}
            />
            <Route
              path="/tasks/:taskId"
              element={<Chat key={location.pathname} />}
            />
            <Route path="/rewind" element={<Rewind />} />
            <Route path="/about-you" element={<AboutYouPage />} />
            {extensions.pages.map(({ to, component: ExtensionPage }) => (
              <Route key={to} path={to} element={<ExtensionPage />} />
            ))}
            <Route path="/connections" element={<Connections />} />
            <Route path="/settings" element={<Settings />} />
            <Route
              path="*"
              element={
                <Page title="This page isn’t available.">
                  <Button label="Go to Main Chat" href="/app/" />
                </Page>
              }
            />
          </Routes>
        </Suspense>
      </AppShell>
      <HStack
        as="nav"
        aria-label="Mobile navigation"
        className="mobile-dock"
        hAlign="around"
      >
        {nav.map(({ to, label, icon: Icon }) => (
          <NavLink
            key={to}
            to={to}
            end={to === "/"}
            aria-label={label}
            title={label}
            className={({ isActive }) => (isActive ? "active" : "")}
          >
            <Icon />
          </NavLink>
        ))}
      </HStack>
    </>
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
  const { api, signOut } = useSession();
  const [name, setName] = useState("");
  const [avatar, setAvatar] = useState<number>();
  const [error, setError] = useState<unknown>();
  if (profile.isPending) return <AppOpening label="Opening your space…" />;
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
  if (!profile.data.onboarded)
    return (
      <VStack className="onboarding">
        <VStack className="welcome" gap={6}>
          <WelcomeMark />
          <VStack gap={2}>
            <p className="eyebrow">Meet Impo,</p>
            <h1>
              A proactive agent,
              <br />
              always around you.
            </h1>
            <p className="lede">
              Nice to meet you. I'd like a name too. What would you call me?
            </p>
          </VStack>
          <VStack className="welcome-art" hAlign="center" vAlign="center">
            <img src="/app/assets/robin.webp" alt="" />
          </VStack>
          <TextInput
            label="What would you call me?"
            placeholder="Name your agent..."
            width="100%"
            value={name}
            onChange={setName}
          />
          <AvatarChoice value={avatar} onChange={setAvatar} />
          {!!error && <ErrorNotice error={error} />}
          <Button
            label="Make yourself at home"
            variant="primary"
            width="100%"
            className="welcome-action"
            isDisabled={!name.trim() || avatar === undefined}
            clickAction={async () => {
              try {
                await api.mutate(
                  "/profile",
                  { assistantName: name, avatarIndex: avatar, onboarded: true },
                  "PATCH",
                );
                await profile.refetch();
              } catch (e) {
                setError(e);
              }
            }}
          />
        </VStack>
      </VStack>
    );
  return <Shell />;
}
function Account({ session }: { session: Session }) {
  const [cache] = useState(
    () =>
      new QueryClient({
        defaultOptions: {
          queries: {
            staleTime: 15000,
            retry: (count, error) =>
              count < 2 && (!(error instanceof ApiError) || error.retryable),
            refetchOnWindowFocus: true,
          },
          mutations: { retry: false },
        },
      }),
  );
  useEffect(
    () => () => {
      session.api.close();
      void cache.cancelQueries();
      cache.clear();
    },
    [session, cache],
  );
  return (
    <SessionContext.Provider value={session}>
      <QueryClientProvider client={cache}>
        <DesktopSession />
        <AccountRecovery>
          <ProfileGate />
        </AccountRecovery>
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
  const session = useMemo<Session>(() => {
    const api = new ImpoClient(userId!, (refresh) =>
      token.current({ skipCache: refresh }),
    );
    return {
      api,
      account: userId!,
      email: user?.primaryEmailAddress?.emailAddress || "",
      fixture: false,
      manageAccount: () => clerk.openUserProfile(),
      signOut: async () => {
        await window.impoDesktop?.disconnect(userId!);
        api.close();
        clearAccountStorage(userId!, localStorage);
        await clerk.signOut({ redirectUrl: "/app/" });
      },
    };
  }, [userId, sessionId, user?.primaryEmailAddress?.emailAddress]);
  return <Account key={`${userId}:${sessionId}`} session={session} />;
}
/** Study launch cover: warm paper, frosted water, the original mark, wordmark and slogan. */
function LaunchCover() {
  return (
    <VStack as="section" className="launch-cover" aria-label="Impo">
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
        <span className="launch-wordmark">Impo</span>
      </a>
      <VStack className="launch-slogan" gap={3}>
        <p>
          A proactive agent,
          <br />
          always around you.
        </p>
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
function Login() {
  const path = useLocation().pathname;
  return (
    <HStack className="login-page" gap={0}>
      <LaunchCover />
      <VStack className="login-form" vAlign="center">
        <VStack className="welcome" gap={6}>
          <WelcomeMark />
          <h1>Let's begin</h1>
          <DeletionStatus />
          {path.startsWith("/sign-up") ? (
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
          <p className="legal">
            By proceeding to use Impo, you agree to our{" "}
            <a href="/terms/">terms of use</a> and acknowledge that you have
            read our <a href="/privacy/">privacy policy</a>.
          </p>
        </VStack>
      </VStack>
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
  if (!isLoaded) return <AppOpening label="Getting Impo ready…" />;
  return isSignedIn ? (
    <SignedInAccount key={`${userId}:${sessionId}`} />
  ) : (
    <Login />
  );
}
function Fixture() {
  const [account, setAccount] = useState("alice");
  const session = useMemo<Session>(
    () => ({
      api: new ImpoClient(account, async () => `instant-dev-${account}`),
      account,
      email: `${account}@example.test`,
      fixture: true,
      manageAccount: () => setAccount((v) => (v === "alice" ? "bob" : "alice")),
      signOut: async () => {
        clearAccountStorage(account, localStorage);
        setAccount((v) => (v === "alice" ? "bob" : "alice"));
      },
    }),
    [account],
  );
  return <Account key={account} session={session} />;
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
  const AuthProvider = window.impoDesktop
    ? DesktopClerkProvider
    : ClerkProvider;
  return (
    <Boundary>
      <Theme theme={impoTheme} mode={appearance}>
        <style>{styles}</style>
        <BrowserRouter basename="/app">
          {fixture ? (
            <Fixture />
          ) : (
            <Suspense fallback={<AppOpening label="Opening sign-in…" />}>
              <AuthProvider
                publishableKey={key}
                signInUrl="/app/sign-in"
                signUpUrl="/app/sign-up"
                // Production is a private beta (Clerk access mode Waitlist).
                waitlistUrl="https://accounts.impo.ai/waitlist"
                signInFallbackRedirectUrl="/app/"
                signUpFallbackRedirectUrl="/app/"
                appearance={{
                  variables: {
                    colorPrimary:
                      materialColors.primary[resolved === "dark" ? 1 : 0],
                    colorNeutral: materialColors.text[resolved === "dark" ? 1 : 0],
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
                <Auth />
              </AuthProvider>
            </Suspense>
          )}
        </BrowserRouter>
      </Theme>
    </Boundary>
  );
}
