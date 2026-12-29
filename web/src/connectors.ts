import { t } from "./i18n/runtime";
import { useQuery } from "@tanstack/react-query";
import { useSession } from "./session";
import { ApiError, type ImpoClient } from "./api/client";
import type { Connector } from "./api/types";

/** `GET /connectors`: expired connectors first, and how many there are (contracts/client-protocol.md, Needs attention). */
export interface ConnectorList { connectors: Connector[]; expired: number; customAvailable?: boolean; catalogUnavailable?: boolean }
export const connectorShelfPath = "/connectors?include=custom_mcp";

export function connectorSections(connectors: readonly Connector[]) {
  const active = connectors.filter((app) => app.kind === "custom_mcp" || app.status !== "disconnected");
  const suggested = connectors.filter((app) => app.kind !== "custom_mcp" && app.status === "disconnected" && app.featured);
  return { active, suggested };
}

export function searchConnectors(connectors: readonly Connector[], query: string, locale: string) {
  const text = query.trim().toLocaleLowerCase(locale);
  const order = new Intl.Collator(locale, { sensitivity: "accent" });
  return connectors.filter((app) =>
    [app.name, app.toolkit, app.description ?? ""].some((value) => value.toLocaleLowerCase(locale).includes(text)),
  ).sort((a, b) => order.compare(a.name, b.name));
}

/** An older API rejects the opt-in query; preserve its Composio shelf and hide unsupported custom UI. */
export async function loadConnectorShelf(api: Pick<ImpoClient, "get">, signal?: AbortSignal): Promise<ConnectorList> {
  try { return await api.get<ConnectorList>(connectorShelfPath, signal); }
  catch (error) {
    if (!(error instanceof ApiError && error.status === 400 && error.code === "invalid_request")) throw error;
    return api.get<ConnectorList>("/connectors", signal);
  }
}

/** Connections that worked and now need reconnecting, as the server counts them; never counted here. */
export const expiredCount = (list: Pick<ConnectorList, "expired"> | undefined) =>
  list && Number.isInteger(list.expired) && list.expired > 0 ? list.expired : 0;

/** "2 connections need reconnecting" / "1 connection needs reconnecting". */
export const reconnectNotice = (count: number) =>
  t("connections.reconnectCount", { count });

/** The sidebar row's accessible name: "Connections, 2 need reconnecting". */
export const reconnectLabel = (label: string, count: number) =>
  t("connections.reconnectLabel", { label, count });

/**
 * The connector list the sidebar and the Connections page share: one `/connectors` query, read at
 * launch, re-read by every `connectors` sync notice (api/sync-logic.ts) and on return to the
 * foreground, never on a timer.
 */
export function useConnectors(enabled = true) {
  const { api } = useSession();
  return useQuery({
    queryKey: [connectorShelfPath], queryFn: ({ signal }) => loadConnectorShelf(api, signal),
    enabled, staleTime: Infinity, refetchOnWindowFocus: "always",
  });
}
