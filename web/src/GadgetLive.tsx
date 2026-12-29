import { t as tr } from "./i18n/runtime";
import { useEffect, useReducer, useRef, useState } from "react";
import { Mic, MicOff, Phone } from "lucide-react";
import { Banner } from "@astryxdesign/core/Banner";
import { TopBar, VStack, HStack, Button, ErrorNotice, TextInput } from "./ui";
import { useSession } from "./session";
import type { CallTicket, Gadget, GadgetLiveTicket } from "./api/types";
import { LiveAudio } from "./live-audio";
import { LiveSocket, endedLabel, initialLiveState, liveReducer, runningTools } from "./live-session";
import { classifyVoiceError, type VoiceInputError } from "./voice-input";
import { useDebugMode } from "./debug-mode";

const LIVE_TEXT_LIMIT = 2000;

const phaseLabels = { get connecting() { return tr("chat.connecting"); }, get listening() { return tr("gadgetLive.listening"); }, get thinking() { return tr("gadgetLive.thinking"); }, get speaking() { return tr("gadgetLive.speaking"); }, get ended() { return tr("gadgetLive.ended"); } } as const;

export default function GadgetLive({ gadget, onDone, backToChat = false }: { gadget: Gadget; onDone: () => void; backToChat?: boolean }) {
  return (
    <LiveView
      title={tr("gadgetLive.nameLive", { name: gadget.name })}
      name={gadget.name}
      ticketPath={`/gadgets/pairings/${gadget.pairingId}/live`}
      gadget
      doneLabel={backToChat ? tr("call.backChat") : tr("gadgetLive.backGadget")}
      onDone={onDone}
    />
  );
}

/**
 * The Live screen for a gadget or a Call (contracts/client-protocol.md, Call): the same
 * socket, audio and transcript; a Call has no gadget lane or readings.
 */
