import { useNavigate } from "react-router";
import { Button, Row, Switch, VStack } from "./ui";
import { debugMode, useDebugMode, useDebugOverlay } from "./debug-mode";

/** Debug mode's tools (contracts/internal/debug.md): the performance overlay, the usage note, the model picker. */
export function DebugSettings() {
  const debug = useDebugMode();
  const navigate = useNavigate();
  const overlay = useDebugOverlay();
  return (
    <VStack gap={6} data-testid="settings-debug">
      <Switch
        label="Show frame rate and memory"
        description={
          window.impoDesktop
            ? "Frames per second, slow frames, Impo's memory and this Mac's memory, at the left edge of the window."
            : "Frames per second, slow frames and this page's memory, at the left edge of the window."
        }
        value={overlay}
        onChange={debugMode.setOverlay}
      />
      <p className="muted">
        Under each reply, Debug mode also shows its model, tokens (with cached)
        and credits.
      </p>
      {debug && (
        <Row
          title="Model"
          detail="Mode, Power model and all models (Debug)"
          onClick={() => navigate("/settings#model", { state: { fromIndex: true } })}
        />
      )}
      <Button
        label="Turn off Debug mode"
        variant="secondary"
        onClick={() => debugMode.setEnabled(false)}
      />
    </VStack>
  );
}
