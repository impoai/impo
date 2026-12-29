import { t } from "./i18n/runtime";
import { hostVersion } from "./mini-game-host";
import { HStack, Switch, VStack } from "./ui";
import { NetworkDebugPanel } from "./NetworkDebugPanel";
import { debugMode, useDebugMode, useDebugOverlay } from "./debug-mode";

export function DebugSettings() {
  const enabled = useDebugMode();
  const overlay = useDebugOverlay();
  return (
    <VStack gap={6} data-testid="settings-debug">
      <Switch
        label={t("debugSettings.debugMode")}
        description={t("debugSettings.underEachReplyShowsIts")}
        value={enabled}
        onChange={debugMode.setEnabled}
      />
      {enabled && (
        <>
          <Switch
            label={t("debugSettings.showFrameRateMemory")}
            description={
              window.impoDesktop
                ? t("debugSettings.framesPerSecondSlowFrames")
                : t("debugSettings.framesPerSecondSlowFrames2")
            }
            value={overlay}
            onChange={debugMode.setOverlay}
          />
          <HStack hAlign="between" vAlign="center" gap={2} data-testid="settings-toymix-runtime">
            <span>{t("debugSettings.toymixRuntime")}</span>
            <span>{hostVersion}</span>
          </HStack>
          <NetworkDebugPanel />
        </>
      )}
    </VStack>
  );
}
