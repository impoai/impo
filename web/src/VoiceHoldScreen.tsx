import { useEffect, useLayoutEffect, useRef, useState, useSyncExternalStore, type CSSProperties, type RefObject } from "react";
import { AudioLines, CaseSensitive, Mic, X } from "lucide-react";
import { Spinner } from "@astryxdesign/core/Spinner";
import { Theme } from "@astryxdesign/core/theme";
import { t } from "./i18n/runtime";
import { useAppearance } from "./appearance";
import { zoneHint, type HoldZone } from "./composer-hold";
import { impoComposerTheme } from "./generated/impo-composer";
import { MessageComposerInput } from "./MessageComposer";
import { Button, HStack, VStack } from "./ui";
import { CANCEL_WAVE_BARS, loudness, WAVE_BARS, waveHeights, type HoldView, type VoiceHold } from "./voice-hold";

const SEND_INSET = 18;
const SEND_WIDE = 640;
const SEND_HIGHEST = 120;

export function sendPlace(composer: Pick<DOMRect, "left" | "right" | "bottom" | "width">, screen: { width: number; height: number }): CSSProperties | undefined {
  if (!composer.width) return undefined;
  const left = Math.max(0, composer.left);
  const right = Math.max(0, screen.width - composer.right);
  const gap = screen.height - composer.bottom;
  const wide = screen.width >= SEND_WIDE;
  return {
    "--voice-send-from-left": `${left}px`, "--voice-send-from-right": `${right}px`,
    "--voice-send-left": `${wide ? left : SEND_INSET}px`, "--voice-send-right": `${wide ? right : SEND_INSET}px`,
    ...(gap >= 0 && gap <= SEND_HIGHEST ? { "--voice-send-bottom": `${gap}px` } : {}),
  } as CSSProperties;
}

export function VoiceHoldScreen({ hold, from }: { hold: VoiceHold; from: RefObject<HTMLElement | null> }) {
  const view = useSyncExternalStore(hold.subscribe, hold.get);
  if (view.stage === "idle") return null;
  return view.stage === "editing" ? <WordsEditor view={view} hold={hold} /> : <HoldLayer view={view} hold={hold} from={from} />;
}

function HoldLayer({ view, hold, from }: { view: HoldView; hold: VoiceHold; from: RefObject<HTMLElement | null> }) {
  const layer = useRef<HTMLDivElement>(null);
  const [place, setPlace] = useState<CSSProperties>();
  const [said, setSaid] = useState("");
  const { stage, zone, inserts, secondsLeft } = view;
  const holding = stage === "holding";
  const announcement = stage === "tooShort" ? t("composerHold.tooShort")
    : stage === "empty" ? t("voiceMessage.noWords")
    : stage === "finishing" ? t("chat.transcribing")
    : zone !== "send" ? zoneHint(zone, inserts)
    : secondsLeft !== undefined ? t("composerHold.endsIn", { seconds: 10 })
    : inserts ? zoneHint(zone, inserts) : t("composerHold.instructions");
  useLayoutEffect(() => {
    const composer = from.current?.getBoundingClientRect();
    if (composer) setPlace(sendPlace(composer, { width: window.innerWidth, height: window.innerHeight }));
    layer.current?.showPopover?.();
  }, []);
  useEffect(() => setSaid(announcement), [announcement]);
  useEffect(() => {
    if (stage !== "finishing") return;
    const key = (event: KeyboardEvent) => {
      if (event.key !== "Escape") return;
      event.preventDefault();
      hold.discard();
    };
    window.addEventListener("keydown", key);
    return () => window.removeEventListener("keydown", key);
  }, [stage, hold]);
  return (
    <div ref={layer} popover="manual" className="voice-hold" data-stage={stage} data-zone={zone}
      style={view.center === undefined ? undefined : { "--voice-hold-center": `${view.center}px` } as CSSProperties}>
      <span className="visually-hidden" role="status">{said}</span>
      {stage === "tooShort" || stage === "empty" ? (
        <VStack className="voice-hold-short" gap={2} hAlign="center" aria-hidden="true">
          <Mic /><span>{announcement}</span>
        </VStack>
      ) : <>
        <i className="voice-hold-glow" aria-hidden="true" style={{ "--voice-level": holding ? loudness(view.levels.at(-1) ?? 0) : 0 } as CSSProperties} />
        <HoldBubble view={view} />
        {holding ? <div aria-hidden="true">
          <div className="voice-hold-zones">
            <ZoneCircle zone="cancel" active={zone === "cancel"} label={zone === "cancel" ? zoneHint("cancel", inserts) : t("settings.cancel")} />
            <ZoneCircle zone="text" active={zone === "text"} label={t("composerHold.textMark")} />
          </div>
          <div className="voice-hold-send" data-placed={!!place || undefined} style={place}>
            <span>{zone === "send" ? zoneHint("send", inserts) : ""}</span>
            <i><AudioLines /></i>
          </div>
        </div> : <Button className="voice-hold-stop" label={t("settings.cancel")} variant="secondary" onClick={() => hold.discard()} />}
      </>}
    </div>
  );
}

