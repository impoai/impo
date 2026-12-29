import { rich, t } from "./i18n/runtime";
import { useCallback, useState } from "react";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { ChevronRight, Eye, Sparkles, Users, Zap } from "lucide-react";
import type { Usage } from "./api/types";
import { useAccountRequests, usePersonalAPI, usePersonalProfile, useSession } from "./session";
import { Button, ConfirmDialog, Dialog, DialogBody, DialogHeader, ErrorNotice, HStack, Text, VStack } from "./ui";
import { PersonAvatar, useActiveOwner } from "./FamilyContext";
import { sameOwner } from "./family";
import { SpaceRowPicture } from "./SpacesPage";
import { StripePlan } from "./StripePlan";
import { drawnLook } from "./spaces";
import { parseGroupPicture } from "./group-picture";
import { BoostBadge } from "./BoostBadge";
import {
  boosterDetail,
  boosters,
  boostTime,
  boostWhen,
  movableBoosts,
  placedGroupName,
  stoppable,
  type Boost,
  type GroupBoosts,
  type MyBoosts,
  type PlacedBoost,
} from "./boosts";

const boostLines = [
  { icon: Sparkles, text: () => t("boost.linePro") },
  { icon: Users, text: () => t("boost.lineTwo") },
  { icon: Eye, text: () => rich("boost.lineLook", {
    icon: () => <Zap key="zap" className="boost-inline-zap" fill="currentColor" aria-label={t("boost.title")} role="img" />,
  }) },
];

export function BoostLines() {
  return (
    <VStack as="ul" className="boost-lines" gap={2} data-testid="boost.lines">
      {boostLines.map(({ icon: Icon, text }, index) => (
        <HStack as="li" key={index} gap={2} vAlign="start">
          <Icon className="boost-line-icon" strokeWidth={1.75} aria-hidden="true" />
          <span>{text()}</span>
        </HStack>
      ))}
    </VStack>
  );
}

export function useGroupBoosts(enabled = true, renewed = true) {
  const { api } = useSession();
  return useQuery({
    queryKey: ["family", "boosts"],
    queryFn: ({ signal }) => api.get<GroupBoosts>("/family/boosts", signal),
    enabled: enabled && !!api.owner,
    refetchOnMount: renewed ? "always" : true,
    refetchOnWindowFocus: renewed ? "always" : false,
  });
}

export function useBoostRead() {
  const { api } = useSession();
  const cache = useQueryClient();
  return useCallback(async () => {
    const signal = api.controller.signal;
    const [usage, boosts] = await Promise.all([
      api.get<Usage>("/usage", signal),
      api.get<GroupBoosts>("/family/boosts", signal),
    ]);
    cache.setQueryData<Usage>(["/usage"], usage);
    cache.setQueryData<GroupBoosts>(["family", "boosts"], boosts);
    return { usage, boosts };
  }, [api, cache]);
}

export function useMyBoosts(enabled = true) {
  const personal = usePersonalAPI();
  return useQuery({
    queryKey: ["family", "my-boosts"],
    queryFn: ({ signal }) => personal.get<{ mine: MyBoosts }>("/boosts", signal),
    enabled,
    refetchOnMount: "always",
    refetchOnWindowFocus: "always",
  });
}

export function useBoostRefresh() {
  const cache = useQueryClient();
  const account = useAccountRequests();
  const { cacheForOwner } = useActiveOwner();
  return useCallback((group?: string) => {
    const caches = new Set([cache, ...(group && cacheForOwner ? [cacheForOwner(group)] : [])]);
    for (const known of caches)
      for (const queryKey of [["family"], ["/usage"], ["/profile"]])
        void known.invalidateQueries({ queryKey, refetchType: known === cache ? "active" : "none" });
    void account.cache.invalidateQueries({ queryKey: ["family", "contexts"] });
  }, [cache, account.cache, cacheForOwner]);
}

export function useBoostGroup() {
  const { api } = useSession();
  const cache = useQueryClient();
  const refresh = useBoostRefresh();
  return useCallback(async (expected?: { boosts: number; resetsAt: string }) => {
    const answer = await api.mutate<GroupBoosts>("/family/boosts", expected ? { expected } : {}, "POST", api.controller.signal);
    cache.setQueryData<GroupBoosts>(["family", "boosts"], answer);
    cache.setQueryData<{ mine: MyBoosts }>(["family", "my-boosts"], { mine: answer.mine });
    refresh();
    return answer;
  }, [api, cache, refresh]);
}

