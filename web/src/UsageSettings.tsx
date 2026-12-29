import { t } from "./i18n/runtime";
import { useQuery } from "@tanstack/react-query";
import { ProgressBar } from "@astryxdesign/core/ProgressBar";
import { ChevronRight, Zap } from "lucide-react";
import { Button, ErrorNotice, HStack, Loading, Text, VStack } from "./ui";
import { usePersonalAPI, useSession } from "./session";
import { extensions } from "./extensions";
import type { Usage } from "./api/types";
import { usageFooter, usageResets, usageSpent } from "./settings-logic";
import { usageWhyText } from "./group-usage";
import { useMinuteClock } from "./use-minute-clock";
import { BoostersList, BoostState, useGroupBoosts, useMyBoosts, YourBoostsFreeRow, YourBoostsList } from "./Boost";
import { boostOffer, boostStateText } from "./boosts";

export function useUsage(personal = false) {
  const { api } = useSession();
  const personalApi = usePersonalAPI();
  const own = personal && !!api.owner;
  return useQuery({
    queryKey: own ? ["/usage", "personal"] : ["/usage"],
    queryFn: ({ signal }) => (own ? personalApi : api).get<Usage>("/usage", signal),
    refetchOnMount: "always",
    refetchOnWindowFocus: "always",
  });
}

export function UsageCard({ personal = false }: { personal?: boolean }) {
  const { api } = useSession();
  const group = !personal && !!api.owner;
  const usage = useUsage(personal);
  const now = useMinuteClock();
  if (usage.isPending) return <Loading />;
  if (!usage.data)
    return <ErrorNotice error={t("usageSettings.usageUnavailableRightNow")} retry={() => void usage.refetch()} />;
  const { percent, resetsAt } = usage.data;
  const why = group ? usageWhyText(usage.data, now) : usageSpent(percent);
  return (
    <VStack className="settings-group" gap={3}>
      <ProgressBar
        label={t("usageSettings.thisWeek")}
        value={percent}
        max={100}
        hasValueLabel
        formatValueLabel={(value) => t("settings.used", { percent: value / 100 })}
        variant={percent >= 100 ? "error" : "accent"}
      />
      <small className="muted">{usageResets(resetsAt)}</small>
      {why && <small>{why}</small>}
      {extensions.usageActions.map((UsageAction, i) => (
        <UsageAction key={i} personal={!group} />
      ))}
    </VStack>
  );
}

export function UsageSettings({ account = false, openBoost, openPlan }: {
  account?: boolean;
  openBoost: () => void;
  openPlan: () => void;
}) {
  const { api } = useSession();
  const personal = account || !api.owner;
  return (
    <VStack gap={3}>
      <UsageCard personal={personal} />
      {personal ? <PersonalBoosts openPlan={openPlan} /> : <GroupBoostsPart openBoost={openBoost} />}
      <small className="settings-help">{usageFooter(!personal)}</small>
    </VStack>
  );
}

function PersonalBoosts({ openPlan }: { openPlan: () => void }) {
  const boosts = useMyBoosts();
  if (!boosts.data) return null;
  const { mine } = boosts.data;
  const offer = boostOffer(mine);
  return (
    <VStack gap={2} as="section" aria-labelledby="usage-boosts-title" data-testid="usage.boosts">
      <small className="muted" id="usage-boosts-title">{t("boost.yours")}</small>
      {offer.kind === "paywall" ? <YourBoostsFreeRow openPlan={openPlan} /> : <>
        <small>{t("boost.free", { free: mine.free, total: mine.total })}</small>
        <YourBoostsList mine={mine} />
      </>}
    </VStack>
  );
}

function GroupBoostsPart({ openBoost }: { openBoost: () => void }) {
  const usage = useUsage();
  const boosts = useGroupBoosts();
  const count = usage.data?.boosts ?? boosts.data?.boosts.length;
  return (
    <VStack gap={3} data-testid="usage.group-boosts">
      {count !== undefined && <BoostState boosted={count > 0} count={count} />}
      {boosts.data && <BoostersList boosts={boosts.data.boosts} />}
      <VStack className="settings-list-group" gap={0}>
        <Button label={t("boost.title")} variant="row" width="100%" className="settings-row" onClick={openBoost}
          data-testid="usage.boost">
          <HStack gap={3} vAlign="center" className="row-inner">
            <Zap className="row-icon" strokeWidth={1.5} />
            <VStack className="grow" gap={1}>
              <Text>{t("boost.title")}</Text>
              {count !== undefined && <small>{boostStateText(count > 0, count)}</small>}
            </VStack>
            <ChevronRight className="row-chevron" />
          </HStack>
        </Button>
      </VStack>
    </VStack>
  );
}
