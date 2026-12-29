import { t } from "./i18n/runtime";
import { useEffect, useRef, useState } from "react";
import { ChevronRight, Zap } from "lucide-react";
import { useToast } from "@astryxdesign/core/Toast";
import { Button, Dialog, DialogBody, DialogHeader, ErrorNotice, HStack, Loading, Text, VStack } from "./ui";
import { useActiveFamilyName, useFamily, useGroupBoosted, useSpaceLook } from "./FamilyContext";
import { SpaceRowPicture } from "./SpacesPage";
import { usePersonalProfile, useSession } from "./session";
import {
  BoostersList,
  BoostLines,
  BoostPaywall,
  BoostState,
  MoveBoostDialog,
  StopBoostDialog,
  useBoostGroup,
  useBoostRead,
  useBoostRefresh,
  useGroupBoosts,
  useMyBoosts,
  YourBoostsList,
} from "./Boost";
import { UsageCard, useUsage } from "./UsageSettings";
import { boostFailure, boostOffer, boosters, boostStateText, boostTime, boostWhen, comingBoost, movableBoosts, ownBoostsOn, stoppable, type MyBoosts, type PlacedBoost } from "./boosts";
import { familyErrorMessage } from "./family";
import { BoostEffectText } from "./GroupUsage";
import { boostAnswer, boostChanged, boostEffect, boostEffectText, boostIsMain, lightMode, noAnswer, type BoostEffect } from "./group-usage";
import { useMinuteClock } from "./use-minute-clock";
import type { Usage } from "./api/types";
import { ProgressBar } from "@astryxdesign/core/ProgressBar";
import { usageResets } from "./settings-logic";

const noBoosts: MyBoosts = { total: 0, free: 0, placed: [] };

export function BoostPage({ openPlan }: { openPlan: () => void }) {
  const { api } = useSession();
  const owner = api.owner;
  if (!owner) return <PersonalBoostsOnly openPlan={openPlan} />;
  return <GroupBoostPage owner={owner} />;
}

function PersonalBoostsOnly({ openPlan }: { openPlan: () => void }) {
  const boosts = useMyBoosts();
  if (boosts.isPending) return <Loading />;
  if (!boosts.data) return <ErrorNotice error={familyErrorMessage(boosts.error)} retry={() => void boosts.refetch()} />;
  const { mine } = boosts.data;
  return (
    <VStack gap={3}>
      <BoostLines />
      {boostOffer(mine).kind === "paywall"
        ? <HStack><Button label={t("boost.proIncludes")} variant="secondary" onClick={openPlan} /></HStack>
        : <><small>{t("boost.free", { free: mine.free, total: mine.total })}</small><YourBoostsList mine={mine} /></>}
    </VStack>
  );
}

function GroupBoostPage({ owner }: { owner: string }) {
  const boosts = useGroupBoosts();
  const usage = useUsage();
  const read = useFamily().data?.family;
  const keptBoosted = useGroupBoosted(owner);
  const name = useActiveFamilyName() ?? t("settings.group");
  const look = useSpaceLook();
  const [moments, setMoments] = useState(0);
  const effect = boostEffect(usage.data, useMinuteClock());
  const count = usage.data?.boosts ?? boosts.data?.boosts.length ?? read?.boosts;
  const boosted = count === undefined ? keptBoosted : count > 0;
  return (
    <VStack gap={5} data-testid="boost.page">
      <VStack className="settings-group" gap={3}>
        <HStack gap={3} vAlign="center">
          {look.kind === "family" && <SpaceRowPicture key={moments} choice={{ look, boosted }} pop={moments > 0} />}
          {boosted !== undefined && <BoostState boosted={boosted} count={count ?? 0} />}
        </HStack>
        <BoostLines />
      </VStack>
      <UsageCard />
      {effect && <VStack className="settings-group" gap={0} data-testid="boost.effect"><BoostEffectText effect={effect} /></VStack>}
      {boosts.isPending ? <Loading /> : !boosts.data
        ? <ErrorNotice error={familyErrorMessage(boosts.error)} retry={() => void boosts.refetch()} />
        : <>
          <BoostersList boosts={boosts.data.boosts} />
          <ReaderPart owner={owner} name={name} resetsAt={usage.data?.resetsAt} effect={effect} boosted={() => setMoments((n) => n + 1)} />
        </>}
    </VStack>
  );
}

export function NetworkBoostCard({ owner, short, openDetails }: { owner: string; short: boolean; openDetails: () => void }) {
  const name = useActiveFamilyName() ?? t("settings.group");
  return <ReaderPart owner={owner} name={name} boosted={() => {}} card={{ short, openDetails }} />;
}

