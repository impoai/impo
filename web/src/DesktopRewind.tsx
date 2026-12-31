import { t } from "./i18n/runtime";
import { createContext, useCallback, useContext, useEffect, useId, useRef, useState, type KeyboardEvent, type PointerEvent, type ReactNode } from "react";
import { useNavigate } from "react-router";
import { useQueryClient } from "@tanstack/react-query";
import { BookOpen, ChevronDown, Menu, Square } from "lucide-react";
import { useSwitchSpace } from "./FamilyContext";
import { useDesktopConnection } from "./Desktop";
import { StripCell } from "./StarredCircles";
import type { DesktopRewindState } from "../../contracts/desktop";
import { rewindClock, rewindShortcutAction } from "./rewind-controls";
import {
  VStack,
  HStack,
  Button,
  Dialog,
  DialogBody,
  DialogFooter,
  DialogHeader,
  ErrorNotice,
  RewindMark,
} from "./ui";

type RewindConnection = {
  state?: DesktopRewindState;
  update: (state: DesktopRewindState) => void;
};

const RewindContext = createContext<RewindConnection>({
  update: () => undefined,
});

export const useDesktopRewind = () => useContext(RewindContext);

export const bridgeError = (error: unknown) =>
  new Error(
    String((error as Error | undefined)?.message || error).replace(
      /^Error invoking remote method '[^']+': (?:Error: )?/,
      "",
    ),
  );

export function DesktopRewindProvider({ ready, children }: { ready: boolean; children: ReactNode }) {
  const bridge = window.impoDesktop;
  const [state, setState] = useState<DesktopRewindState>();
  const revision = useRef(0);
  const update = useCallback((value: DesktopRewindState) => {
    revision.current++;
    setState((previous) => previous && JSON.stringify(previous) === JSON.stringify(value) ? previous : value);
  }, []);
  useEffect(() => {
    if (!bridge?.rewindState || !ready) {
      setState(undefined);
      return;
    }
    let alive = true;
    let timer: ReturnType<typeof setTimeout>;
    let interval = 1000;
    const refresh = () => {
      const request = revision.current;
      void bridge.rewindState().then((value) => {
        if (alive && request === revision.current) {
          interval = value.status === "idle" ? 1000 : 500;
          update(value);
        }
      }, () => undefined).finally(() => {
        if (alive) timer = setTimeout(refresh, interval);
      });
    };
    refresh();
    return () => {
      alive = false;
      clearTimeout(timer);
    };
  }, [bridge, ready, update]);
  return (
    <RewindContext.Provider value={{ state: ready ? state : undefined, update }}>
      {children}
    </RewindContext.Provider>
  );
}

export async function desktopRewindBusy(): Promise<boolean> {
  const bridge = window.impoDesktop;
  if (!bridge?.rewindState) return false;
  try {
    return (await bridge.rewindState()).status !== "idle";
  } catch {
    return false;
  }
}

