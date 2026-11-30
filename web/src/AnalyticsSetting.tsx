import { useSyncExternalStore } from "react";
import { HStack, Switch } from "./ui";
import { ChartColumn } from "lucide-react";
import { usageAnalytics } from "./analytics";

export const usageAnalyticsDescription =
  "Share page visits and basic device information with Google Analytics. No chat content, recordings or account details.";

function subscribe(listener: () => void) {
  window.addEventListener("impo:analytics-change", listener);
  return () => window.removeEventListener("impo:analytics-change", listener);
}

export function AnalyticsSetting({ compact = false }: { compact?: boolean }) {
  const enabled = useSyncExternalStore(subscribe, usageAnalytics.enabled);
  const control = (
    <Switch
      label={compact ? "Usage analytics" : "Share usage analytics"}
      value={enabled}
      onChange={usageAnalytics.setEnabled}
      labelPosition={compact ? "start" : undefined}
      labelSpacing={compact ? "spread" : undefined}
      width={compact ? "100%" : undefined}
      description={
        compact
          ? undefined
          : "Help improve Impo by sharing page visits and basic device information with Google Analytics. No chat content, recordings or account details. Optional; applies to this browser or desktop app. You can turn it off at any time."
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