function ZoneCircle({ zone, active, label }: { zone: Exclude<HoldZone, "send">; active: boolean; label: string }) {
  return (
    <div className="voice-hold-zone" data-zone={zone} data-active={active || undefined}>
      <span>{label}</span>
      <i>{zone === "cancel" ? <X /> : <CaseSensitive />}</i>
    </div>
  );
}

function HoldBubble({ view }: { view: HoldView }) {
  const cancelling = view.zone === "cancel" && view.stage === "holding";
  const words = !cancelling && (view.zone === "text" || !view.voice) ? view.heard : "";
  return (
    <div className="voice-hold-bubble" data-cancelling={cancelling || undefined} aria-hidden="true">
      {words && <p>{words}</p>}
      {view.stage === "finishing" ? <Spinner size="sm" />
        : view.secondsLeft !== undefined ? <strong>{t("composerHold.endsIn", { seconds: view.secondsLeft })}</strong>
        : view.waiting ? <span>{t("chat.waitingMicrophone")}</span>
        : <SoundWave levels={view.levels} bars={cancelling ? CANCEL_WAVE_BARS : WAVE_BARS} />}
    </div>
  );
}

function SoundWave({ levels, bars }: { levels: readonly number[]; bars: number }) {
  return (
    <span className="voice-hold-wave">
      {waveHeights(levels, bars).map((height, index) =>
        <i key={index} style={{ height: `${height}px`, "--voice-across": `${Math.round((100 * index) / (bars - 1))}%` } as CSSProperties} />)}
    </span>
  );
}

function WordsEditor({ view, hold }: { view: HoldView; hold: VoiceHold }) {
  const dialog = useRef<HTMLDialogElement>(null);
  const field = useRef<HTMLTextAreaElement>(null);
  const { settled } = view;
  const { appearance } = useAppearance();
  useLayoutEffect(() => {
    const element = dialog.current;
    if (!element) return;
    element.showModal?.();
    element.focus({ preventScroll: true });
    return () => element.close?.();
  }, []);
  useEffect(() => {
    if (!settled || !matchMedia("(hover: hover) and (pointer: fine)").matches) return;
    field.current?.focus({ preventScroll: true });
    field.current?.setSelectionRange(field.current.value.length, field.current.value.length);
  }, [settled]);
  return (
    <dialog ref={dialog} className="voice-words" tabIndex={-1} aria-label={t("composerHold.toText")}
      onCancel={(event) => { event.preventDefault(); hold.discard(); }}>
      <VStack className="voice-words-content" gap={5}>
        <div className="voice-hold-bubble voice-words-bubble" aria-busy={!settled || undefined}>
          {settled ? (
            <Theme theme={impoComposerTheme} mode={appearance}>
              <MessageComposerInput handleRef={field} value={view.words} placeholder={t("voiceMessage.noWords")}
                onChange={(words) => hold.edit(words)} isDisabled={false} isReadOnly={false} onFiles={() => {}}
                onKeyDown={(event) => {
                  if (event.key !== "Enter" || event.shiftKey || event.nativeEvent.isComposing || event.nativeEvent.keyCode === 229) return;
                  event.preventDefault();
                  hold.sendWords();
                }} />
            </Theme>
          ) : <>
            {view.heard && <p>{view.heard}</p>}
            <Spinner size="sm" aria-label={t("chat.transcribing")} />
          </>}
        </div>
        <HStack gap={3} hAlign="center" wrap="wrap">
          <Button label={t("settings.cancel")} variant="secondary" onClick={() => hold.discard()} />
          {view.voice && <Button label={t("composerHold.sendOriginal")} icon={<AudioLines />} variant="secondary" onClick={() => hold.sendOriginal()} />}
          <Button label={view.inserts ? t("voiceInput.insert") : t("groupInvite.send")} variant="primary"
            isDisabled={!settled || !view.words.trim()} onClick={() => hold.sendWords()} />
        </HStack>
      </VStack>
    </dialog>
  );
}