export function useMoveBoost() {
  const { api } = useSession();
  const cache = useQueryClient();
  const refresh = useBoostRefresh();
  return useCallback(async (boost: Pick<PlacedBoost, "id" | "ownerId">) => {
    const answer = await api.mutate<GroupBoosts>("/family/boosts/move", { boostId: boost.id }, "POST", api.controller.signal);
    cache.setQueryData<GroupBoosts>(["family", "boosts"], answer);
    cache.setQueryData<{ mine: MyBoosts }>(["family", "my-boosts"], { mine: answer.mine });
    refresh(boost.ownerId);
    return answer;
  }, [api, cache, refresh]);
}

export function useStopBoost() {
  const personal = usePersonalAPI();
  const cache = useQueryClient();
  const refresh = useBoostRefresh();
  return useCallback(async (boost: Pick<PlacedBoost, "id" | "ownerId">) => {
    const { mine } = await personal.mutate<{ mine: MyBoosts }>(`/boosts/${encodeURIComponent(boost.id)}`, {}, "DELETE",
      personal.controller.signal);
    cache.setQueryData<{ mine: MyBoosts }>(["family", "my-boosts"], { mine });
    cache.setQueryData<GroupBoosts>(["family", "boosts"], (known) => known && { ...known, mine });
    refresh(boost.ownerId);
    return mine;
  }, [personal, cache, refresh]);
}

export function BoostState({ boosted, count }: { boosted: boolean; count: number }) {
  return <BoostBadge boosted={boosted} labeled
    text={boosted ? t("boost.boostedCount", { count }) : t("boost.notBoosted")} />;
}

export function BoostersList({ boosts }: { boosts: readonly Boost[] }) {
  const rows = boosters(boosts);
  if (!rows.length) return null;
  return (
    <VStack gap={2} as="section" aria-label={t("boost.plural")}>
      <small className="muted">{t("boost.plural")}</small>
      <VStack as="ul" className="settings-list-group boost-list" gap={0} data-testid="group.boosters">
        {rows.map((row) => {
          const name = row.person.self ? t("familySettings.titleYou", { title: row.person.name || t("family.impoUser") })
            : row.person.name || t("family.impoUser");
          const detail = boosterDetail(row);
          return (
            <HStack as="li" key={row.person.userId} className="boost-list-row" gap={3} vAlign="center">
              <PersonAvatar name={row.person.name || t("family.impoUser")} imageUrl={row.person.imageUrl} size={36} />
              <VStack className="grow" gap={0}>
                <Text>{name}</Text>
                {detail && <small className="muted">{detail}</small>}
              </VStack>
            </HStack>
          );
        })}
      </VStack>
    </VStack>
  );
}

function useBoostReset(boost: Pick<PlacedBoost, "ownerId">, known?: string | null) {
  const { api } = useSession();
  const reset = useQuery({
    queryKey: ["/usage", "boost-reset", boost.ownerId.toLowerCase()],
    queryFn: ({ signal }) => api.forOwner(boost.ownerId).get<{ resetsAt: string }>("/usage", signal),
    enabled: !known,
    retry: false,
  });
  return known ?? reset.data?.resetsAt;
}

function PlacedPicture({ boost }: { boost: PlacedBoost }) {
  const { spaces } = useActiveOwner();
  const look = drawnLook(boost.ownerId, spaces, { familyName: boost.name ?? undefined });
  const picture = parseGroupPicture(boost.picture);
  return <SpaceRowPicture choice={{ look: look.kind === "family" && picture ? { ...look, picture } : look }} />;
}

