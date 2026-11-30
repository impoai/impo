import { createContext, useContext, useMemo, type ReactNode } from "react";
import { BrowserRouter, Routes, Route, useLocation } from "react-router";
import {
  ClerkProvider,
  SignIn,
  SignUp,
  useAuth,
  useClerk,
  useUser,
} from "@clerk/react";
import { Theme } from "@astryxdesign/core/theme";
import { AppShell } from "@astryxdesign/core/AppShell";
import { TopNav, TopNavItem } from "@astryxdesign/core/TopNav";
import { Button } from "@astryxdesign/core/Button";
import { VStack, HStack } from "@astryxdesign/core/Stack";
import { Text } from "@astryxdesign/core/Text";
import {
  SegmentedControl,
  SegmentedControlItem,
} from "@astryxdesign/core/SegmentedControl";
import { useMediaQuery } from "@astryxdesign/core/hooks";
import { impoTheme } from "../../src/generated/impo";
import { ImpoMark } from "../../src/ImpoMark";
import {
  AppearanceProvider,
  appearanceValue,
  useAppearance,
} from "../../src/appearance";
import { Home, Quickstart, APIReference } from "./Docs";
import { DeveloperGate } from "./Registration";
import { Keys } from "./Keys";
import {
  CreateProduct,
  ProductPage,
  Products,
  type ProductTab,
} from "./Products";
import { client, type RequestAPI } from "./api";
import { Page } from "./ui";

const fixture =
  import.meta.env.DEV &&
  import.meta.env.VITE_IMPO_DEVELOPER_FIXTURE === "1" &&
  ["127.0.0.1", "localhost"].includes(location.hostname);
const key =
  import.meta.env.VITE_CLERK_PUBLISHABLE_KEY || "pk_live_Y2xlcmsuaW1wby5haSQ";
