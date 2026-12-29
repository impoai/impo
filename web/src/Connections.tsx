import { useEffect, useState } from "react";
import { useQueryClient } from "@tanstack/react-query";
import { useLocation, useNavigate, useSearchParams } from "react-router";
import { ArrowUpRight, ChevronRight, CircleCheck, Monitor, RefreshCw, Search } from "lucide-react";
import { Banner } from "@astryxdesign/core/Banner";
import { FamilySpaceNote, useOpenGroupRole, useSpaceLine } from "./FamilyContext";
import { connectionsNote } from "./family";
import { interfaceLanguage, t } from "./i18n/runtime";
import { Button, Confirm, Empty, ErrorNotice, Eyebrow, HStack, Loading, Page, Row, TextInput, VStack, humanStatus } from "./ui";
import { useSession } from "./session";
import { connectorSections, expiredCount, reconnectNotice, searchConnectors, useConnectors } from "./connectors";
import type { Connector } from "./api/types";
import { ConnectorLogo } from "./ConnectorLogo";
import { CustomConnectorDialog } from "./CustomConnectorDialog";
import { useConnectorSignIn } from "./connector-sign-in";
import { groupPermissions } from "./group-permissions";

function appStatus(app: Connector) {
  return t("connections.connectionState", { status: app.status, fallback: humanStatus(app.status) }) +
    (app.email ? t("connections.email", { email: app.email }) : "");
}

function AppRows({ items, open }: { items: Connector[]; open: (app: Connector) => void }) {
  return <VStack gap={1}>
    {items.map((app) => <Button key={app.toolkit} label={app.name} variant="row" width="100%"
      className="settings-row connection-row" onClick={() => open(app)}>
      <HStack gap={3} vAlign="center" className="row-inner">
        <ConnectorLogo app={app} />
        <VStack className="grow" gap={1}>
          <span className="row-title">{app.name}</span>
          <small className={`row-detail connection-status ${app.status === "connected" ? "connected" : ""}`}>
            {app.status === "disconnected" && app.description ? app.description : appStatus(app)}
          </small>
        </VStack>
        {app.status === "connected" && <CircleCheck size={18} className="connection-check" aria-hidden="true" />}
        <ChevronRight className="row-chevron" strokeWidth={1.5} />
      </HStack>
    </Button>)}
  </VStack>;
}