export function MoveBoostDialog({ owner, group, mine, spent, close }: {
  owner: string;
  group: string;
  mine: MyBoosts;
  spent: boolean;
  close: () => void;
}) {
  const stop = useStopBoost();
  const [moving, setMoving] = useState<PlacedBoost>();
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>();
  const movable = movableBoosts(mine, owner);
  const cancel = async (id: string) => {
    setBusy(true);
    setError(undefined);
    try {
      await stop({ id, ownerId: owner });
    } catch (cause) {
      setError(cause);
    } finally {
      setBusy(false);
    }
  };
  return (
    <>
      <Dialog isOpen width={480} onOpenChange={(open) => { if (!open) close(); }}>
        <DialogHeader title={t("boost.allInUse")} onOpenChange={(open) => { if (!open) close(); }} />
        <DialogBody>
          <VStack gap={3} data-testid="boost.move">
            <p>{movable.length ? t("boost.moveChoose", { group }) : t("boost.moveAllHere")}</p>
            {movable.length > 0 && <VStack as="ul" className="settings-list-group boost-list" gap={0}>
              {movable.map((boost) => {
                const next = boost.next && sameOwner(boost.next.ownerId, owner) ? boost.next : undefined;
                return (
                  <HStack as="li" key={boost.id} className="boost-list-row" gap={3} vAlign="center">
                    <PlacedPicture boost={boost} />
                    <VStack className="grow" gap={0}>
                      <Text>{placedGroupName(boost)}</Text>
                      <small className="muted">{boostTime(boost)}</small>
                    </VStack>
                    {next
                      ? <Button label={t("boost.moveCancel")} variant="ghost" isDisabled={busy} onClick={() => void cancel(next.id)}
                        data-testid="boost.move.cancel" />
                      : <Button label={t("boost.moveHere")} variant="ghost" isDisabled={busy} onClick={() => setMoving(boost)}
                        data-testid="boost.move.here" />}
                  </HStack>
                );
              })}
            </VStack>}
            {spent && <small className="muted">{t("boost.moveThisWeek")}</small>}
            {!!error && <ErrorNotice error={error} />}
          </VStack>
        </DialogBody>
      </Dialog>
      {moving && <ConfirmMove boost={moving} group={group} close={() => setMoving(undefined)} />}
    </>
  );
}

function ConfirmMove({ boost, group, close }: { boost: PlacedBoost; group: string; close: () => void }) {
  const move = useMoveBoost();
  const at = useBoostReset(boost, boost.endsAt);
  const from = placedGroupName(boost);
  return <ConfirmDialog open onOpenChange={(open) => { if (!open) close(); }}
    title={t("boost.moveTitle", { from, to: group })}
    description={at ? t("boost.moveDetail", { when: boostWhen(at), from }) : t("boost.moveDetailReset", { from })}
    label={t("boost.moveHere")}
    destructive={false}
    action={() => move(boost)} />;
}

export function YourBoostsList({ mine }: { mine: MyBoosts }) {
  const [stopping, setStopping] = useState<PlacedBoost>();
  if (!mine.placed.length) return null;
  return (
    <>
      <VStack as="ul" className="settings-list-group boost-list" gap={0} data-testid="boost.yours">
        {mine.placed.map((boost) => {
          return (
            <HStack as="li" key={boost.id} className="boost-list-row" gap={3} vAlign="center">
              <PlacedPicture boost={boost} />
              <VStack className="grow" gap={0}>
                <Text>{placedGroupName(boost)}</Text>
                <small className="muted">{boostTime(boost)}</small>
              </VStack>
              {stoppable(boost) && <Button label={t("boost.stop")} variant="ghost" onClick={() => setStopping(boost)}
                data-testid="boost.stop" />}
            </HStack>
          );
        })}
      </VStack>
      {stopping && <StopBoostDialog boost={stopping} close={() => setStopping(undefined)} />}
    </>
  );
}

export function StopBoostDialog({ boost, resetsAt, close }: {
  boost: Pick<PlacedBoost, "id" | "ownerId" | "name">;
  resetsAt?: string;
  close: () => void;
}) {
  const stop = useStopBoost();
  const ends = useBoostReset(boost, resetsAt);
  return <ConfirmDialog open onOpenChange={(open) => { if (!open) close(); }}
    title={t("boost.stopTitle", { group: placedGroupName(boost) })}
    description={ends ? t("boost.stopBody", { when: boostWhen(ends) }) : t("boost.leaveYours")}
    label={t("boost.stop")}
    action={() => stop(boost)} />;
}

export function BoostPaywall({ close }: { close: () => void }) {
  const { api } = useSession();
  const personal = usePersonalProfile();
  return (
    <Dialog isOpen width={480} onOpenChange={(open) => { if (!open) close(); }}>
      <DialogHeader title={t("settings.impoPro")} onOpenChange={(open) => { if (!open) close(); }} />
      <DialogBody>
        <p>{t("boost.proIncludes")}</p>
        <StripePlan plan={personal.data?.plan} boostGroup={api.owner} />
      </DialogBody>
    </Dialog>
  );
}

export function YourBoostsFreeRow({ openPlan }: { openPlan: () => void }) {
  return (
    <VStack className="settings-list-group" gap={0}>
      <Button label={t("boost.proIncludes")} variant="row" width="100%" className="settings-row" onClick={openPlan}
        data-testid="boost.free-plan">
        <HStack gap={3} vAlign="center" className="row-inner">
          <VStack className="grow" gap={1}>
            <Text>{t("boost.proIncludes")}</Text>
          </VStack>
          <ChevronRight className="row-chevron" />
        </HStack>
      </Button>
    </VStack>
  );
}

