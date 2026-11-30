import { useEffect } from "react";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useSession } from "./session";
import { ApiError, type ImpoClient } from "./api/client";
import type { Connector } from "./api/types";

/** `GET /connectors`: expired connectors first, and how many there are (contracts/client-protocol.md, Needs attention). */
export interface ConnectorList { connectors: Connector[]; expired: number; customAvailable?: boolean; catalogUnavailable?: boolean }
export const connectorShelfPath = "/connectors?include=custom_mcp";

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
  `${count} ${count === 1 ? "connection needs" : "connections need"} reconnecting`;

/** The sidebar row's accessible name: "Connections, 2 need reconnecting". */
export const reconnectLabel = (label: string, count: number) =>
  `${label}, ${count} ${count === 1 ? "needs" : "need"} reconnecting`;

/**
 * The connector list the sidebar and the Connections page share: one `/connectors` query, read at
 * launch, re-read by every `connectors` sync notice (api/sync-logic.ts) and on return to the
 * foreground, never on a timer.
 */
export function useConnectors() {
  const cache = useQueryClient();
  const { api } = useSession();
  useEffect(() => {
    const back = () => {
      if (document.visibilityState === "visible") void cache.invalidateQueries({ queryKey: [connectorShelfPath] });
    };
    document.addEventListener("visibilitychange", back); window.addEventListener("focus", back);
    return () => { document.removeEventListener("visibilitychange", back); window.removeEventListener("focus", back); };
  }, [cache]);
  return useQuery({ queryKey: [connectorShelfPath], queryFn: ({ signal }) => loadConnectorShelf(api, signal) });
}
