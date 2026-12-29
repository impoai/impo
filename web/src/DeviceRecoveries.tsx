import { t } from "./i18n/runtime";
import {
  createContext,
  useContext,
  useEffect,
  useMemo,
  useRef,
  useState,
} from "react";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import type { DesktopState } from "../../contracts/desktop";
import { useDesktop } from "./Desktop";
import { useSession } from "./session";
import { Button, VStack } from "./ui";
import {
  DeviceRecoveryCommands,
  newlyObservedRecoverySubmissions,
  recoveryAvailability,
  type DeviceRecovery,
} from "./api/device-recoveries";

const isActive = (recovery: DeviceRecovery) =>
  recovery.status === "pending" || recovery.status === "running";

interface DeviceRecoveryValue {
  recoveries: DeviceRecovery[];
  desktop?: DesktopState;
  busy?: string;
  errors: Record<string, string>;
  unconfirmed: Set<string>;
  act: (recovery: DeviceRecovery, action: "continue" | "cancel") => void;
}

const DeviceRecoveryContext = createContext<DeviceRecoveryValue | undefined>(
  undefined,
);
export const DeviceRecoveryProvider = DeviceRecoveryContext.Provider;

const message = (error: unknown) =>
  error instanceof Error ? error.message : String(error);

/**
 * Server-owned requests survive reloads; showing a request never executes it.
 * Disabled conversations neither poll nor render requests.
 */
export function useDeviceRecoveries({
  enabled,
  onContinue,
  onEnded,
}: {
  enabled: boolean;
  onContinue: (submissionId: string) => void;
  /** An unacknowledged Continue ended unseen; its reply is only in history. */
  onEnded: () => void;
}): DeviceRecoveryValue | undefined {
  const { api } = useSession();
  const desktop = useDesktop();
  const cache = useQueryClient();
  // The query cache belongs to one account; the key is the one the change stream invalidates.
  const queryKey = useMemo(() => ["/device-recoveries"], []);
  const commands = useMemo(
    () => new DeviceRecoveryCommands(api, localStorage),
    [api],
  );
  const observedSubmissions = useMemo(() => new Set<string>(), [api]);
  const continueObserver = useRef(onContinue);
  continueObserver.current = onContinue;
  const endedObserver = useRef(onEnded);
  endedObserver.current = onEnded;
  const [busy, setBusy] = useState<string>();
  const [errors, setErrors] = useState<Record<string, string>>({});
  const [unconfirmed, setUnconfirmed] = useState<Set<string>>(new Set());
  const operating = useRef(false);
  const alive = useRef(true);
  const listed = useRef(new Set<string>());
  const query = useQuery({
    queryKey,
    queryFn: ({ signal }) =>
      api.get<{ recoveries: DeviceRecovery[] }>("/device-recoveries", signal),
    enabled, staleTime: Infinity, refetchOnWindowFocus: "always",
  });
  const refresh = query.refetch;
  useEffect(() => {
    if (!enabled) return;
    alive.current = true;
    return () => {
      alive.current = false;
    };
  }, [enabled]);
  useEffect(() => {
    if (api.controller.signal.aborted || !query.data) return;
    const recoveries = query.data.recoveries;
    for (const submissionId of newlyObservedRecoverySubmissions(
      recoveries,
      observedSubmissions,
    ))
      continueObserver.current(submissionId);
    const current = new Set(recoveries.map((recovery) => recovery.id));
    setErrors((value) =>
      Object.fromEntries(
        Object.entries(value).filter(([id]) => current.has(id)),
      ),
    );
    try {
      let ended = false;
      for (const id of listed.current)
        if (!current.has(id) && commands.forget(id)) ended = true;
      listed.current = current;
      if (ended) endedObserver.current();
      setUnconfirmed(
        new Set(
          recoveries
            .filter((recovery) => commands.hasPending(recovery))
            .map((recovery) => recovery.id),
        ),
      );
    } catch {}
  }, [query.data, commands, api, observedSubmissions]);

  async function act(recovery: DeviceRecovery, action: "continue" | "cancel") {
    if (operating.current || api.controller.signal.aborted) return;
    operating.current = true;
    setBusy(recovery.id);
    setErrors(({ [recovery.id]: _, ...rest }) => rest);
    try {
      let next: DeviceRecovery;
      if (action === "continue") {
        const receipt = await commands.continue(recovery, desktop);
        next = receipt.recovery;
        if (alive.current && !api.controller.signal.aborted) {
          for (const submissionId of newlyObservedRecoverySubmissions(
            [receipt],
            observedSubmissions,
          ))
            continueObserver.current(submissionId);
        }
      } else next = await commands.cancel(recovery);
      if (!alive.current || api.controller.signal.aborted) return;
      setUnconfirmed((ids) => {
        const remaining = new Set(ids);
        remaining.delete(recovery.id);
        return remaining;
      });
      cache.setQueryData<{ recoveries: DeviceRecovery[] }>(
        queryKey,
        (data) => ({
          recoveries: (data?.recoveries || []).flatMap((item) =>
            item.id !== next.id ? [item] : isActive(next) ? [next] : [],
          ),
        }),
      );
      void refresh();
    } catch (e) {
      if (alive.current && !api.controller.signal.aborted) {
        setErrors((value) => ({ ...value, [recovery.id]: message(e) }));
        try {
          if (commands.hasPending(recovery))
            setUnconfirmed((ids) => new Set([...ids, recovery.id]));
        } catch {}
      }
    } finally {
      operating.current = false;
      if (alive.current) setBusy(undefined);
    }
  }

  const actRef = useRef(act);
  actRef.current = act;
  const recoveries = query.data?.recoveries;
  // Every reply row reads this context: a new value would render each of them again.
  return useMemo<DeviceRecoveryValue | undefined>(
    () =>
      enabled
        ? {
            recoveries: recoveries || [],
            desktop,
            busy,
            errors,
            unconfirmed,
            act: (recovery, action) => void actRef.current(recovery, action),
          }
        : undefined,
    [enabled, recoveries, desktop, busy, errors, unconfirmed],
  );
}