export function DesktopRewindControl({
  openSession,
}: {
  openSession: (id: string) => void;
}) {
  const bridge = window.impoDesktop;
  const { state, update: setState } = useContext(RewindContext);
  const connection = useDesktopConnection();
  const navigate = useNavigate();
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>();
  const [confirming, setConfirming] = useState(false);
  if (!bridge?.rewindState || bridge.platform !== "darwin") return null;
  if (!state) return connection.error ? <ErrorNotice error={connection.error} retry={connection.retry} /> : null;
  if (!state.available) return <p role="status">{t("desktop.rewind.rewindThisComputerNeedsMacos")}</p>;
  const stop = async () => {
    setError(undefined);
    setBusy(true);
    try {
      setState(await bridge.rewindStop());
    } catch (error) {
      setError(bridgeError(error));
    } finally {
      setBusy(false);
    }
  };
  const recording = state.status === "recording" || state.status === "ending";
  const sourceWords = (value: string, name: string) =>
    value === "on"
      ? name
      : value === "off"
        ? t("desktopRewind.sourceOff", { source: name })
        : t("desktopRewind.sourceUnavailable", { source: name });
  return (
    <VStack as="section" gap={4} className="desktop-rewind">
      {recording ? (
        <>
          <p className="status" role="status">
            {state.activity}
          </p>
          {state.sources && (
            <small className="note-hint">
              {sourceWords(state.sources.systemAudio, t("desktopRewind.macAudio"))} ·{" "}
              {sourceWords(state.sources.microphone, t("desktopRewind.microphone"))}
            </small>
          )}
          <HStack gap={2} wrap="wrap">
            {state.sessionId && !state.device && !state.registrationPending && (
              <Button
                label={t("desktopRewind.openLiveNotes")}
                variant="secondary"
                icon={<BookOpen />}
                onClick={() => openSession(state.sessionId!)}
              />
            )}
            <Button
              label={t("desktopRewind.stopRewind")}
              variant="destructive"
              icon={<Square />}
              isDisabled={busy || state.status === "ending"}
              onClick={() => setConfirming(true)}
            />
          </HStack>
        </>
      ) : (
        <>
          <Button
            label={t("desktopRewind.startRewindThisMac")}
            variant="primary"
            width="100%"
            icon={<RewindMark />}
            isLoading={state.status === "starting"}
            data-testid="echo.start"
            onClick={() => navigate("/rewind/start")}
          />
          {!!state.activity && (
            <p className="note-hint" role="status">
              {state.activity}
            </p>
          )}
        </>
      )}
      {!!(error || state.error) && (
        <ErrorNotice error={error || new Error(state.error)} />
      )}
      {confirming && (
        <StopRewindDialog
          onClose={() => setConfirming(false)}
          onStop={() => {
            setConfirming(false);
            void stop();
          }}
        />
      )}
    </VStack>
  );
}

/** As on iOS and Android: a running Rewind stops from the app only after "Stop Rewind?". */
export function StopRewindDialog({
  onClose,
  onStop,
}: {
  onClose: () => void;
  onStop: () => void;
}) {
  const { state } = useDesktopRewind();
  return (
    <Dialog
      isOpen
      onOpenChange={(open) => !open && onClose()}
      purpose="info"
      width="calc(var(--spacing-10) * 10)"
    >
      <DialogHeader
        title={t("desktopRewind.stopRewind2")}
        onOpenChange={(open) => !open && onClose()}
      />
      <DialogBody gap={4}>
        <p className="muted">{t(state?.device ? "localRewind.stop" : "desktopRewind.impoFinishesNotesFromWhat")}</p>
        {state?.unsavedMs !== undefined && (
          <p className="status attention" role="alert">
            {t("desktopRewind.stopDeletesAudio", { minutes: Math.round(state.unsavedMs / 60_000) })}
          </p>
        )}
      </DialogBody>
      <DialogFooter>
        <Button label={t("desktopRewind.keepGoing")} variant="secondary" onClick={onClose} />
        <Button label={t("desktopRewind.stopRewind")} variant="destructive" onClick={onStop} />
      </DialogFooter>
    </Dialog>
  );
}

export function DesktopRewindCache() {
  const { state } = useContext(RewindContext);
  const cache = useQueryClient();
  const previousSession = useRef<string | undefined>(undefined);
  useEffect(() => {
    if (previousSession.current && !state?.sessionId)
      void cache.invalidateQueries({ queryKey: ["echo-notes"] });
    previousSession.current = state?.sessionId;
  }, [cache, state?.sessionId]);
  return null;
}

function useRewindClock(state: DesktopRewindState | undefined, active: boolean) {
  const [, tick] = useState(0);
  useEffect(() => {
    if (!active) return;
    const timer = window.setInterval(() => tick((n) => n + 1), 1000);
    return () => window.clearInterval(timer);
  }, [active]);
  return state ? rewindClock(state, Date.now()) : "";
}

