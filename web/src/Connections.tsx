import { FamilySpaceNote, useSpaceLine } from "./FamilyContext";
import { connectionsNote } from "./family";
import { useEffect, useRef, useState } from "react";
import { useSearchParams } from "react-router";
import { Plug, ArrowUpRight, RefreshCw, Monitor } from "lucide-react";
import {
  Page,
  VStack,
  HStack,
  Button,
  Loading,
  ErrorNotice,
  TextInput,
  Confirm,
  Empty,
  Eyebrow,
  Row,
  humanStatus,
} from "./ui";
import { useSession } from "./session";
import { expiredCount, reconnectNotice, useConnectors } from "./connectors";
import { Banner } from "@astryxdesign/core/Banner";
import type { Connector } from "./api/types";
import { safeHTTPS } from "./api/client";
import { CustomConnectorDialog } from "./CustomConnectorDialog";
export default function Connections() {
  const space = useSpaceLine();
  const { api, account } = useSession();
  const [params] = useSearchParams();
  const query = useConnectors();
  const [search, setSearch] = useState(params.get("app") ?? "");
  const [error, setError] = useState<unknown>();
  const [pending, setPending] = useState<string>();
  const [custom, setCustom] = useState<Connector | "new">();
  useEffect(() => setCustom(undefined), [account]);
  // The server lists connections that need reconnecting first and counts them; keep its order.
  const expired = expiredCount(query.data);
  const matches =
    query.data?.connectors.filter((c) =>
      `${c.toolkit} ${c.name} ${c.description}`
        .toLowerCase()
        .includes(search.toLowerCase()),
    ) || [];
  const alive = useRef(true);
  /**
   * Sign-ins started here and not yet finished, by toolkit, until their link expires. The server
   * learns that a sign-in finished only when asked (`POST /connectors/<toolkit>/refresh`), so it is
   * asked once each time the person comes back to this window, never on a timer; its answer
   * announces `connectors` and the change stream re-reads the list (contracts/sync.md).
   */
  const signingIn = useRef(new Map<string, number>());
  useEffect(() => {
    alive.current = true;
    const back = () => {
      if (document.visibilityState !== "visible") return;
      for (const [toolkit, expiresAt] of signingIn.current) {
        if (Date.now() >= expiresAt) {
          signingIn.current.delete(toolkit);
          continue;
        }
        void api
          .mutate<Connector>(`/connectors/${toolkit}/refresh`)
          .then((status) => {
            if (status.status !== "pending") signingIn.current.delete(toolkit);
          })
          .catch(() => signingIn.current.delete(toolkit));
      }
    };
    window.addEventListener("focus", back);
    document.addEventListener("visibilitychange", back);
    return () => {
      alive.current = false;
      window.removeEventListener("focus", back);
      document.removeEventListener("visibilitychange", back);
    };
  }, [api]);
  async function connect(c: Connector) {
    const desktop = window.impoDesktop;
    const popup = desktop ? null : window.open("about:blank", "_blank");
    if (popup) popup.opener = null;
    setPending(c.toolkit);
    setError(undefined);
    try {
      const result = await api.mutate<{
        redirectURL: string;
        expiresAt: string;
      }>(`/connectors/${c.toolkit}/connect`);
      if (!alive.current) {
        popup?.close();
        return;
      }
      const url = safeHTTPS(result.redirectURL);
      if (!url)
        throw new Error("The service returned an invalid sign-in link.");
      if (desktop) {
        await desktop.openExternal(url).catch(() => {
          throw new Error("Could not open your browser. Try connecting again.");
        });
      } else if (popup) popup.location.href = url;
      else {
        setError(new Error("Allow pop-up windows, then try connecting again."));
        return;
      }
      const expiresAt = Date.parse(result.expiresAt);
      signingIn.current.set(
        c.toolkit,
        Number.isFinite(expiresAt) ? expiresAt : Date.now() + 20 * 60_000,
      );
      await query.refetch();
    } catch (e) {
      popup?.close();
      setError(e);
    } finally {
      if (alive.current) setPending(undefined);
    }
  }
  return (
    <Page
      title="Make a little more possible."
      topTitle="Connections"
      space={space}
      eyebrow="Connections"
      description="Choose what your agent can read from your connected accounts. When you ask, the relevant results are sent to Impo and its AI service to answer you. Connect an account and ask Impo to work in it for you."
      actions={
        <HStack gap={2} wrap="wrap">
        <Button label="Add custom connector" variant="secondary" isDisabled={query.data?.customAvailable === false} onClick={() => setCustom("new")} />
        <Button
          label="Refresh"
          icon={<RefreshCw />}
          variant="secondary"
          isLoading={query.isFetching}
          onClick={() => void query.refetch()}
        />
        </HStack>
      }
    >
      <FamilySpaceNote text={connectionsNote} />
      {expired > 0 && (
        <Banner
          status="error"
          title={reconnectNotice(expired)}
          description="Your agent can't use them until you reconnect. Reconnect each one below."
          collapsible={false}
          data-testid="connections-expired"
        />
      )}
      <TextInput
        label="Search apps"
        value={search}
        onChange={setSearch}
        width="100%"
        hasClear
      />
      {!!error && <ErrorNotice error={error} />}
      {query.isPending ? (
        <Loading />
      ) : query.error ? (
        <ErrorNotice error={query.error} retry={() => void query.refetch()} />
      ) : !matches.length ? (
        <Empty
          title={
            search ? `No apps match “${search}”.` : "No apps available yet."
          }
          body={
            search
              ? "Try another name or clear your search."
              : "Refresh to check which apps are available."
          }
        />
      ) : (
        <VStack gap={3}>
          <Eyebrow>Apps</Eyebrow>
          {matches.map((c) => (
            <HStack
              className="connection-row"
              gap={3}
              key={c.toolkit}
              vAlign="center"
            >
              <span className="connection-icon">
                {safeHTTPS(c.logoURL) ? (
                  <img src={safeHTTPS(c.logoURL)} alt="" loading="lazy" />
                ) : (
                  <Plug strokeWidth={1.5} />
                )}
              </span>
              <VStack className="grow" gap={1}>
                <span className="row-title">{c.name}</span>
                <small className="row-detail">{c.description}</small>
                <small
                  className={`row-detail connection-status ${c.status === "connected" ? "connected" : ""}`}
                >
                  {humanStatus(c.status)}
                  {c.email ? ` · ${c.email}` : ""}
                </small>
              </VStack>
              {c.kind === "custom_mcp" ? <Button label="Manage" variant="secondary" onClick={() => setCustom(c)} /> : c.status === "connected" ? (
                <Confirm
                  title={`Disconnect ${c.name}?`}
                  description="Your agent will no longer be able to use this connection. You can connect it again later."
                  label="Disconnect"
                  triggerVariant="secondary"
                  action={async () => {
                    await api.mutate(`/connectors/${c.toolkit}`, {}, "DELETE");
                    await query.refetch();
                  }}
                />
              ) : (
                <Button
                  label={
                    c.status === "pending"
                      ? "Check connection"
                      : c.status === "expired"
                        ? "Reconnect"
                        : "Connect"
                  }
                  icon={<ArrowUpRight />}
                  variant="secondary"
                  isLoading={pending === c.toolkit}
                  onClick={() =>
                    c.status === "pending"
                      ? void api
                          .mutate(`/connectors/${c.toolkit}/refresh`)
                          .then(() => query.refetch())
                          .catch(setError)
                      : void connect(c)
                  }
                />
              )}
            </HStack>
          ))}
        </VStack>
      )}
      {window.impoDesktop && (
        <>
          <hr className="rule" />
          <Row title="This computer" icon={Monitor} href="/settings#computer" />
        </>
      )}
      {query.data?.catalogUnavailable && <ErrorNotice error={new Error("The app catalog is temporarily unavailable. Your custom connections are still available.")} />}
      {custom && <CustomConnectorDialog key={account} connector={custom === "new" ? undefined : custom} close={() => setCustom(undefined)} changed={() => query.refetch()} />}
      <p className="settings-help muted">
        Phone permissions, including Health, contacts and location, are managed
        in the Impo app for iPhone or Android. Authorize in the secure browser,
        then return here. Your account is connected only after the server
        verifies it.
      </p>
    </Page>
  );
}
