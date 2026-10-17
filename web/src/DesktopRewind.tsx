import { useEffect, useRef, useState } from "react";
import { useNavigate } from "react-router";
import { useQueryClient } from "@tanstack/react-query";
import { BookOpen, Square } from "lucide-react";
import {
  desktopRewindHours,
  type DesktopRewindState,
} from "../../contracts/desktop";
import { VStack, HStack, Button, ErrorNotice, RewindMark } from "./ui";

/** The Desktop recorder's state, re-read every `interval` ms; undefined outside the Desktop app. */
function useDesktopRewind(interval: number) {
  const bridge = window.impoDesktop;
  const cache = useQueryClient();
  const [state, setState] = useState<DesktopRewindState>();
  useEffect(() => {
    if (!bridge?.rewindState) return;
    let alive = true;
    const refresh = () =>
      void bridge.rewindState().then(
        (value) => {
          if (!alive) return;
          setState((previous) => {
            // the session's Note list changes when a recording ends: re-read it
            if (previous?.sessionId && !value.sessionId)
              void cache.invalidateQueries({ queryKey: ["echo-notes"] });
            return value;
          });
        },
        () => undefined,
      );
    refresh();
    const timer = setInterval(refresh, interval);
    return () => {
      alive = false;
      clearInterval(timer);
    };
  }, [bridge, cache, interval]);
  return [state, setState] as const;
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
  const [state, setState] = useDesktopRewind(2000);
  const [hours, setHours] = useState<string>("1");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>();
  if (!bridge?.rewindState || !state?.available) return null;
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
      {recording ? (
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
              onClick={() => void action(() => bridge.rewindStop())}
            />
          </HStack>
        </>
      ) : (
        <>
          <VStack gap={2}>
            <small className="rewind-choices-label">Rewind for</small>
            <HStack gap={2} wrap="wrap" role="group" aria-label="Rewind for">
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
          </VStack>
          <Button
            label="Start Rewind on this Mac"
            variant="primary"
            width="100%"
            icon={<RewindMark />}
            isLoading={busy || state.status === "starting"}
            onClick={() =>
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
      )}
      {!!(error || state.error) && (
        <ErrorNotice error={error || new Error(state.error)} />
      )}
    </VStack>
  );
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
        context.fillStyle = `rgba(230,230,230,${opacity})`;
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

/**
 * The persistent top strip while Rewind records on this Mac, as on iOS: the Rewind mark, elapsed
 * time and loudness history open the live notes; Stop is a separate control.
 */
export function DesktopRewindStrip() {
  const bridge = window.impoDesktop;
  const navigate = useNavigate();
  const [state, setState] = useDesktopRewind(500);
  const [levels, setLevels] = useState<number[]>([]);
  const [, tick] = useState(0);
  const [error, setError] = useState<unknown>();
  const recording =
    !!state?.available &&
    (state.status === "recording" || state.status === "ending");
  useEffect(() => {
    if (!recording) return setLevels([]);
    setLevels((previous) => [...previous.slice(-31), state!.level]);
  }, [recording, state]);
  useEffect(() => {
    if (!recording) return;
    const timer = setInterval(() => tick((n) => n + 1), 1000);
    return () => clearInterval(timer);
  }, [recording]);
  if (!bridge || !state || !recording) return null;
  const level = state.level;
  return (
    <div className="rewind-strip">
      <HStack className="rewind-banner" gap={2} vAlign="center">
        <button
          type="button"
          className="rewind-banner-open"
          aria-label="Open live Rewind notes"
          disabled={!state.sessionId}
          onClick={() =>
            state.sessionId && navigate(`/rewind?note=${state.sessionId}`)
          }
        >
          <RewindMark size={28} />
          <span className="rewind-banner-copy">
            <span className="rewind-title">Rewind</span>
            <span className="rewind-clock">
              {state.status === "ending"
                ? state.activity
                : elapsed(state.startedAt)}
            </span>
          </span>
          <PixelWave levels={levels} speaking={level > 0.05} />
        </button>
        <span className="rewind-banner-stop">
          <Button
            label="Stop Rewind"
            icon={<Square />}
            isIconOnly
            variant="secondary"
            isDisabled={state.status === "ending"}
            onClick={async () => {
              setError(undefined);
              try {
                setState(await bridge.rewindStop());
              } catch (failure) {
                setError(failure);
              }
            }}
          />
        </span>
      </HStack>
      {!!error && <ErrorNotice error={error} />}
    </div>
  );
}