export function LiveView({ title, name, ticketPath, taskId, gadget = false, doneLabel, onDone }: {
  title: string;
  /** Who the person is talking to: the gadget, or the agent on a Call. */
  name: string;
  ticketPath: string;
  taskId?: string;
  gadget?: boolean;
  doneLabel: string;
  onDone: () => void;
}) {
  const { api } = useSession();
  const debug = useDebugMode();
  const [state, dispatch] = useReducer(liveReducer, initialLiveState);
  const [error, setError] = useState<unknown>();
  const [micError, setMicError] = useState<VoiceInputError>();
  const [muted, setMuted] = useState(false);
  const [draft, setDraft] = useState("");
  const audio = useRef<LiveAudio | null>(null);
  const socket = useRef<LiveSocket | null>(null);
  const orb = useRef<HTMLSpanElement>(null);
  const acting = runningTools(state, "gadget");
  const working = runningTools(state, "agent").at(-1);
  const workingTask = typeof working?.args?.task === "string" ? working.args.task : undefined;
  const agentPhase = workingTask ? tr("gadgetLive.workingValue", { value: workingTask })
    : working ? tr("gadgetLive.thinking") : tr("gadgetLive.idle");

  useEffect(() => {
    let cancelled = false;
    const live = new LiveAudio((frame) => socket.current?.audio(frame), (cause) => {
      if (!cancelled) setMicError(cause === undefined ? undefined : classifyVoiceError(cause));
    });
    const link = new LiveSocket({
      ticket: (signal) => api.mutate<GadgetLiveTicket | CallTicket>(ticketPath, taskId ? { taskId } : {}, "POST", signal),
      onMessage: (message) => {
        if (cancelled) return;
        if (message.type === "live" && message.on === false) live.hangUp();
        dispatch(message);
      },
      onAudio: (data) => live.play(data),
      onInterrupted: () => live.interrupt(),
      onRefused: (cause) => { if (!cancelled) setError(cause); },
    });
    audio.current = live;
    socket.current = link;
    (async () => {
      if (!await link.start() || cancelled) return;
      try {
        await live.start();
      } catch (cause) {
        if (!cancelled) setMicError(classifyVoiceError(cause));
      }
    })();
    return () => { cancelled = true; link.close(); live.stop(); };
  }, [api, ticketPath, taskId]);

  // The orb breathes with whichever voice is active, without re-rendering the page.
  useEffect(() => {
    let frame = 0;
    const draw = () => {
      frame = requestAnimationFrame(draw);
      const el = orb.current;
      const live = audio.current;
      if (!el || !live) return;
      const speaking = live.speaking;
      const level = speaking ? live.voiceLevel() : live.micLevel;
      el.style.transform = `scale(${1 + Math.min(0.25, level * 0.6)})`;
      el.dataset.phase = state.phase === "ended" ? "ended" : speaking ? "speaking" : acting.length ? "acting" : state.phase;
    };
    draw();
    return () => cancelAnimationFrame(frame);
  }, [state.phase, acting.length]);

  useEffect(() => { if (audio.current) audio.current.muted = muted; }, [muted]);

  const retryMicrophone = async () => {
    setMicError(undefined);
    try { await audio.current?.listen(); } catch (cause) { setMicError(classifyVoiceError(cause)); }
  };
  const end = () => {
    audio.current?.stop();
    socket.current?.exit();
  };
  const tooLong = draft.trim().length > LIVE_TEXT_LIMIT;
  const sendDraft = () => {
    const text = draft.trim();
    if (!text || tooLong || state.phase === "ended") return;
    if (socket.current?.text(text)) setDraft("");
  };
  const muteLabel = muted ? tr("gadgetLive.unmute") : tr("gadgetLive.mute");
  const readings = Object.entries(state.readings).map(([name, value]) => `${name} ${typeof value === "object" ? JSON.stringify(value) : String(value)}`);
  const phase = state.phase === "ended" ? endedLabel(state.endedReason, !gadget) : state.reconnecting ? tr("chat.reconnecting") : micError ? tr("gadgetLive.microphoneNeeded") : state.mic === "taken" ? tr("liveSession.microphoneTaken") : audio.current?.speaking ? phaseLabels.speaking : acting.length ? tr("gadgetLive.usingValue", { value: acting[0].name }) : muted && state.phase === "listening" ? tr("gadgetLive.muted") : phaseLabels[state.phase];

  return (
    <VStack className="chat-page" gap={0}>
      <TopBar
        title={title}
        onBack={onDone}
        trailing={state.phase === "ended" || !gadget ? undefined : <Button label={tr("gadgetLive.end")} variant="ghost" onClick={end} />}
      />
      <VStack className="page live-page" gap={5}>
        <VStack className="live-stage" gap={3} hAlign="center">
          <span ref={orb} className="live-orb" data-phase="connecting" aria-hidden="true" />
          <small className="muted" aria-live="polite">{phase}</small>
          <p className="live-caption">{state.said || state.heard || " "}</p>
        </VStack>
        {micError && state.phase !== "ended" && <MicrophoneNotice error={micError} listener={gadget ? tr("common.theGadget") : name} onRetry={retryMicrophone} />}
        {gadget && <HStack gap={3} wrap="wrap" className="live-lanes">
          {gadget && (
            <VStack className="live-lane gadget" gap={1}>
              <small>{tr("gadgetLive.gadget")}</small>
              <span>{readings.length ? readings.join(" · ") : state.name || name}</span>
              {acting.length > 0 && <span className="muted">{tr("computerPermissionGuide.running")} {acting.map((t) => t.name).join(", ")}</span>}
            </VStack>
          )}
          <VStack className="live-lane agent" gap={1}>
            <small>{tr("settings.agent")}</small>
            <span>{agentPhase}</span>
            {working?.text && <span className="muted excerpt">{working.text}</span>}
          </VStack>
        </HStack>}
        {gadget && state.phase !== "ended" && <form className="live-composer" onSubmit={(event) => { event.preventDefault(); sendDraft(); }}>
          {tooLong && <p role="alert" data-testid="gadget.live.tooLong">{tr("gadgetLive.textTooLong", { limit: LIVE_TEXT_LIMIT })}</p>}
          <HStack gap={2} vAlign="end">
            <TextInput label={tr("gadgetLive.typeToGadget")} isLabelHidden placeholder={tr("gadgetLive.typeToGadget")}
              value={draft} onChange={setDraft} isDisabled={state.phase === "connecting"} width="100%" data-testid="gadget.live.text" />
            {!micError && <Button label={muteLabel} isIconOnly icon={muted ? <MicOff /> : <Mic />} variant={muted ? "primary" : "secondary"}
              aria-pressed={muted} isDisabled={state.phase === "connecting"} onClick={() => setMuted((value) => !value)} data-testid="gadget.live.mute" />}
          </HStack>
        </form>}
        {!gadget && working && <VStack className="live-working" gap={1} data-testid="call.working">
          <span className="eyebrow">{tr("gadgetLive.workingOnIt")}</span>
          {workingTask && <span>{workingTask}</span>}
          {working.text && <span className="muted excerpt">{working.text}</span>}
        </VStack>}
        {!!error && <ErrorNotice error={error} />}
        {state.phase === "ended" && <Button label={doneLabel} variant="primary" onClick={onDone} />}
        <ol className="live-feed" aria-label={gadget ? tr("gadgetLive.liveTranscript") : tr("gadgetLive.callTranscript")}>
          {/* Keyed by position from the start: a new line at the top keeps every other row. */}
          {[...state.transcript].reverse().map((entry, index) => (
            <li key={`${entry.at}-${state.transcript.length - 1 - index}`} className={entry.who}>
              <small>{{ you: tr("settings.you"), live: gadget ? tr("composerAttachments.live") : name, gadget: tr("gadgetLive.gadget"), agent: gadget ? tr("settings.agent") : tr("gadgetLive.result") }[entry.who]}</small>
              <span>{entry.text}</span>
            </li>
          ))}
        </ol>
        {(gadget || debug) && state.tools.length > 0 && (
          <VStack gap={1} className="live-tools">
            <small className="muted">{tr("gadgetLive.actions")}</small>
            {[...state.tools].reverse().slice(0, 8).map((tool) => (
              <span key={tool.id} className={`live-tool ${tool.lane} ${tool.state}`}>
                {tool.state === "running" ? "⏳" : tool.state === "done" ? "✓" : "✕"} {tool.lane === "agent" ? tr("settings.agent") : tool.name}
                {tool.args && tool.lane === "gadget" ? ` ${JSON.stringify(tool.args)}` : ""}
                {debug && tool.ms != null ? ` · ${tool.ms < 1000 ? tr("gadgetLive.msDuration", { ms: tool.ms }) : tr("gadgetLive.secDuration", { seconds: tool.ms / 1000 })}` : ""}
              </span>
            ))}
          </VStack>
        )}
        {debug && state.latencyMs != null && <small className="muted">{tr("gadgetLive.latency", { ms: state.latencyMs })}</small>}
      </VStack>
      {!gadget && state.phase !== "ended" && <HStack className="call-controls" hAlign="center" gap={8}>
        <VStack gap={2} hAlign="center">
          <Button label={muteLabel} isIconOnly icon={muted ? <MicOff /> : <Mic />} className={muted ? "call-control muted" : "call-control"}
            aria-pressed={muted} isDisabled={state.phase === "connecting" || !!micError} onClick={() => setMuted((value) => !value)} data-testid="call.mute" />
          <small>{muteLabel}</small>
        </VStack>
        <VStack gap={2} hAlign="center">
          <Button label={tr("gadgetLive.endCall")} isIconOnly icon={<Phone />} className="call-control end" onClick={end} data-testid="call.end" />
          <small>{tr("gadgetLive.endCall")}</small>
        </VStack>
      </HStack>}
    </VStack>
  );
}