/** Requests that continue a timed-out device read, under the reply that made it. */
export function MessageDeviceRequests({ messageId }: { messageId: string }) {
  const value = useContext(DeviceRecoveryContext);
  const recoveries =
    value?.recoveries.filter((item) => item.messageId === messageId) || [];
  if (!value || !recoveries.length) return null;
  const { desktop, busy, errors, unconfirmed, act } = value;
  return (
    <VStack className="device-requests" gap={4}>
      {recoveries.map((recovery) => {
        const retrying = unconfirmed.has(recovery.id);
        const availability = recoveryAvailability(
          recovery,
          desktop,
          Date.now(),
          retrying,
        );
        const sameDevice =
          (desktop?.registeredDeviceId ?? desktop?.deviceId) ===
          recovery.deviceId;
        return (
          <VStack
            key={recovery.id}
            className="surface device-request"
            gap={4}
            aria-label={recovery.title}
          >
            <span
              className={`status${recovery.status === "running" ? "" : " attention"}`}
            >
              {recovery.status === "running"
                ? t("deviceRecoveries.continuing")
                : availability.canContinue
                  ? t("deviceRecoveries.needsThisComputer")
                  : t("deviceRecoveries.needsYourDevice")}
            </span>
            <h3 className="device-request-title">{recovery.title}</h3>
            <p>
              {availability.guidance ||
                (recovery.status === "running"
                  ? t("deviceRecoveries.impoReadingNowResultAppears")
                  : t("deviceRecoveries.thisReadTimedOutThis"))}
            </p>
            {retrying && (
              <small role="status">
                {t("deviceRecoveries.continueWasnTConfirmedRetry")}
              </small>
            )}
            {errors[recovery.id] && (
              <small role="alert">{errors[recovery.id]}</small>
            )}
            <VStack gap={2}>
              {availability.canContinue && (
                <Button
                  label={retrying ? t("deviceRecoveries.retryContinue") : t("settings.continue")}
                  variant="primary"
                  width="100%"
                  isDisabled={!!busy}
                  isLoading={busy === recovery.id}
                  onClick={() => act(recovery, "continue")}
                />
              )}
              {sameDevice &&
                (recovery.status === "pending" || retrying) &&
                !availability.canContinue && (
                  <Button
                    label={t("deviceRecoveries.computerAccessSettings")}
                    href="/app/settings#computer"
                    variant="secondary"
                    width="100%"
                  />
                )}
              <Button
                label={t("settings.cancel")}
                variant="ghost"
                width="100%"
                isDisabled={!!busy}
                onClick={() => act(recovery, "cancel")}
              />
            </VStack>
          </VStack>
        );
      })}
    </VStack>
  );
}
