import { t, interfaceLanguage } from "./i18n/runtime";
import { useEffect, useState, useSyncExternalStore } from "react";
import { useQueryClient } from "@tanstack/react-query";
import { FastForward, LocateFixed, Pause, Play, Rewind } from "lucide-react";
import { Slider } from "@astryxdesign/core/Slider";
import { Button, HStack, VStack } from "./ui";
import { useSession } from "./session";
import type { ImpoClient } from "./api/client";
import { playbackOffset } from "./rewind-audio";
import {
  RewindPlayer,
  playbackRates,
  type PlaybackRate,
  type RewindPlayerState,
} from "./rewind-player";

const SKIP = 15_000;
const idle = () => () => undefined;

export function useRewindPlayer(
  sessionId: string | undefined,
  available: boolean,
): RewindPlayer | undefined {
  const { api } = useSession();
  const [held, setHeld] = useState<{ api: ImpoClient; player: RewindPlayer }>();
  const wanted = available ? sessionId : undefined;
  if (held ? held.api !== api || held.player.sessionId !== wanted : !!wanted)
    setHeld(wanted ? { api, player: new RewindPlayer(api, wanted) } : undefined);
  return held?.player;
}

export function useRewindPlayerValue<T>(
  player: RewindPlayer | undefined,
  select: (state: RewindPlayerState) => T,
  fallback: T,
): T {
  return useSyncExternalStore(player?.subscribe ?? idle, () =>
    player ? select(player.get()) : fallback,
  );
}

export function scrollParent(element: Element | null): HTMLElement | null {
  let node = element?.parentElement ?? null;
  while (node && !/(auto|scroll)/.test(getComputedStyle(node).overflowY))
    node = node.parentElement;
  return node;
}

export function revealParagraph(element: HTMLElement) {
  const scroller = scrollParent(element);
  if (!scroller) return;
  const still = window.matchMedia("(prefers-reduced-motion: reduce)").matches;
  const settle = (passes: number) => {
    if (!element.isConnected) return;
    const view = scroller.getBoundingClientRect();
    const box = element.getBoundingClientRect();
    const top = view.top + Math.max(80, view.height * 0.12);
    const bottom = view.bottom - view.height * 0.4;
    if (box.top >= top && box.top <= bottom) return;
    const far = Math.abs(box.top - view.top) > view.height * 1.5;
    scroller.scrollTo({
      top: Math.max(0, scroller.scrollTop + box.top - view.top - view.height * 0.25),
      behavior: far || still ? "instant" : "smooth",
    });
    if (far && passes > 0) requestAnimationFrame(() => settle(passes - 1));
  };
  settle(3);
}

const clocks = new Map<string, Intl.DateTimeFormat>();
function clock(timeZone: string | undefined) {
  const key = `${interfaceLanguage()}:${timeZone ?? ""}`;
  let format = clocks.get(key);
  if (!format) {
    const options = { hour: "numeric", minute: "2-digit", second: "2-digit" } as const;
    try {
      format = new Intl.DateTimeFormat(interfaceLanguage(), timeZone ? { ...options, timeZone } : options);
    } catch {
      format = new Intl.DateTimeFormat(interfaceLanguage(), options);
    }
    clocks.set(key, format);
  }
  return format;
}

const rateLabel = (rate: PlaybackRate) => `${rate}×`;

function Scrubber({
  player,
  timeZone,
  isDisabled,
}: {
  player: RewindPlayer;
  timeZone?: string;
  isDisabled: boolean;
}) {
  const position = useRewindPlayerValue(player, (state) => Math.floor(state.position / 1000), 0);
  const total = useRewindPlayerValue(
    player,
    (state) => Math.max(1, Math.ceil(state.total / 1000)),
    1,
  );
  const [scrub, setScrub] = useState<number>();
  return (
    <Slider
      label={t("rewindPlayer.positionAudio")}
      isLabelHidden
      min={0}
      max={total}
      step={1}
      value={Math.min(scrub ?? position, total)}
      formatValue={(value) => {
        const time = player.timeAt(value * 1000);
        return time === undefined
          ? playbackOffset(value * 1000)
          : clock(timeZone).format(time);
      }}
      isDisabled={isDisabled}
      width="100%"
      onChange={(value: number) => setScrub(value)}
      onChangeEnd={(value: number) => {
        setScrub(undefined);
        player.seek(value * 1000);
      }}
    />
  );
}