/** Live is voice only, so a missing microphone is the one thing to fix before talking. */
function MicrophoneNotice({ error, listener, onRetry }: { error: VoiceInputError; listener: string; onRetry: () => void }) {
  const bridge = window.impoDesktop;
  const [opening, setOpening] = useState(false);
  const [settingsFailed, setSettingsFailed] = useState(false);
  const description = (() => {
    switch (error.kind) {
      case "denied":
        return bridge
          ? tr("gadgetLive.systemSettingsPrivacySecurityMicrophone", { listener })
          : tr("gadgetLive.allowMicrophoneThisSiteYour", { listener });
      case "no-device":
        return tr("gadgetLive.connectOrSelectMicrophoneYour", { listener });
      case "busy":
        return tr("voiceInput.checkThatYourMicrophoneConnected");
      case "unsupported":
        return bridge ? tr("gadgetLive.updateImpoDesktopTalkListener", { listener }) : tr("gadgetLive.useCurrentBrowserOverHttps", { listener });
      default:
        return tr("gadgetLive.microphoneStoppedTryAgainKeep");
    }
  })();
  return (
    <Banner status="warning" title={error.message} description={settingsFailed ? tr("gadgetLive.descriptionSystemSettingsCouldNot", { description }) : description} collapsible={false}>
      <HStack gap={2} wrap="wrap">
        {error.kind === "denied" && !!bridge?.openMicrophoneSettings && (
          <Button
            label={tr("voiceInput.openSettings")}
            variant="secondary"
            isLoading={opening}
            onClick={() => {
              if (opening) return;
              setOpening(true);
              setSettingsFailed(false);
              void bridge.openMicrophoneSettings!().catch(() => setSettingsFailed(true)).finally(() => setOpening(false));
            }}
          />
        )}
        {error.kind !== "unsupported" && <Button label={tr("voiceInput.tryMicrophoneAgain")} variant="secondary" isDisabled={opening} onClick={onRetry} />}
      </HStack>
    </Banner>
  );
}
