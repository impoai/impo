import { createContext, useCallback, useContext, useEffect, useRef, useState, type ReactNode } from "react";
import { useNavigate } from "react-router";
import { useQueryClient } from "@tanstack/react-query";
import { BookOpen, Menu, Square } from "lucide-react";
import { useSwitchSpace } from "./FamilyContext";
import {
  desktopRewindHours,
  type DesktopRewindState,
} from "../../contracts/desktop";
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

/**
 * Rewind on this Mac (contracts/echo-sessions.md, Sources: `desktop`): the Desktop app records what
 * plays on the machine — a meeting heard in headphones included — together with the microphone, and
 * uploads it as a Rewind session. Shown only inside the Desktop app; the browser has no such recorder.
 */
export function DesktopRewindControl({
  openSession,
}: {
  openSession: (id: string) => void;
}) {
  const bridge = window.impoDesktop;
  const { state, update: setState } = useContext(RewindContext);
  const [hours, setHours] = useState<string>("1");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>();
  const [confirming, setConfirming] = useState(false);
  const hasRecovery = !!state?.recovery && (state.recovery.pendingSessions > 0 || state.recovery.blockedSessions > 0 || state.recovery.legacySessions > 0);
  if (!bridge?.rewindState || !state || (!state.available && !hasRecovery)) return null;
  const action = async (run: () => Promise<DesktopRewindState>) => {
    setError(undefined);
    setBusy(true);
    try {
      setState(await run());
    } catch (error) {
      setError(error);
    } finally {
      setBusy(false);
    }
  };
  const recording = state.status === "recording" || state.status === "ending";
  const needsScreen =
    state.permissions.screen !== "granted" && state.status === "idle";
  const sourceWords = (value: string, name: string) =>
    value === "on"
      ? name
      : value === "off"
        ? `${name} off`
        : `${name} unavailable`;
  return (
    <VStack as="section" gap={4} className="desktop-rewind">
      {state.available && (recording ? (
        <>
          <p className="status" role="status">
            {state.activity}
          </p>
          {state.sources && (
            <small className="note-hint">
              {sourceWords(state.sources.systemAudio, "Mac audio")} ·{" "}
              {sourceWords(state.sources.microphone, "microphone")}
            </small>
          )}
          <HStack gap={2} wrap="wrap">
            {state.sessionId && (
              <Button
                label="Open live notes"
                variant="secondary"
                icon={<BookOpen />}
                onClick={() => openSession(state.sessionId!)}
              />
            )}
            <Button
              label="Stop Rewind"
              variant="destructive"
              icon={<Square />}
              isDisabled={busy || state.status === "ending"}
              onClick={() => setConfirming(true)}
            />
          </HStack>
        </>
      ) : (
        <>
          <HStack
            gap={2}
            wrap="wrap"
            vAlign="center"
            role="group"
            aria-label="Rewind for"
          >
            <small className="rewind-choices-label">Rewind for</small>
            {desktopRewindHours.map((value) => (
              <Button
                key={value}
                label={`${value} hour${value === 1 ? "" : "s"}`}
                variant={String(value) === hours ? "primary" : "secondary"}
                aria-pressed={String(value) === hours}
                onClick={() => setHours(String(value))}
              />
            ))}
          </HStack>
          <Button
            label="Start Rewind on this Mac"
            variant="primary"
            width="100%"
            icon={<RewindMark />}
            isLoading={busy || state.status === "starting"}
            onClick={() =>
              // Rewind records only in Personal (contracts/family-everyday.md): never a Family owner.
              void action(() => bridge.rewindStart({ hours: Number(hours) }))
            }
          />
          <small className="note-hint">
            Records what plays on this Mac — a meeting heard in your headphones
            included — together with the microphone. Notes are written as it
            goes. Rewind stops by itself after this long, or earlier when you
            stop it.
          </small>
          {!!state.activity && (
            <p className="note-hint" role="status">
              {state.activity}
            </p>
          )}
          {needsScreen && (
            <HStack gap={3} wrap="wrap" vAlign="center">
              <p className="status attention">
                Mac audio needs Screen Recording for Impo Computer Use
                {state.permissions.screen === "denied"
                  ? " (currently off)"
                  : ""}
                .
              </p>
              <Button
                label="Allow screen recording"
                variant="secondary"
                size="sm"
                onClick={() =>
                  void action(async () => {
                    await bridge.permission("screen");
                    return bridge.rewindState();
                  })
                }
              />
            </HStack>
          )}
        </>
      ))}
      {state.recovery && hasRecovery && (
        <VStack gap={3} as="section" aria-label="Saved Rewind audio">
          {(state.recovery.pendingSessions > 0 || state.recovery.blockedSessions > 0) && (
            <p className="status attention" role="status">
              {state.recovery.message ?? `${state.recovery.pendingSessions} saved Rewind${state.recovery.pendingSessions === 1 ? "" : "s"} waiting to sync.`}
            </p>
          )}
          {state.recovery.legacySessions > 0 && (
            <p className="note-hint" role="status">
              Recordings from an older version are saved on this Mac. Their account and upload identity could not be verified, so automatic sync is unavailable.
            </p>
          )}
          <HStack gap={3} wrap="wrap">
            {bridge.rewindRetryUploads && state.recovery.pendingSessions > 0 && (
              <Button label="Retry sync" variant="secondary" isDisabled={busy} onClick={() => void action(() => bridge.rewindRetryUploads!())} />
            )}
            {bridge.rewindRevealSavedAudio && (
              <Button label="Show saved files" variant="secondary" isDisabled={busy} onClick={() => void bridge.rewindRevealSavedAudio!().catch(setError)} />
            )}
          </HStack>
        </VStack>
      )}
      {!!(error || state.error) && (
        <ErrorNotice error={error || new Error(state.error)} />
      )}
      {confirming && (
        <StopRewindDialog
          onClose={() => setConfirming(false)}
          onStop={() => {
            setConfirming(false);
            void action(() => bridge.rewindStop());
          }}
        />
      )}
    </VStack>
  );
}

