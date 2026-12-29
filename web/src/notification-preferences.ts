import { useEffect, useRef, useState } from "react";
import { useQuery, type QueryClient } from "@tanstack/react-query";
import { ApiError, type ImpoClient } from "./api/client";
import { alertCategories, type AlertCategory } from "./push-logic";
import { closePushCategory } from "./push-notifications";
import { useAccountRequests } from "./session";

type Preferences = Partial<Record<AlertCategory, boolean>>;
const path = "/notifications/settings";
const preferenceKey = [path];
const pendingKey = ["notification-preferences-pending"];
const errorKey = ["notification-preferences-error"];
const storageKey = (account: string) => `impo:notification-preferences:${encodeURIComponent(account)}:`;

function preferences(value: unknown): Preferences {
  if (!value || typeof value !== "object") return {};
  return Object.fromEntries(alertCategories.flatMap((key) => {
    const enabled = Reflect.get(value, key);
    return typeof enabled === "boolean" ? [[key, enabled]] : [];
  }));
}

function read(account: string) {
  try {
    const value = JSON.parse(localStorage.getItem(storageKey(account)) ?? "null");
    return { saved: value?.saved ? preferences(value.saved) : undefined, pending: preferences(value?.pending) };
  } catch {
    return { pending: {} };
  }
}

function keep(api: ImpoClient, saved: Preferences | undefined, pending: Preferences) {
  if (api.controller.signal.aborted) return;
  try {
    localStorage.setItem(storageKey(api.account), JSON.stringify({ saved, pending }));
  } catch {}
}

export function remainingPreferences(sent: Preferences, latest: Preferences): Preferences {
  return Object.fromEntries(Object.entries(latest).filter(([key, value]) => sent[key as AlertCategory] !== value));
}

function usePending(api: ImpoClient, cache: QueryClient) {
  return useQuery({
    queryKey: pendingKey,
    queryFn: () => read(api.account).pending,
    initialData: () => read(api.account).pending,
    enabled: false,
    gcTime: Infinity,
  }, cache).data;
}

export function useNotificationPreferences() {
  const { api, cache } = useAccountRequests();
  const pending = usePending(api, cache);
  const server = useQuery({
    queryKey: preferenceKey,
    initialData: () => read(api.account).saved,
    queryFn: async ({ signal }) => {
      const saved = await api.get<Preferences>(path, signal);
      if (!signal.aborted) keep(api, saved, cache.getQueryData<Preferences>(pendingKey) ?? {});
      return saved;
    },
    staleTime: 0,
    refetchOnWindowFocus: true,
    refetchOnReconnect: true,
  }, cache);
  const error = useQuery({
    queryKey: errorKey,
    queryFn: () => ({ error: null as unknown }),
    enabled: false,
    gcTime: Infinity,
  }, cache).data?.error;
  const retry = () => cache.setQueryData(errorKey, { error: null });
  const set = (category: AlertCategory, enabled: boolean) => {
    const next = { ...cache.getQueryData<Preferences>(pendingKey), [category]: enabled };
    keep(api, cache.getQueryData<Preferences>(preferenceKey), next);
    cache.setQueryData(pendingKey, next);
    retry();
    if (!enabled) {
      void closePushCategory(category);
      void window.impoDesktop?.clearNoticeCategory?.(category).catch(() => {});
    }
  };
  return {
    ...server,
    data: server.data && { ...server.data, ...pending },
    waiting: Object.keys(pending).length > 0,
    set,
    syncError: error,
    retry,
  };
}

export function NotificationPreferenceSync({ api, cache }: { api: ImpoClient; cache: QueryClient }) {
  const pending = usePending(api, cache);
  const failure = useQuery({
    queryKey: errorKey,
    queryFn: () => ({ error: null as unknown }),
    enabled: false,
    gcTime: Infinity,
  }, cache).data?.error;
  const [retry, setRetry] = useState(0);
  const inFlight = useRef(false);
  const retryTimer = useRef<number>(undefined);
  useEffect(() => () => window.clearTimeout(retryTimer.current), []);
  useEffect(() => {
    if (!Object.keys(pending).length || inFlight.current || failure) return;
    const wake = () => setRetry((value) => value + 1);
    if (!navigator.onLine) {
      window.addEventListener("online", wake, { once: true });
      return () => window.removeEventListener("online", wake);
    }
    if (retryTimer.current !== undefined) return;
    inFlight.current = true;
    void (async () => {
      try {
        await cache.cancelQueries({ queryKey: preferenceKey });
        const saved = await api.mutate<Preferences>(path, pending, "PATCH", AbortSignal.timeout(10000));
        await cache.cancelQueries({ queryKey: preferenceKey });
        if (api.controller.signal.aborted) return;
        const next = remainingPreferences(pending, cache.getQueryData<Preferences>(pendingKey) ?? {});
        keep(api, saved, next);
        cache.setQueryData(preferenceKey, saved);
        cache.setQueryData(pendingKey, next);
      } catch (error) {
        if (api.controller.signal.aborted) return;
        if (error instanceof ApiError && !error.retryable) {
          cache.setQueryData(errorKey, { error });
        } else {
          retryTimer.current = window.setTimeout(() => {
            retryTimer.current = undefined;
            wake();
          }, 10000);
        }
      } finally {
        inFlight.current = false;
      }
    })();
  }, [api, cache, pending, failure, retry]);
  return null;
}