type Session = {
  id?: string;
  account: string;
  loaded: boolean;
  api: RequestAPI;
  signOut?: () => void;
};
const SessionContext = createContext<Session | null>(null);
function Identity({ children }: { children: ReactNode }) {
  const { getToken, isLoaded, userId } = useAuth();
  const { user } = useUser();
  const clerk = useClerk();
  const api = useMemo(() => client(getToken), [getToken]);
  return (
    <SessionContext
      value={{
        id: userId || undefined,
        account:
          user?.primaryEmailAddress?.emailAddress ||
          user?.fullName ||
          "your Impo account",
        loaded: isLoaded,
        api,
        signOut: () => {
          void clerk.signOut({ redirectUrl: "/developers/" });
        },
      }}
    >
      {children}
    </SessionContext>
  );
}
function FixtureIdentity({ children }: { children: ReactNode }) {
  const api = useMemo(() => client(async () => "instant-dev-alice"), []);
  return (
    <SessionContext
      value={{
        id: "local-developer-fixture",
        account: "Alice · local test account",
        loaded: true,
        api,
      }}
    >
      {children}
    </SessionContext>
  );
}
function Protected({
  children,
}: {
  children: (session: Session) => ReactNode;
}) {
  const session = useContext(SessionContext)!;
  const location = useLocation();
  if (!session.loaded)
    return (
      <Page title="Opening your account">
        <Text role="status">Loading sign-in…</Text>
      </Page>
    );
  if (!session.id)
    return (
      <Page
        title="Sign in to continue"
        description="Use your Impo account to manage API keys and products."
      >
        <Button
          label="Sign in or create an account"
          variant="primary"
          href={`/developers/sign-in?redirect_url=${encodeURIComponent("/developers" + location.pathname + location.search)}`}
        />
      </Page>
    );
  return (
    <VStack key={session.id + location.pathname} gap={0}>
      {children(session)}
    </VStack>
  );
}
/** System, Light or Dark, shared with impo.ai and the Web app through `impo:appearance`. */
function AppearanceControl() {
  const { appearance, setAppearance } = useAppearance();
  return (
    <SegmentedControl
      label="Appearance"
      size="sm"
      value={appearance}
      onChange={(value) => setAppearance(appearanceValue(value))}
    >
      <SegmentedControlItem value="system" label="System" />
      <SegmentedControlItem value="light" label="Light" />
      <SegmentedControlItem value="dark" label="Dark" />
    </SegmentedControl>
  );
}
function Shell() {
  const location = useLocation();
  const session = useContext(SessionContext)!;
  const mobile = useMediaQuery("(max-width: 768px)");
  const { appearance } = useAppearance();
  return (
    <Theme theme={impoTheme} mode={appearance}>
      <style>{`.developer-brand .impo-mark { width: var(--spacing-5); height: var(--spacing-8); display: block; } .developer-brand .impo-mark-body { fill: #264D3D; } .developer-brand .impo-mark-dot { fill: #E0914D; }`}</style>
      <AppShell
        height="auto"
        variant="section"
        contentPadding={0}
        topNav={
          <TopNav
            label="Developer navigation"
            heading={
              <HStack gap={2} vAlign="center" className="developer-brand">
                <ImpoMark />
                <Button
                  label={mobile ? "Developers" : "Impo Developers"}
                  variant="ghost"
                  href="/developers/"
                />
              </HStack>
            }
            startContent={
              mobile ? undefined : (
                <>
                  <TopNavItem
                    label="Docs"
                    href="/developers/docs"
                    isSelected={location.pathname.startsWith("/docs")}
                  />
                  <TopNavItem
                    label="API keys"
                    href="/developers/keys"
                    isSelected={location.pathname === "/keys"}
                  />
                  <TopNavItem
                    label="Products"
                    href="/developers/products"
                    isSelected={location.pathname.startsWith("/products")}
                  />
                  <TopNavItem
                    label="Profile"
                    href="/developers/profile"
                    isSelected={location.pathname === "/profile"}
                  />
                </>
              )
            }
            endContent={
              <HStack gap={2} vAlign="center">
                {!mobile && <AppearanceControl />}
                {session.id ? (
                  <>
                    {!mobile && (
                      <Text type="supporting" color="secondary">
                        {session.account}
                      </Text>
                    )}
                    {session.signOut && (
                      <Button
                        label="Sign out"
                        variant="ghost"
                        size="sm"
                        onClick={session.signOut}
                      />
                    )}
                  </>
                ) : (
                  <Button
                    label="Sign in"
                    href="/developers/products"
                    size="sm"
                  />
                )}
              </HStack>
            }
          />
        }
      >
        {mobile && (
          <HStack gap={2} padding={3} style={{ flexWrap: "wrap" }}>
            <Button
              label="Docs"
              href="/developers/docs"
              variant="ghost"
              size="sm"
            />
            <Button
              label="API keys"
              href="/developers/keys"
              variant="ghost"
              size="sm"
            />
            <Button
              label="Products"
              href="/developers/products"
              variant="ghost"
              size="sm"
            />
            <Button
              label="Profile"
              href="/developers/profile"
              variant="ghost"
              size="sm"
            />
            <AppearanceControl />
          </HStack>
        )}
        <Routes>
          <Route path="/" element={<Home />} />
          <Route path="/docs" element={<Quickstart />} />
          <Route path="/docs/api" element={<APIReference />} />
          <Route
            path="/keys"
            element={
              <Protected>
                {(s) => (
                  <DeveloperGate api={s.api} email={s.account}>
                    <Keys api={s.api} />
                  </DeveloperGate>
                )}
              </Protected>
            }
          />
          <Route
            path="/products"
            element={
              <Protected>
                {(s) => (
                  <DeveloperGate api={s.api} email={s.account}>
                    <Products api={s.api} />
                  </DeveloperGate>
                )}
              </Protected>
            }
          />
          <Route
            path="/products/new"
            element={
              <Protected>
                {(s) => (
                  <DeveloperGate api={s.api} email={s.account}>
                    <CreateProduct api={s.api} />
                  </DeveloperGate>
                )}
              </Protected>
            }
          />
          {(
            [
              ["/products/:id", "manifest"],
              ["/products/:id/manifest", "editor"],
              ["/products/:id/units", "units"],
            ] as [string, ProductTab][]
          ).map(([path, tab]) => (
            <Route
              key={path}
              path={path}
              element={
                <Protected>
                  {(s) => (
                    <DeveloperGate api={s.api} email={s.account}>
                      <ProductPage api={s.api} tab={tab} />
                    </DeveloperGate>
                  )}
                </Protected>
              }
            />
          ))}
          <Route
            path="/profile"
            element={
              <Protected>
                {(s) => <DeveloperGate api={s.api} email={s.account} edit />}
              </Protected>
            }
          />
          <Route
            path="/sign-in/*"
            element={
              <Page title="Welcome to Impo Developers">
                <SignIn
                  routing="path"
                  path="/developers/sign-in"
                  signUpUrl="/developers/sign-up"
                />
              </Page>
            }
          />
          <Route
            path="/sign-up/*"
            element={
              <Page title="Create your Impo account">
                <SignUp
                  routing="path"
                  path="/developers/sign-up"
                  signInUrl="/developers/sign-in"
                />
              </Page>
            }
          />
          <Route
            path="*"
            element={
              <Page title="Page not found">
                <Button label="Back to developers" href="/developers/" />
              </Page>
            }
          />
        </Routes>
      </AppShell>
    </Theme>
  );
}
export default function App() {
  return (
    <AppearanceProvider>
      <BrowserRouter basename="/developers">
        {fixture ? (
          <FixtureIdentity>
            <Shell />
          </FixtureIdentity>
        ) : (
          <ClerkProvider
            publishableKey={key}
            signInUrl="/developers/sign-in"
            signUpUrl="/developers/sign-up"
            signInFallbackRedirectUrl="/developers/products"
            signUpFallbackRedirectUrl="/developers/products"
          >
            <Identity>
              <Shell />
            </Identity>
          </ClerkProvider>
        )}
      </BrowserRouter>
    </AppearanceProvider>
  );
}
