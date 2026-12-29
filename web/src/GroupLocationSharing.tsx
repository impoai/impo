import { t } from "./i18n/runtime";
import { useEffect, useId, useRef, useState } from "react";
import { useQueryClient } from "@tanstack/react-query";
import { LocateFixed } from "lucide-react";
import { ApiError } from "./api/client";
import { familyErrorMessage, groupInviteRequired, sameOwner, type Family, type FamilyRead } from "./family";
import { placesKeys, reportGroupLocation, setLocationSharing, type FamilyMemberLocation } from "./family-places";
import { browserPosition, changeGroupLocation, groupLocationLine } from "./group-location";
import { useSession } from "./session";
import { Button, ErrorNotice, HStack, Switch, VStack } from "./ui";
import { useOpenGroupWork } from "./FamilyContext";
import { GroupWorkNotice } from "./GroupWorkNotice";

export function useGroupLocationSharing(family: Family | undefined, sharing: boolean | undefined, onHome = false) {
  const { api } = useSession();
  const work = useOpenGroupWork();
  const locked = family && !sameOwner(api.owner, family.id)
    ? groupInviteRequired(family.role, family.members) : work.locked;
  const currentLock = useRef(locked);
  currentLock.current = locked;
  const cache = useQueryClient();
  const desktop = !!window.impoDesktop;
  const [pending, setPending] = useState<boolean>();
  const [error, setError] = useState<string>();
  const [denied, setDenied] = useState(false);
  const changing = useRef(false);
  const familyId = family?.id;
  const browserKey = familyId ? `impo:group-location:${encodeURIComponent(api.account)}~${familyId.toLowerCase()}` : undefined;
  const refresh = () => Promise.all([
    cache.invalidateQueries({ queryKey: placesKeys.locations }),
    cache.invalidateQueries({ queryKey: ["family", "family"] }),
  ]);

  async function change(on: boolean) {
    if (!family || changing.current || (on && currentLock.current)) return;
    changing.current = true;
    setPending(on);
    setError(undefined);
    const groupApi = sameOwner(api.owner, family.id) ? api : api.forOwner(family.id);
    try {
      const result = await changeGroupLocation(on, (next) => {
        api.controller.signal.throwIfAborted();
        if (next && currentLock.current) throw new Error(t("groupWork.inviteRequired"));
        return setLocationSharing(groupApi, next, api.controller.signal);
      }, desktop ? undefined : () => browserPosition(navigator.geolocation));
      await Promise.all([
        cache.cancelQueries({ queryKey: placesKeys.locations }),
        cache.cancelQueries({ queryKey: ["family", "family"] }),
      ]);
      api.controller.signal.throwIfAborted();
      if (!desktop && browserKey && result.position) {
        try { localStorage.setItem(browserKey, "on"); } catch {}
      }
      cache.setQueryData<FamilyMemberLocation[]>(placesKeys.locations, (members) =>
        members?.map((member) => member.person.self
          ? { ...member, sharing: result.sharing, location: result.sharing ? member.location : null }
          : member),
      );
      cache.setQueryData<FamilyRead>(["family", "family"], (read) =>
        read?.family?.id === family.id ? { ...read, family: { ...read.family, sharesLocation: result.sharing } } : read,
      );
      try {
        if (result.position && !currentLock.current && document.visibilityState === "visible") {
          await reportGroupLocation(groupApi, result.position, api.controller.signal);
        }
      } finally {
        await refresh();
      }
    } catch (cause) {
      if (!api.controller.signal.aborted) setError(familyErrorMessage(cause));
    } finally {
      changing.current = false;
      setPending(undefined);
    }
  }

  useEffect(() => {
    if (!browserKey || desktop || pending !== undefined) return;
    try {
      if (sharing === false) localStorage.removeItem(browserKey);
      if (localStorage.getItem(browserKey) !== "on") return;
    } catch { return; }
    if (!onHome || !sharing || locked || !sameOwner(api.owner, familyId)) return;
    let active = true;
    let locating = false;
    const update = async () => {
      if (locating || document.visibilityState !== "visible") return;
      locating = true;
      try {
        const permission = await navigator.permissions?.query({ name: "geolocation" });
        if (active) setDenied(permission?.state === "denied");
        if (!active || changing.current || permission?.state !== "granted") return;
        const position = await browserPosition(navigator.geolocation);
        if (!active || changing.current || document.visibilityState !== "visible" || permission.state !== "granted") return;
        await reportGroupLocation(api, position, api.controller.signal);
        await cache.invalidateQueries({ queryKey: placesKeys.locations });
      } catch (cause) {
        if (active && cause instanceof ApiError && cause.code === "location_not_shared") {
          await cache.invalidateQueries({ queryKey: placesKeys.locations });
        }
      } finally {
        locating = false;
      }
    };
    void update();
    const timer = window.setInterval(() => void update(), 5 * 60_000);
    return () => {
      active = false;
      window.clearInterval(timer);
    };
  }, [onHome, desktop, sharing, locked, pending, familyId, browserKey, api, cache]);

  return { sharing: sharing === true, busy: pending !== undefined, error, desktop, change, locked, denied: denied && !desktop };
}

type Sharing = ReturnType<typeof useGroupLocationSharing>;

export function GroupLocationSwitch({ control, testId, showError = true }: { control: Sharing; testId: string; showError?: boolean }) {
  const description = useId();
  return (
    <VStack gap={1}>
      <Switch
        label={t("groupLocationSharing.shareMyLocation")}
        aria-describedby={description}
        value={control.sharing}
        isDisabled={control.busy || (control.locked && !control.sharing)}
        isLoading={control.busy}
        onChange={(next) => void control.change(next)}
        data-testid={testId}
      />
      <small id={description} className="muted">{groupLocationLine(control.sharing)}</small>
      {control.locked && !control.sharing && <GroupWorkNotice />}
      {control.desktop && <small className="muted">{t("groupLocationSharing.macThisSettingControlsSharing")}</small>}
      {showError && control.error && <ErrorNotice error={control.error} />}
    </VStack>
  );
}

export function GroupLocationAccessNotice({ control }: { control: Sharing }) {
  if (!control.sharing || !control.denied) return null;
  return (
    <HStack className="surface group-location-access" gap={3} vAlign="center" role="status">
      <LocateFixed className="group-location-access-icon" aria-hidden="true" />
      <small>{t("groupLocationSharing.browserLocationOff")}</small>
    </HStack>
  );
}

export function GroupLocationOffer({ group, control }: { group: string; control: Sharing }) {
  if (control.locked) return null;
  return (
    <VStack gap={2} className="surface group-location-offer">
      <h3>{t("groupLocationSharing.shareYourLocationWith")} {group}?</h3>
      <p className="muted">{groupLocationLine(true)}</p>
      {control.desktop && <small className="muted">{t("groupLocationSharing.macThisSettingControlsSharing")}</small>}
      <HStack>
        <Button
          label={t("groupLocationSharing.shareMyLocation")}
          variant="primary"
          isLoading={control.busy}
          onClick={() => void control.change(true)}
        />
      </HStack>
      {control.error && <ErrorNotice error={control.error} />}
    </VStack>
  );
}
