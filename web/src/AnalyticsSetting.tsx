import { t } from "./i18n/runtime";
import { useSyncExternalStore } from "react";
import { HStack, Switch } from "./ui";
import { ChartColumn } from "lucide-react";
import { usageAnalytics } from "./analytics";

function subscribe(listener: () => void) {
  window.addEventListener("impo:analytics-change", listener);
  return () => window.removeEventListener("impo:analytics-change", listener);
}

export function AnalyticsSetting({ compact = false }: { compact?: boolean }) {
  const enabled = useSyncExternalStore(subscribe, usageAnalytics.enabled);
  const control = (
    <Switch
      label={compact ? t("analyticsSetting.usageAnalytics") : t("analyticsSetting.shareUsageAnalytics")}
      value={enabled}
      onChange={usageAnalytics.setEnabled}
      labelPosition={compact ? "start" : undefined}
      labelSpacing={compact ? "spread" : undefined}
      width={compact ? "100%" : undefined}
      description={
        compact
          ? t("analyticsSetting.sharePageVisitsBasicDevice")
          : t("analyticsSetting.helpImproveImpoBySharing")
      }
    />
  );
  return compact ? (
    <HStack gap={3} vAlign="center" width="100%">
      <ChartColumn className="row-icon" strokeWidth={1.5} />
      {control}
    </HStack>
  ) : (
    control
  );
}