function BoostCardBody({ owner, short, busy, ask, openDetails }: {
  owner: string;
  short: boolean;
  busy: boolean;
  ask: () => void;
  openDetails: () => void;
}) {
  const usage = useUsage().data;
  const boosts = useGroupBoosts().data;
  const read = useFamily().data?.family;
  const kept = useGroupBoosted(owner);
  const now = useMinuteClock();
  const count = usage?.boosts ?? boosts?.boosts.length ?? read?.boosts ?? 0;
  const boosted = count > 0 || (!usage && !boosts && !!kept);
  const spent = lightMode(usage, now);
  const coming = boosts && comingBoost(boosts.mine, owner);
  const effect = boostEffect(usage, now);
  const names = boosters(boosts?.boosts ?? []).map(({ person }) => person.name || t("family.impoUser"));
  const detail = coming?.endsAt ? t("boost.movesHere", { when: boostWhen(coming.endsAt) })
    : effect && (!boosted || boostIsMain(effect)) ? boostEffectText(effect).title
    : names.join(" · ");
  const used = usage && t("settings.used", { percent: usage.percent / 100 });
  const title = spent ? t("groupUsage.limitReached") : boostStateText(boosted, count);
  return (
    <VStack className="network-boost settings-group" gap={2} data-short={short || undefined} data-spent={spent || undefined} data-testid="group.boost.card">
      <HStack gap={2} vAlign="center">
        <Button label={[title, used, detail, t("circle.openBoost")].filter(Boolean).join(", ")} variant="ghost" className="network-boost-open"
          onClick={openDetails} data-testid="group.boost.details">
          <HStack as="span" gap={2} vAlign="center" className="grow">
            <span className="network-boost-mark" data-boosted={boosted || undefined}><Zap fill={boosted ? "currentColor" : "none"} aria-hidden="true" /></span>
            <VStack as="span" gap={0} className="grow">
              <HStack as="span" gap={1} vAlign="center">
                <b>{title}</b>
                {short && !spent && used && <small className="muted">· {used}</small>}
                <ChevronRight size={14} aria-hidden="true" />
              </HStack>
              {!short && detail && <small className="muted">{detail}</small>}
            </VStack>
          </HStack>
        </Button>
        <Button label={coming ? t("boost.moveScheduled") : t("boost.title")} isLoading={busy}
          variant={!coming && (!boosted || spent) ? "primary" : "secondary"} onClick={ask} data-testid="group.boost.add" />
      </HStack>
      {!short && usage && <>
        <ProgressBar label={t("usageSettings.thisWeek")} isLabelHidden value={usage.percent} max={100} variant={spent ? "error" : "accent"} />
        <small className="muted">{used} · {usageResets(usage.resetsAt)}</small>
      </>}
    </VStack>
  );
}

interface Asking {
  usage: Usage;
  own: number;
  left: number;
  total: number;
}

