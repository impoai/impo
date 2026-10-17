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
import { useApiQuery, useSession } from "./session";
import type { Connector } from "./api/types";
import { safeHTTPS } from "./api/client";
export default function Connections() {
  const { api } = useSession();
  const [params] = useSearchParams();
  const query = useApiQuery<{ connectors: Connector[] }>("/connectors");
  const [search, setSearch] = useState(params.get("app") ?? "");
  const [error, setError] = useState<unknown>();
  const [pending, setPending] = useState<string>();
  const matches =
    query.data?.connectors.filter((c) =>
      `${c.toolkit} ${c.name} ${c.description}`
        .toLowerCase()
        .includes(search.toLowerCase()),
    ) || [];
  const timer = useRef<ReturnType<typeof setInterval>>(undefined);
  const alive = useRef(true);
  useEffect(() => {
    alive.current = true;
    const refresh = () => void query.refetch();
    window.addEventListener("focus", refresh);
    return () => {
      alive.current = false;
      clearInterval(timer.current);
      window.removeEventListener("focus", refresh);
    };
  }, []);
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
      await query.refetch();
      clearInterval(timer.current);
      let tries = 0;
      timer.current = setInterval(async () => {
        if (++tries > 60) {
          clearInterval(timer.current);
          return;
        }
        try {
          const status = await api.mutate<Connector>(
            `/connectors/${c.toolkit}/refresh`,
          );
          if (!alive.current) return;
          if (status.status !== "pending") {
            clearInterval(timer.current);
            await query.refetch();
            setPending(undefined);
          }
        } catch {
          clearInterval(timer.current);
          await query.refetch();
          setPending(undefined);
        }
      }, 3000);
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
      eyebrow="Connections"
      description="Choose what your agent can read from your connected accounts. When you ask, the relevant results are sent to Impo and its AI service to answer you. Connect an account and ask Impo to work in it for you."
      actions={
        <Button
          label="Refresh"
          icon={<RefreshCw />}
          variant="secondary"
          isLoading={query.isFetching}
          onClick={() => void query.refetch()}
        />
      }
    >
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
              {c.status === "connected" ? (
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
      <p className="settings-help muted">
        Phone permissions, including Health, contacts and location, are managed
        in the Impo app for iPhone or Android. Authorize in the secure browser,
        then return here. Your account is connected only after the server
        verifies it.
      </p>
    </Page>
  );
}