/** As on iOS and Android: a running Rewind stops from the app only after "Stop Rewind?". */
function StopRewindDialog({
  onClose,
  onStop,
}: {
  onClose: () => void;
  onStop: () => void;
}) {
  return (
    <Dialog
      isOpen
      onOpenChange={(open) => !open && onClose()}
      purpose="info"
      width="calc(var(--spacing-10) * 10)"
    >
      <DialogHeader
        title="Stop Rewind?"
        onOpenChange={(open) => !open && onClose()}
      />
      <DialogBody gap={4}>
        <p className="muted">Impo finishes the notes from what it heard so far.</p>
      </DialogBody>
      <DialogFooter>
        <Button label="Keep going" variant="secondary" onClick={onClose} />
        <Button label="Stop Rewind" variant="destructive" onClick={onStop} />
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

const elapsed = (startedAt?: string) => {
  const seconds = startedAt
    ? Math.max(0, Math.floor((Date.now() - Date.parse(startedAt)) / 1000) || 0)
    : 0;
  const part = (n: number) => String(n).padStart(2, "0");
  return `${part(Math.floor(seconds / 3600))}:${part(Math.floor(seconds / 60) % 60)}:${part(seconds % 60)}`;
};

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
  if (!bridge || !state?.available || (state.status !== "recording" && state.status !== "ending")) return null;
  return (
    <FloatingRewind key={state.sessionId} state={state} stop={async () => update(await bridge.rewindStop())} />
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

function FloatingRewind({ state, stop }: { state: DesktopRewindState; stop: () => Promise<void> }) {
  const navigate = useNavigate();
  const switchSpace = useSwitchSpace();
  const [levels, setLevels] = useState<number[]>([]);
  const [, tick] = useState(0);
  const [error, setError] = useState<unknown>();
  const [confirming, setConfirming] = useState(false);
  const [position, setPosition] = useState<Point>();
  const panelRef = useRef<HTMLElement>(null);
  const drag = useRef<{ pointer: number; grab: Point } | null>(null);
  useEffect(() => {
    setLevels((previous) => [...previous.slice(-31), state.level]);
  }, [state]);
  useEffect(() => {
    const timer = setInterval(() => tick((n) => n + 1), 1000);
    return () => clearInterval(timer);
  }, []);
  useEffect(() => {
    const panel = panelRef.current;
    if (!panel?.parentElement) return;
    const observer = new ResizeObserver(() => {
      setPosition((previous) => previous && windowPosition(panel, previous));
    });
    observer.observe(panel);
    observer.observe(panel.parentElement);
    return () => observer.disconnect();
  }, []);

  return (
    <VStack className="rewind-overlay">
      <VStack
        as="section"
        aria-label="Personal Rewind"
        className="rewind-window"
        ref={panelRef}
        style={position ? { left: position.x, top: position.y, right: "auto" } : undefined}
        gap={1}
      >
        <HStack gap={1} padding={1} vAlign="center">
          <Button
            label="Move Rewind window"
            tooltip="Drag or use the arrow keys to move Rewind"
            icon={<Menu />}
            isIconOnly
            variant="ghost"
            style={{ cursor: "grab", touchAction: "none" }}
            onPointerDown={(event) => {
              const panel = panelRef.current;
              if (!panel || event.button !== 0 || drag.current) return;
              const { left, top } = panel.getBoundingClientRect();
              drag.current = { pointer: event.pointerId, grab: { x: event.clientX - left, y: event.clientY - top } };
              event.currentTarget.setPointerCapture(event.pointerId);
            }}
            onPointerMove={(event) => {
              const panel = panelRef.current;
              const held = drag.current;
              if (!panel?.parentElement || held?.pointer !== event.pointerId) return;
              const { left, top } = panel.parentElement.getBoundingClientRect();
              setPosition(windowPosition(panel, { x: event.clientX - left - held.grab.x, y: event.clientY - top - held.grab.y }));
            }}
            onLostPointerCapture={(event) => { if (drag.current?.pointer === event.pointerId) drag.current = null; }}
            onKeyDown={(event) => {
              const panel = panelRef.current;
              const delta = moveByKey[event.key];
              if (!panel || !delta) return;
              event.preventDefault();
              const current = currentPosition(panel);
              setPosition(windowPosition(panel, { x: current.x + delta.x, y: current.y + delta.y }));
            }}
          />
          <Button
            label="Open live Rewind notes in Personal"
            variant="ghost"
            icon={<RewindMark size={24} />}
            isDisabled={!state.sessionId}
            onClick={() => {
              if (state.sessionId) switchSpace(undefined, () => navigate(`/rewind?note=${state.sessionId}`));
            }}
          >
            <VStack as="span" hAlign="start">
              <strong>Rewind</strong>
              <small className="rewind-clock">{state.status === "ending" ? state.activity : elapsed(state.startedAt)}</small>
            </VStack>
          </Button>
          <PixelWave levels={levels} speaking={state.level > 0.05} />
          <Button
            label="Stop Rewind"
            icon={<Square />}
            isIconOnly
            variant="secondary"
            isDisabled={state.status === "ending"}
            onClick={() => setConfirming(true)}
          />
        </HStack>
        {!!error && <ErrorNotice error={error} />}
        {confirming && (
          <StopRewindDialog
            onClose={() => setConfirming(false)}
            onStop={async () => {
              setConfirming(false);
              setError(undefined);
              try {
                await stop();
              } catch (failure) {
                setError(failure);
              }
            }}
          />
        )}
      </VStack>
    </VStack>
  );
}