export function GroupListRewindButton({ strip = false }: { strip?: boolean }) {
  const { state } = useDesktopRewind();
  const action = rewindShortcutAction(state?.status);
  const clock = useRewindClock(state, action === "live");
  const clockId = useId();
  const navigate = useNavigate();
  const switchSpace = useSwitchSpace();
  if (!window.impoDesktop?.rewindStart || state?.available === false) return null;
  const open = () => {
    if (action === "live") switchSpace(undefined, () => navigate("/rewind"));
    else if (action === "start") switchSpace(undefined, () => navigate("/rewind/start"));
  };
  if (strip)
    return (
      <span className="star-cell">
        <StripCell label={action === "live" ? <span id={clockId} className="rewind-countdown">{clock}</span> : t("app.rewind")} dims={action !== "live"}>
          <Button label={action === "live" ? t("desktopRewind.inProgress") : t("app.rewind")} variant="toolbar" isIconOnly
            isLoading={action === "starting"} icon={<RewindMark size={26} />} onClick={open} data-testid="groups.rewind"
            aria-describedby={action === "live" ? clockId : undefined} />
          {action === "live" && <span className="rewind-record-dot" aria-hidden="true" />}
        </StripCell>
      </span>
    );
  return (
    <Button
      label={action === "live" ? t("desktopRewind.inProgress") : t("app.rewind")}
      variant="toolbar"
      className="group-list-rewind"
      isLoading={action === "starting"}
      isIconOnly={action !== "live"}
      icon={action === "live" ? undefined : <span className="centre-tab-icon rewind-tab-icon"><RewindMark size={22} /></span>}
      data-testid="groups.rewind"
      aria-describedby={action === "live" ? clockId : undefined}
      onClick={open}
    >
      {action === "live" && <RecordingCountdown id={clockId} clock={clock} />}
    </Button>
  );
}

function RecordingCountdown({ id, clock }: { id: string; clock: string }) {
  return <span id={id} className="rewind-countdown"><span className="rewind-record-dot" aria-hidden="true" />{clock}</span>;
}

/**
 * Loudness history drawn as square pixels, with the geometry and age fade of
 * ios/App/ListeningShared/EchoWaveform.swift: eleven rows, dim idle grid, newest on the right.
 */
function PixelWave({
  levels,
  speaking,
}: {
  levels: number[];
  speaking: boolean;
}) {
  const ref = useRef<HTMLCanvasElement>(null);
  useEffect(() => {
    const canvas = ref.current;
    const context = canvas?.getContext("2d");
    if (!canvas || !context) return;
    const width = canvas.width,
      height = canvas.height,
      rows = 11,
      pitch = height / rows,
      columns = Math.max(1, Math.floor(width / pitch)),
      edge = Math.max(1, pitch * 0.67),
      origin = (width - columns * pitch) / 2,
      samples = levels.length ? levels.slice(-32) : new Array(32).fill(0);
    context.clearRect(0, 0, width, height);
    context.fillStyle = getComputedStyle(canvas).color;
    for (let column = 0; column < columns; column++) {
      const level =
        samples[
          Math.min(
            samples.length - 1,
            Math.floor((column * samples.length) / columns),
          )
        ]!;
      const half = level * Math.floor(rows / 2);
      const age = column / Math.max(1, columns - 1);
      for (let row = 0; row < rows; row++) {
        const lit =
          level > 0.015 && Math.abs(row - Math.floor(rows / 2)) <= half;
        const opacity = lit ? (0.48 + age * 0.52) * (speaking ? 1 : 0.55) : 0.1;
        context.globalAlpha = opacity;
        context.beginPath();
        context.roundRect(
          origin + column * pitch + (pitch - edge) / 2,
          row * pitch + (pitch - edge) / 2,
          edge,
          edge,
          Math.min(0.8, edge * 0.15),
        );
        context.fill();
      }
    }
  }, [levels, speaking]);
  return (
    <canvas
      ref={ref}
      className="pixel-wave"
      width="240"
      height="108"
      aria-hidden="true"
    />
  );
}

export function DesktopRewindWindow() {
  const bridge = window.impoDesktop;
  const { state, update } = useContext(RewindContext);
  const active = !!state?.available && (state.status === "recording" || state.status === "ending");
  const wasActive = useRef(false);
  const [stopNotice, setStopNotice] = useState<string>();
  useEffect(() => {
    if (active) setStopNotice(undefined);
    else if (wasActive.current) setStopNotice(state?.error);
    wasActive.current = active;
  }, [active, state?.error]);
  if (!bridge || !state) return null;
  if (active)
    return (
      <FloatingRewind key={state.sessionId} state={state} stop={async () => update(await bridge.rewindStop())} />
    );
  if (!stopNotice) return null;
  return (
    <VStack className="rewind-overlay">
      <VStack as="section" aria-label={t("desktop.rewind.rewindStopped")} className="rewind-window" gap={3} padding={3} width="calc(var(--spacing-10) * 8)">
        <p className="status attention" role="alert">{stopNotice}</p>
        <HStack hAlign="end">
          <Button label={t("desktopRewind.ok")} variant="secondary" size="sm" onClick={() => setStopNotice(undefined)} />
        </HStack>
      </VStack>
    </VStack>
  );
}