function ReaderPart({ owner, name, resetsAt, effect, boosted, card }: {
  owner: string;
  name: string;
  resetsAt?: string;
  effect?: BoostEffect;
  boosted: () => void;
  card?: { short: boolean; openDetails: () => void };
}) {
  const boosts = useGroupBoosts();
  const known = useUsage().data;
  const [picking, setPicking] = useState(false);
  const give = useBoostGroup();
  const read = useBoostRead();
  const refresh = useBoostRefresh();
  const showToast = useToast();
  const now = useMinuteClock();
  const [asking, setAsking] = useState<Asking>();
  const [changed, setChanged] = useState(false);
  const working = useRef(false);
  const [paywall, setPaywall] = useState(false);
  const [stopping, setStopping] = useState<PlacedBoost>();
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>();
  const [inUse, setInUse] = useState(false);
  const tier = usePersonalProfile().data?.plan?.tier;
  const knownTier = useRef(tier);
  useEffect(() => {
    const before = knownTier.current;
    knownTier.current = tier;
    if (tier !== "pro" || !before || before === "pro") return;
    setPaywall(false);
    void read().catch(() => {});
  }, [tier, read]);
  const free = boosts.data?.mine.total === 0;
  const reread = boosts.refetch;
  useEffect(() => {
    if (!free) return;
    const back = () => void reread();
    window.addEventListener("focus", back);
    return () => window.removeEventListener("focus", back);
  }, [free, reread]);
  if (!boosts.data && !card) return null;
  const mine = boosts.data?.mine ?? noBoosts;
  const offer = inUse ? { kind: "inUse" as const } : boostOffer(mine);
  const own = ownBoostsOn(mine, owner);
  const work = async (run: () => Promise<void>) => {
    if (working.current) return;
    working.current = true;
    setBusy(true);
    setError(undefined);
    setChanged(false);
    try {
      await run();
    } finally {
      working.current = false;
      setBusy(false);
    }
  };
  const ask = () => work(async () => {
    try {
      const fresh = await read();
      const next = boostOffer(fresh.boosts.mine);
      if (next.kind === "paywall") setPaywall(true);
      else if (next.kind === "inUse" || comingBoost(fresh.boosts.mine, owner)) setPicking(true);
      else setAsking({ usage: fresh.usage, own: ownBoostsOn(fresh.boosts.mine, owner).length, left: next.free - 1, total: next.total });
    } catch (cause) {
      setError(cause);
    }
  });
  const placed = () => {
    boosted();
    showToast({ body: t("boost.toast", { group: name }), uniqueID: "boost.done" });
  };
  const confirm = ({ usage, own: before }: Asking) => work(async () => {
    try {
      await give(usage.boostOutlook && { boosts: usage.boosts ?? 0, resetsAt: usage.resetsAt });
      setAsking(undefined);
      placed();
    } catch (cause) {
      const failure = boostFailure(cause);
      if (failure === "paywall") setPaywall(true);
      else if (failure === "inUse") {
        setInUse(true);
        void boosts.refetch().then(() => setInUse(false));
      } else {
        const after = boostChanged(cause) || noAnswer(cause)
          ? await read().then((fresh) => ownBoostsOn(fresh.boosts.mine, owner).length, () => undefined) : undefined;
        const answer = boostAnswer(cause, before, after);
        refresh();
        if (answer === "placed") placed();
        else if (answer === "changed") setChanged(true);
        else setError(cause);
      }
      setAsking(undefined);
    }
  });
  const main = boostIsMain(effect) ? "primary" : "secondary";
  const asked = asking && boostEffect(asking.usage, now);
  return (
    <VStack gap={card ? 1 : 3} as="section" className={card && "network-boost-host"} aria-label={card ? t("boost.title") : t("boost.yours")}>
      {card && <BoostCardBody owner={owner} short={card.short} busy={busy && !asking} ask={() => void ask()} openDetails={card.openDetails} />}
      {!card && offer.kind !== "inUse" && own.length > 0 && (
        <VStack as="ul" className="settings-list-group boost-list" gap={0} data-testid="boost.own">
          {own.map((boost) => (
            <HStack as="li" key={boost.id} className="boost-list-row" gap={3} vAlign="center">
              <Zap className="row-icon" strokeWidth={1.5} aria-hidden="true" />
              <VStack className="grow" gap={0}>
                <Text>{t("boost.title")}</Text>
                <small className="muted">{boostTime(boost)}</small>
              </VStack>
              {stoppable(boost) && <Button label={t("boost.stop")} variant="ghost" onClick={() => setStopping(boost)}
                data-testid="boost.stop" />}
            </HStack>
          ))}
        </VStack>
      )}
      {!card && offer.kind === "boost" && (
        <VStack gap={2}>
          <HStack>
            <Button label={t("boost.boostThisGroup")} icon={<Zap />} variant={main} isLoading={busy && !asking}
              onClick={() => void ask()} data-testid="boost.give" />
          </HStack>
          <small className="muted">{t("boost.free", { free: offer.free, total: offer.total })}</small>
        </VStack>
      )}
      {!card && offer.kind === "paywall" && (
        <VStack gap={2}>
          <HStack>
            <Button label={t("boost.boostThisGroup")} icon={<Zap />} variant={main} onClick={() => setPaywall(true)}
              data-testid="boost.give" />
          </HStack>
          <small className="muted">{t("groupUsage.freeHint")}</small>
        </VStack>
      )}
      {!card && offer.kind === "inUse" && (
        <VStack gap={2}>
          {movableBoosts(mine, owner).length > 0 && <HStack>
            <Button label={t("boost.boostThisGroup")} icon={<Zap />} variant={main} onClick={() => setPicking(true)} data-testid="boost.give" />
          </HStack>}
          <Text>{t("boost.allInUse")}</Text>
          <small className="muted">{t("boost.yours")}</small>
          <YourBoostsList mine={mine} />
        </VStack>
      )}
      {changed && <p role="alert" data-testid="boost.changed">{t("groupUsage.changed")}</p>}
      {!!error && <ErrorNotice error={error} />}
      {asking && (
        <Dialog isOpen width={440} purpose="form" onOpenChange={(open) => { if (!open && !busy) setAsking(undefined); }}>
          <DialogHeader title={t("boost.confirmTitle", { group: name })}
            onOpenChange={(open) => { if (!open && !busy) setAsking(undefined); }} />
          <DialogBody>
            <VStack gap={3}>
              {asked && <BoostEffectText effect={asked} />}
              <p>{t("groupUsage.confirmLeft", { free: asking.left, total: asking.total })}</p>
              <small className="muted">{t("boost.confirmBody")}</small>
              <HStack hAlign="end" gap={2}>
                <Button label={t("groupUsage.notNow")} isDisabled={busy} onClick={() => setAsking(undefined)} />
                <Button label={t("groupUsage.useBoost")} variant="primary" isLoading={busy} onClick={() => void confirm(asking)}
                  data-testid="boost.confirm" />
              </HStack>
            </VStack>
          </DialogBody>
        </Dialog>
      )}
      {picking && <MoveBoostDialog owner={owner} group={name} mine={mine} spent={lightMode(known, now)} close={() => setPicking(false)} />}
      {paywall && <BoostPaywall close={() => setPaywall(false)} />}
      {stopping && <StopBoostDialog boost={{ ...stopping, name }} resetsAt={resetsAt} close={() => setStopping(undefined)} />}
    </VStack>
  );
}