function Clock({ player, timeZone }: { player: RewindPlayer; timeZone?: string }) {
  const phase = useRewindPlayerValue(player, (state) => state.phase, "loading");
  const waiting = useRewindPlayerValue(player, (state) => state.waiting, false);
  const second = useRewindPlayerValue(
    player,
    (state) => (state.time === undefined ? undefined : Math.floor(state.time / 1000)),
    undefined,
  );
  const position = useRewindPlayerValue(player, (state) => Math.floor(state.position / 1000), 0);
  const total = useRewindPlayerValue(player, (state) => state.total, 0);
  return (
    <VStack gap={0} className="rewind-player-side rewind-player-clock">
      <span aria-label={t("rewindPlayer.timeThisMoment")}>
        {second === undefined ? "–" : clock(timeZone).format(second * 1000)}
      </span>
      <small role="status">
        {phase === "loading"
          ? t("rewindPlayer.loadingAudio")
          : waiting
            ? t("settings.loading")
            : `${playbackOffset(position * 1000)} / ${playbackOffset(total)}`}
      </small>
    </VStack>
  );
}

function Transport({ player, isDisabled }: { player: RewindPlayer; isDisabled: boolean }) {
  const playing = useRewindPlayerValue(player, (state) => state.playing, false);
  return (
    <HStack gap={1} vAlign="center" role="group" aria-label={t("rewindPlayer.playback")}>
      <Button
        label={t("rewindPlayer.back15Seconds")}
        icon={<Rewind />}
        isIconOnly
        variant="ghost"
        isDisabled={isDisabled}
        onClick={() => player.skip(-SKIP)}
      />
      <Button
        label={playing ? t("rewindPlayer.pause") : t("rewindPlayer.play")}
        icon={playing ? <Pause /> : <Play />}
        isIconOnly
        variant="primary"
        isDisabled={isDisabled}
        onClick={() => player.toggle()}
      />
      <Button
        label={t("rewindPlayer.forward15Seconds")}
        icon={<FastForward />}
        isIconOnly
        variant="ghost"
        isDisabled={isDisabled}
        onClick={() => player.skip(SKIP)}
      />
    </HStack>
  );
}

function Options({ player }: { player: RewindPlayer }) {
  const rate = useRewindPlayerValue(player, (state) => state.rate, 1);
  const following = useRewindPlayerValue(player, (state) => state.following, true);
  const tracked = useRewindPlayerValue(player, (state) => state.paragraph !== undefined, false);
  const next = playbackRates[(playbackRates.indexOf(rate) + 1) % playbackRates.length]!;
  return (
    <HStack gap={1} vAlign="center" hAlign="end" className="rewind-player-side">
      {!following && tracked && (
        <Button
          label={t("rewindPlayer.followPlayback")}
          icon={<LocateFixed />}
          isIconOnly
          variant="ghost"
          onClick={() => player.follow(true)}
        />
      )}
      <Button
        label={t("rewindPlayer.playbackSpeedValue", { value: rateLabel(rate) })}
        tooltip={t("rewindPlayer.playbackSpeedChangeValue", { value: rateLabel(next) })}
        variant="ghost"
        className="rewind-player-rate"
        onClick={() => player.setRate(next)}
      >
        {rateLabel(rate)}
      </Button>
    </HStack>
  );
}

function Notice({ player }: { player: RewindPlayer }) {
  const notice = useRewindPlayerValue(player, (state) => state.notice, undefined);
  return notice ? (
    <p className="note-hint" role="status">
      {notice}
    </p>
  ) : null;
}

export function RewindPlayerDock({
  player,
  timeZone,
}: {
  player: RewindPlayer;
  timeZone?: string;
}) {
  const cache = useQueryClient();
  const phase = useRewindPlayerValue(player, (state) => state.phase, "loading");
  useEffect(() => {
    if (phase === "unavailable")
      void cache.invalidateQueries({ queryKey: ["echo-session", player.sessionId] });
  }, [cache, phase, player]);
  if (phase === "unavailable") return null;
  return (
    <VStack className="note-composer-dock rewind-player-dock">
      <VStack as="section" aria-label={t("rewindAudioChoice.rewindAudio")} className="rewind-player" gap={1}>
        {phase === "failed" ? (
          <HStack gap={3} vAlign="center" hAlign="between" wrap="wrap">
            <p className="status attention" role="alert">
              {t("rewindPlayer.couldnTLoadAudio")}
            </p>
            <Button label={t("app.tryAgain")} variant="secondary" size="sm" onClick={player.retry} />
          </HStack>
        ) : (
          <>
            <Scrubber player={player} timeZone={timeZone} isDisabled={phase !== "ready"} />
            <HStack gap={2} vAlign="center" hAlign="between">
              <Clock player={player} timeZone={timeZone} />
              <Transport player={player} isDisabled={phase !== "ready"} />
              <Options player={player} />
            </HStack>
          </>
        )}
        <Notice player={player} />
      </VStack>
    </VStack>
  );
}
