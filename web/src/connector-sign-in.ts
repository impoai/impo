import { useEffect, useRef } from "react";
import type { QueryClient } from "@tanstack/react-query";
import { safeHTTPS, type ImpoClient } from "./api/client";
import type { Connector } from "./api/types";
import { connectorShelfPath } from "./connectors";
import { t } from "./i18n/runtime";

export function useConnectorSignIn(api: ImpoClient, cache: QueryClient) {
  const lifecycle = useRef<AbortSignal>(undefined);
  const signingIn = useRef(new Map<string, { expiresAt: number }>());
  useEffect(() => {
    const pending = signingIn.current;
    const controller = new AbortController();
    const checking = new Set<string>();
    lifecycle.current = controller.signal;
    const refresh = () => {
      if (document.visibilityState !== "visible") return;
      for (const [toolkit, attempt] of pending) {
        if (checking.has(toolkit)) continue;
        if (Date.now() >= attempt.expiresAt) {
          pending.delete(toolkit);
          continue;
        }
        checking.add(toolkit);
        void api.mutate<Connector>(`/connectors/${encodeURIComponent(toolkit)}/refresh`, {}, "POST", controller.signal)
          .then((status) => {
            if (pending.get(toolkit) === attempt && status.status !== "pending") pending.delete(toolkit);
            return cache.invalidateQueries({ queryKey: [connectorShelfPath] });
          })
          .catch(() => undefined)
          .finally(() => checking.delete(toolkit));
      }
    };
    window.addEventListener("focus", refresh);
    document.addEventListener("visibilitychange", refresh);
    return () => {
      controller.abort();
      pending.clear();
      window.removeEventListener("focus", refresh);
      document.removeEventListener("visibilitychange", refresh);
    };
  }, [api, cache]);

  return async (toolkit: string) => {
    const signal = lifecycle.current;
    if (!signal || signal.aborted) return false;
    const desktop = window.impoDesktop;
    const popup = desktop ? null : window.open("about:blank", "_blank");
    if (!desktop && !popup) throw new Error(t("connections.allowPopWindowsThenTry"));
    if (popup) popup.opener = null;
    try {
      const result = await api.mutate<{ redirectURL: string; expiresAt: string }>(
        `/connectors/${encodeURIComponent(toolkit)}/connect`, {}, "POST", signal,
      );
      signal.throwIfAborted();
      api.controller.signal.throwIfAborted();
      const url = safeHTTPS(result.redirectURL);
      if (!url) throw new Error(t("connections.serviceReturnedInvalidSignLink"));
      const expiresAt = Date.parse(result.expiresAt);
      const attempt = { expiresAt: Number.isFinite(expiresAt) ? expiresAt : Date.now() + 20 * 60_000 };
      signingIn.current.set(toolkit, attempt);
      if (desktop) {
        await desktop.openExternal(url).catch(() => {
          if (signingIn.current.get(toolkit) === attempt) signingIn.current.delete(toolkit);
          throw new Error(t("desktop.main.couldNotOpenYourBrowser"));
        });
      } else if (popup) popup.location.href = url;
      if (signal.aborted || api.controller.signal.aborted) return false;
      void cache.invalidateQueries({ queryKey: [connectorShelfPath] });
      return true;
    } catch (error) {
      popup?.close();
      if (signal.aborted || api.controller.signal.aborted) return false;
      throw error;
    }
  };
}