export default function Connections() {
  const space = useSpaceLine();
  const { api, account } = useSession();
  const permissions = groupPermissions(api.owner, useOpenGroupRole());
  const [params, setParams] = useSearchParams();
  const navigate = useNavigate();
  const location = useLocation();
  const query = useConnectors();
  const startSignIn = useConnectorSignIn(api, useQueryClient());
  const seed = params.get("app") ?? "";
  const [search, setSearch] = useState(seed);
  const [error, setError] = useState<{ toolkit: string; cause: unknown }>();
  const [pending, setPending] = useState<string>();
  const [custom, setCustom] = useState<string>();
  useEffect(() => setSearch(seed), [seed]);
  useEffect(() => setCustom(undefined), [api.scope]);

  const browsing = params.get("browse") === "1" || !!seed;
  const toolkit = params.get("connector");
  const apps = query.data?.connectors ?? [];
  const selected = toolkit ? apps.find((app) => app.toolkit === toolkit) : undefined;
  const { active, suggested } = connectorSections(apps);
  const matches = browsing && !toolkit ? searchConnectors(apps, search, interfaceLanguage()) : [];
  const expired = expiredCount(query.data);
  const canManage = selected && permissions.managesItem(selected.author);
  const customApp = apps.find((app) => app.toolkit === custom);

  function advance(next: URLSearchParams) {
    setParams(next, { state: { appsParent: true } });
  }

  function back() {
    if (location.state?.appsParent === true) {
      navigate(-1);
      return;
    }
    const next = new URLSearchParams(params);
    if (toolkit) next.delete("connector");
    else { next.delete("browse"); next.delete("app"); }
    setParams(next, { replace: true });
  }

  function open(app: Connector) {
    if (app.kind === "custom_mcp") {
      setCustom(app.toolkit);
      return;
    }
    const next = new URLSearchParams(params);
    next.set("connector", app.toolkit);
    advance(next);
  }

  async function update(app: Connector, refreshOnly = false) {
    if (pending) return;
    setPending(app.toolkit);
    setError(undefined);
    try {
      if (refreshOnly) {
        if (permissions.managesItem(app.author)) await api.mutate(`/connectors/${encodeURIComponent(app.toolkit)}/refresh`);
        await query.refetch();
      } else await startSignIn(app.toolkit);
    } catch (cause) {
      setError({ toolkit: app.toolkit, cause });
    } finally {
      setPending(undefined);
    }
  }

  const loading = query.isPending && <Loading />;
  const readError = query.error && <ErrorNotice error={query.error} retry={() => void query.refetch()} />;
  return <>
    {toolkit ? <Page title={selected?.name ?? t("app.connections")} space={space} onBack={back}>
      {loading}
      {readError}
      {selected ? <VStack gap={4}>
        <HStack gap={3} vAlign="center">
          <ConnectorLogo app={selected} />
          <VStack gap={1}>
            <p className={`connection-status ${selected.status === "connected" ? "connected" : ""}`}>{appStatus(selected)}</p>
            {selected.author && <small className="muted">{t("connections.connectedBy", { name: selected.author.name })}</small>}
          </VStack>
        </HStack>
        {selected.description && <p>{selected.description}</p>}
        <HStack gap={2} wrap="wrap">
          {selected.kind === "custom_mcp" ? <Button label={t("connections.manage")} onClick={() => setCustom(selected.toolkit)} /> : <>
            {selected.status !== "connected" && (selected.status === "disconnected" || canManage) &&
              <Button label={t(selected.status === "expired" ? "connections.reconnect" : "connections.connect")}
                icon={<ArrowUpRight />} variant="primary" isDisabled={!!pending}
                onClick={() => void update(selected)} />}
            <Button label={t("connections.refresh")} icon={<RefreshCw />} variant="secondary"
              isDisabled={!!pending} onClick={() => void update(selected, true)} />
            {canManage && ["connected", "pending", "expired"].includes(selected.status) && <Confirm
              title={t("connections.disconnectName", { name: selected.name })}
              description={t("connections.yourAgentWillNoLonger")}
              label={t("connections.disconnect")}
              triggerVariant="secondary"
              isDisabled={!!pending}
              action={async () => {
                const latest = query.data?.connectors.find((app) => app.toolkit === selected.toolkit);
                if (!latest || !permissions.managesItem(latest.author)) return;
                await api.mutate(`/connectors/${encodeURIComponent(latest.toolkit)}`, {}, "DELETE");
                void query.refetch();
              }}
            />}
          </>}
        </HStack>
        {selected.kind !== "custom_mcp" && selected.status !== "connected" &&
          <small className="settings-help muted">{t("connections.authorizeNote")}</small>}
        {pending === selected.toolkit && <Loading />}
        {error?.toolkit === selected.toolkit && <ErrorNotice error={error.cause} />}
      </VStack> : query.data && <p className="muted">{t("connections.appUnavailable")}</p>}
    </Page> : browsing ? <Page title={t("connections.allApps")} space={space} onBack={back}>
      <TextInput label={t("connections.searchApps")} value={search} onChange={setSearch} width="100%" hasClear />
      {loading}
      {readError}
      {query.data && (matches.length
        ? <AppRows items={matches} open={open} />
        : <Empty title={search.trim() ? t("connections.noAppsMatchSearch", { search }) : t("connections.noAppsAvailableYet")}
          body={search.trim() ? t("connections.tryAnotherNameOrClear") : t("connections.refreshCheckWhichAppsAre")} />)}
    </Page> : <Page title={t("app.connections")} space={space}
      description={t("connections.chooseWhatYourAgentCan")}
      actions={<HStack gap={2} wrap="wrap">
        {query.data?.customAvailable && <Button label={t("connections.addCustomConnector")} variant="secondary" onClick={() => setCustom("new")} />}
        <Button label={t("connections.refresh")} icon={<RefreshCw />} variant="secondary" isLoading={query.isFetching}
          onClick={() => void query.refetch()} />
      </HStack>}>
      <FamilySpaceNote text={connectionsNote} />
      {expired > 0 && <Banner status="error" title={reconnectNotice(expired)}
        description={t("connections.yourAgentCanTUse")} collapsible={false} data-testid="connections-expired" />}
      {loading}
      {readError}
      {active.length > 0 && <AppRows items={active} open={open} />}
      {suggested.length > 0 && <VStack gap={2} as="section" aria-label={t("connections.suggestedApps")}>
        <Eyebrow>{t("connections.suggestedApps")}</Eyebrow>
        <AppRows items={suggested} open={open} />
      </VStack>}
      {query.data && <Button label={t("connections.browseAll", { count: apps.length })} icon={<Search />}
        variant="secondary" onClick={() => advance(new URLSearchParams({ browse: "1" }))} />}
      {query.data?.catalogUnavailable && <ErrorNotice error={t("connections.appCatalogTemporarilyUnavailableYour")} />}
      {window.impoDesktop && <Row title={t("connections.thisComputer")} icon={Monitor} href="/settings#computer" />}
      <p className="settings-help muted">{t("connections.phonePermissions")}</p>
    </Page>}
    {(custom === "new" || customApp) && <CustomConnectorDialog key={account} connector={customApp}
      editable={custom === "new" || permissions.managesItem(customApp?.author)}
      close={() => setCustom(undefined)} changed={() => query.refetch()} />}
  </>;
}
