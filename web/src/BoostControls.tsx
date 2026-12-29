import { Zap } from "lucide-react";
import { t } from "./i18n/runtime";
import { Button } from "./ui";

export function BoostPill({ boosted, count, open }: { boosted: boolean | undefined; count?: number; open: () => void }) {
  if (boosted === undefined) return null;
  const label = !boosted ? t("boost.notBoosted") : count ? t("boost.boostedCount", { count }) : t("boost.boosted");
  return (
    <Button label={label} variant="secondary" size="sm"
      className="boost-pill" data-boosted={boosted || undefined}
      icon={boosted ? <Zap fill="currentColor" aria-hidden="true" /> : undefined}
      onClick={open} data-testid="group.info.boost" />
  );
}