type Point = { x: number; y: number };

function windowPosition(panel: HTMLElement, point: Point): Point {
  const container = panel.parentElement!;
  return {
    x: Math.max(0, Math.min(point.x, container.clientWidth - panel.offsetWidth)),
    y: Math.max(0, Math.min(point.y, container.clientHeight - panel.offsetHeight)),
  };
}

function currentPosition(panel: HTMLElement): Point {
  return { x: panel.offsetLeft, y: panel.offsetTop };
}

const moveByKey: Record<string, Point> = {
  ArrowUp: { x: 0, y: -16 },
  ArrowDown: { x: 0, y: 16 },
  ArrowLeft: { x: -16, y: 0 },
  ArrowRight: { x: 16, y: 0 },
};

const compactRewindKey = "impo:compact-rewind-controls";

function storedCompactRewind() {
  try { return localStorage.getItem(compactRewindKey) === "1"; }
  catch { return false; }
}

function FloatingRewind({ state, stop }: { state: DesktopRewindState; stop: () => Promise<void> }) {
  const navigate = useNavigate();
  const switchSpace = useSwitchSpace();
  const [levels, setLevels] = useState<number[]>([]);
  const clock = useRewindClock(state, true);
  const clockId = useId();
  const [error, setError] = useState<unknown>();
  const [confirming, setConfirming] = useState(false);
  const [position, setPosition] = useState<Point>();
  const [compact, setCompact] = useState(storedCompactRewind);
  const panelRef = useRef<HTMLElement>(null);
  const drag = useRef<{ pointer: number; grab: Point; start: Point } | null>(null);
  const moved = useRef(false);
  const modeButton = useRef<HTMLButtonElement>(null);
  const focusModeButton = useRef(false);

  const changeMode = (next: boolean) => {
    focusModeButton.current = true;
    setCompact(next);
    try { localStorage.setItem(compactRewindKey, next ? "1" : "0"); } catch {}
  };
  const microphoneLost = state.status === "recording" && !!state.sources?.microphone.startsWith("error");
  useEffect(() => {
    if (microphoneLost) setCompact(false);
  }, [microphoneLost]);
  const macSound = state.status === "recording" ? state.sources?.systemAudio : undefined;
  const lastMacSound = useRef(macSound);
  useEffect(() => {
    if (lastMacSound.current === "on" && macSound?.startsWith("error")) setCompact(false);
    lastMacSound.current = macSound;
  }, [macSound]);
  useEffect(() => {
    if (focusModeButton.current) {
      focusModeButton.current = false;
      modeButton.current?.focus({ preventScroll: true });
    }
  }, [compact]);

  useEffect(() => {
    setLevels((previous) => [...previous.slice(-31), state.level]);
  }, [state]);
  useEffect(() => {
    const panel = panelRef.current;
    if (!panel?.parentElement) return;
    const observer = new ResizeObserver(() => {
      setPosition((previous) => {
        if (!previous) return previous;
        const next = windowPosition(panel, previous);
        return next.x === previous.x && next.y === previous.y ? previous : next;
      });
    });
    observer.observe(panel);
    observer.observe(panel.parentElement);
    return () => observer.disconnect();
  }, []);

  const dragHandlers = {
    onPointerDown(event: PointerEvent<HTMLButtonElement>) {
      const panel = panelRef.current;
      if (!panel || event.button !== 0 || drag.current) return;
      const { left, top } = panel.getBoundingClientRect();
      const start = { x: event.clientX, y: event.clientY };
      moved.current = false;
      drag.current = { pointer: event.pointerId, grab: { x: start.x - left, y: start.y - top }, start };
      event.currentTarget.setPointerCapture(event.pointerId);
    },
    onPointerMove(event: PointerEvent<HTMLButtonElement>) {
      const panel = panelRef.current;
      const held = drag.current;
      if (!panel?.parentElement || held?.pointer !== event.pointerId) return;
      if (!moved.current && Math.hypot(event.clientX - held.start.x, event.clientY - held.start.y) < 5) return;
      moved.current = true;
      const { left, top } = panel.parentElement.getBoundingClientRect();
      setPosition(windowPosition(panel, { x: event.clientX - left - held.grab.x, y: event.clientY - top - held.grab.y }));
    },
    onLostPointerCapture(event: PointerEvent<HTMLButtonElement>) {
      if (drag.current?.pointer === event.pointerId) drag.current = null;
    },
    onKeyDown(event: KeyboardEvent<HTMLButtonElement>) {
      const panel = panelRef.current;
      const delta = moveByKey[event.key];
      if (!panel || !delta) return;
      event.preventDefault();
      const current = currentPosition(panel);
      setPosition(windowPosition(panel, { x: current.x + delta.x, y: current.y + delta.y }));
    },
  };

  return (
    <VStack className="rewind-overlay" data-compact={compact || undefined}>
      <VStack
        as="section"
        aria-label={t("desktopRewind.personalRewind")}
        className="rewind-window"
        ref={panelRef}
        style={position ? { left: position.x, top: position.y, right: "auto" } : undefined}
        gap={1}
      >
        {compact ? (
          <Button
            ref={modeButton}
            label={t("desktopRewind.expandControls")}
            tooltip={t("desktopRewind.expandControls")}
            variant="ghost"
            className="rewind-pill-button"
            aria-describedby={clockId}
            style={{ cursor: "grab", touchAction: "none" }}
            onClick={(event) => {
              if (!moved.current || event.detail === 0) changeMode(false);
            }}
            {...dragHandlers}
          >
            <RecordingCountdown id={clockId} clock={clock} />
          </Button>
        ) : (
          <>
            <HStack gap={1} padding={1} vAlign="center">
              <Button
                label={t("desktopRewind.moveRewindWindow")}
                tooltip={t("desktopRewind.dragOrUseArrowKeys")}
                icon={<Menu />}
                isIconOnly
                variant="ghost"
                style={{ cursor: "grab", touchAction: "none" }}
                {...dragHandlers}
              />
              <Button
                label={t(state.device ? "desktopRewind.personalRewind" : "desktopRewind.openLiveRewindNotesPersonal")}
                variant="ghost"
                icon={<RewindMark size={24} />}
                isDisabled={!state.sessionId || state.registrationPending}
                onClick={() => {
                  if (state.sessionId) switchSpace(undefined, () => navigate(state.device ? "/rewind" : `/rewind?note=${state.sessionId}`));
                }}
              >
                <VStack as="span" hAlign="start">
                  <strong>{t("app.rewind")}</strong>
                  <small className="rewind-clock">{state.status === "ending" ? state.activity : clock}</small>
                </VStack>
              </Button>
              <PixelWave levels={levels} speaking={state.level > 0.05} />
              <Button
                ref={modeButton}
                label={t("desktopRewind.minimizeControls")}
                tooltip={t("desktopRewind.minimizeControls")}
                icon={<ChevronDown />}
                isIconOnly
                variant="ghost"
                onClick={() => changeMode(true)}
              />
              <Button
                label={t("desktopRewind.stopRewind")}
                icon={<Square />}
                isIconOnly
                variant="secondary"
                isDisabled={state.status === "ending"}
                onClick={() => setConfirming(true)}
              />
            </HStack>
            {!!state.error && state.status === "recording" && (
              <VStack padding={2}>
                <p className="status attention" role="alert">{state.error}</p>
              </VStack>
            )}
            {!!error && <ErrorNotice error={error} />}
          </>
        )}
        {confirming && (
          <StopRewindDialog
            onClose={() => setConfirming(false)}
            onStop={async () => {
              setConfirming(false);
              setError(undefined);
              try {
                await stop();
              } catch (failure) {
                setError(bridgeError(failure));
              }
            }}
          />
        )}
      </VStack>
    </VStack>
  );
}
