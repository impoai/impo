import { t } from "./i18n/runtime";
import { useCallback, useEffect, useState } from "react";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useLocation, useNavigate } from "react-router";
import { X } from "lucide-react";
import { Button, HStack, VStack } from "./ui";
import { useProfile, useSession } from "./session";
import { useMinuteClock } from "./use-minute-clock";
import { spaceSettingsRoute } from "./wide-navigation";
import { useGroupBoosts } from "./Boost";
import type { PendingCommand } from "./api/outbox";
import type { Receipt, Usage } from "./api/types";
import {
  boostEffectText,
  lightMode,
  usageActionApplies,
  usageAfterReceipt,
  usageFreshFor,
  usageNoteKey,
  usageNoteLinks,
  usageNoteShows,
  usageNoteText,
  type BoostEffect,
  type UsageNote,
} from "./group-usage";

function useMainChatUsage() {
  const { api } = useSession();
  const { pathname } = useLocation();
  return useQuery({
    queryKey: ["/usage"],
    queryFn: ({ signal }) => api.get<Usage>("/usage", signal),
    enabled: !!api.owner && pathname === "/",
    staleTime: usageFreshFor,
    refetchOnWindowFocus: true,
  });
}

export function useLightMode() {
  const { api } = useSession();
  const usage = useMainChatUsage();
  const now = useMinuteClock();
  return !!api.owner && lightMode(usage.data, now);
}

const shownOnDevice = new Map<string, string>();

function shownFor(key: string) {
  const here = shownOnDevice.get(key);
  if (here) return here;
  try {
    return localStorage.getItem(key);
  } catch {
    return null;
  }
}

function keepShown(key: string, resetsAt: string) {
  shownOnDevice.set(key, resetsAt);
  try { localStorage.setItem(key, resetsAt); } catch {}
}

export interface UsageNoteHost {
  note: UsageNote;
  dismiss: () => void;
}

export function useUsageNote() {
  const { api, account } = useSession();
  const cache = useQueryClient();
  const [note, setNote] = useState<UsageNote>();
  const admitted = useCallback((body: PendingCommand["body"], receipt: Receipt) => {
    const after = usageAfterReceipt(body, receipt, {
      inGroup: !!api.owner,
      usage: cache.getQueryData<Usage>(["/usage"]),
      shownFor: receipt.spentUsage ? shownFor(usageNoteKey(account, api.owner ?? "personal")) : null,
      now: Date.now(),
    });
    if (!after) return;
    setNote(after.note);
    if (after.read)
      void cache.invalidateQueries({ queryKey: ["/usage"], exact: true });
  }, [api, account, cache]);
  const dismiss = useCallback(() => setNote(undefined), []);
  return { note, admitted, dismiss };
}

export function UsageNoteCard({ note, dismiss }: UsageNoteHost) {
  const { api, account } = useSession();
  const navigate = useNavigate();
  const now = useMinuteClock();
  const usage = useMainChatUsage();
  const profile = useProfile();
  const personal = note.action === "upgrade";
  const shows = usageActionApplies(note, !!api.owner) && (!personal || profile.data?.plan?.tier !== "pro")
    && usageNoteShows(note, usage.data, usage.dataUpdatedAt > note.askedAt, now);
  const boosts = useGroupBoosts(shows && !personal, false);
  const key = usageNoteKey(account, api.owner ?? "personal");
  useEffect(() => {
    if (shows) keepShown(key, note.resetsAt);
    else dismiss();
  }, [shows, key, note.resetsAt, dismiss]);
  if (!shows) return null;
  return (
    <HStack className="usage-note" gap={2} vAlign={personal ? "center" : "start"} role="note" data-testid="usage.note">
      <VStack className="grow" gap={1}>
        {!personal && <small className="muted">{usageNoteText(note)}</small>}
        <HStack gap={1} vAlign="center" wrap="wrap">
          <small className="muted">{t(personal ? "groupUsage.limitReached" : "groupUsage.notePrivate")}</small>
          {(personal || usageNoteLinks(boosts.isError ? undefined : boosts.data?.mine, note.resetsAt, now)) && (
            <Button label={t(personal ? "groupUsage.upgrade" : "boost.boostThisGroup")} variant="ghost" size="sm"
              data-testid={personal ? "usage.note.upgrade" : "usage.note.boost"}
              onClick={() => navigate(personal ? "/settings#plan" : spaceSettingsRoute("boost"))} />
          )}
        </HStack>
      </VStack>
      <Button label={t("desktop.main.dismiss")} variant="ghost" size="sm" isIconOnly icon={<X />} onClick={dismiss}
        data-testid="usage.note.close" />
    </HStack>
  );
}

export function BoostEffectText({ effect }: { effect: BoostEffect }) {
  const { title, details } = boostEffectText(effect);
  return (
    <VStack gap={1}>
      <strong>{title}</strong>
      {details.map((line) => <small className="muted" key={line}>{line}</small>)}
    </VStack>
  );
}
