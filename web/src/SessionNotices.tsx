import { useCallback, useEffect, useRef } from "react";
import { useLocation, useNavigate } from "react-router";
import { useQueryClient } from "@tanstack/react-query";
import type { Gadget } from "./api/types";
import { useActiveOwner, useSwitchSpace } from "./FamilyContext";
import { sameOwner } from "./family";
import {
  alertPath,
  alertSpace,
  launchTarget,
  parseWorkerMessage,
  withoutLaunchTarget,
  type AlertTarget,
} from "./push-logic";
import { currentRegistrationId, syncPush } from "./push";
import { useAppBadgeAnswer, useRefreshReadState } from "./read-state";
import { useSession } from "./session";
import { usePersonEvent } from "./sync";

const REMEMBERED_NOTICES = 200;

export function useOpenAlert() {
  const navigate = useNavigate();
  const cache = useQueryClient();
  const { owner, spaces } = useActiveOwner();
  const switchSpace = useSwitchSpace();
  return useCallback(
    (target: Pick<AlertTarget, "ownerId" | "category" | "targetId">) => {
      const pairings =
        cache
          .getQueryData<{ gadgets: Gadget[] }>(["/gadgets"])
          ?.gadgets.map((gadget) => gadget.pairingId) ?? [];
      const space = alertSpace(target.ownerId, Object.keys(spaces.families));
      const go = () => navigate(alertPath(target, pairings));
      if (sameOwner(space, owner)) go();
      else void switchSpace(space, go);
    },
    [navigate, cache, owner, spaces, switchSpace],
  );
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
  useEffect(() => {
    void syncPush(api).catch(() => {});
  }, [api]);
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
