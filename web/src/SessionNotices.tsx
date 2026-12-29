import { useInterfaceLanguage } from "./i18n/react";
import { useCallback, useEffect, useRef, useState } from "react";
import { useLocation, useNavigate } from "react-router";
import { useQueryClient } from "@tanstack/react-query";
import type { Gadget } from "./api/types";
import { useActiveOwner, useContexts, useFamilyOnly, useSwitchSpace } from "./FamilyContext";
import { familyEnabled, sameOwner } from "./family";
import {
  alertPath,
  consumeAlert,
  launchTarget,
  parseWorkerMessage,
  withoutLaunchTarget,
  type AlertTarget,
  type OpenAlertTarget,
} from "./push-logic";
import { currentRegistrationId, syncPush } from "./push";
import { useAppBadgeAnswer, useRefreshReadState } from "./read-state";
import { useProfile, useSession } from "./session";
import { usePersonEvent } from "./sync";

const REMEMBERED_NOTICES = 200;

export function useOpenAlert() {
  const navigate = useNavigate();
  const cache = useQueryClient();
  const { owner, spaces, cacheForOwner } = useActiveOwner();
  const familyOnly = useFamilyOnly();
  const switchSpace = useSwitchSpace();
  const profile = useProfile().data;
  const gate = profile ? familyEnabled(profile) : undefined;
  const contexts = useContexts(gate === true).data?.contexts;
  const account = profile?.accountId ?? contexts?.find(({ kind }) => kind === "personal")?.ownerId;
  const [pending, setPending] = useState<OpenAlertTarget>();
  useEffect(() => {
    const next = consumeAlert(pending, { owner, gate, contexts, keptFamilies: spaces.families, account, familyOnly });
    if (next.pending === pending) return;
    setPending(next.pending);
    if (!next.open) return;
    const { target, space, receivedInvite } = next.open;
    const here = sameOwner(space, owner);
    const destinationCache = here ? cache : cacheForOwner?.(space);
    const gadgets = destinationCache?.getQueryData<{ gadgets: Gadget[] }>(["/gadgets"])?.gadgets;
    const go = () => navigate(alertPath(target, gadgets, receivedInvite));
    if (here) go();
    else void switchSpace(space, go);
  }, [pending, owner, gate, contexts, spaces.families, cache, cacheForOwner, navigate, switchSpace, account, familyOnly]);
  return useCallback((target: OpenAlertTarget) => setPending(target), []);
}

export function DesktopNotices() {
  const open = useOpenAlert();
  const latestOpen = useRef(open);
  latestOpen.current = open;
  const seen = useRef<string[]>([]);
  usePersonEvent((event) => {
    const show = window.impoDesktop?.showNotice;
    if (event.kind !== "notice" || !show) return;
    const notice = event.notice;
    if (seen.current.includes(notice.eventId)) return;
    seen.current = [...seen.current, notice.eventId].slice(-REMEMBERED_NOTICES);
    void show(notice).catch(() => {});
  });
  useEffect(
    () =>
      window.impoDesktop?.onOpenNotice?.((notice) => latestOpen.current(notice)),
    [],
  );
  return null;
}

export function PushBridge() {
  const { api } = useSession();
  const open = useOpenAlert();
  const latestOpen = useRef(open);
  latestOpen.current = open;
  const refreshReadState = useRefreshReadState();
  const takeBadge = useAppBadgeAnswer();
  const location = useLocation();
  const navigate = useNavigate();
  const account = api.account;
  const { language } = useInterfaceLanguage();
  useEffect(() => {
    const sync = () => { void syncPush(api).catch(() => {}); };
    sync();
    const daily = window.setInterval(sync, 86_400_000);
    window.addEventListener("online", sync);
    return () => {
      window.clearInterval(daily);
      window.removeEventListener("online", sync);
    };
  }, [api, language]);
  const openTarget = useCallback(
    (target: AlertTarget) => {
      const current = currentRegistrationId(account);
      if (!current || !sameOwner(current, target.registrationId)) return;
      latestOpen.current(target);
    },
    [account],
  );
  useEffect(() => {
    if (typeof navigator === "undefined" || !("serviceWorker" in navigator))
      return;
    const container = navigator.serviceWorker;
    const onMessage = (event: MessageEvent) => {
      const message = parseWorkerMessage(event.data);
      if (!message) return;
      if (message.kind === "open") return openTarget(message.target);
      if (message.appBadge !== undefined) takeBadge(message.appBadge);
      refreshReadState();
    };
    container.addEventListener("message", onMessage);
    return () => container.removeEventListener("message", onMessage);
  }, [openTarget, refreshReadState, takeBadge]);
  const launch = launchTarget(location.search);
  useEffect(() => {
    if (!launch) return;
    navigate(
      {
        pathname: location.pathname,
        search: withoutLaunchTarget(location.search),
        hash: location.hash,
      },
      { replace: true },
    );
    openTarget(launch);
  }, [launch?.targetId, launch?.category]);
  return null;
}
