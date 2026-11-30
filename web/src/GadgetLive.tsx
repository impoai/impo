import { useEffect, useReducer, useRef, useState } from "react";
import { Mic, MicOff } from "lucide-react";
import { Banner } from "@astryxdesign/core/Banner";
import { TopBar, VStack, HStack, Button, ErrorNotice } from "./ui";
import { useSession } from "./session";
import type { Gadget, GadgetLiveTicket } from "./api/types";
import { LiveAudio } from "./live-audio";
import { LiveSocket, endedLabel, initialLiveState, liveReducer, runningTools } from "./live-session";
import { classifyVoiceError, type VoiceInputError } from "./voice-input";

const phaseLabels = { connecting: "Connecting…", listening: "Listening", thinking: "Thinking", speaking: "Speaking", ended: "Ended" } as const;

/**
 * Live Mode on one gadget: the person talks, the gadget reports, the live voice
 * answers through the gadget's commands or hands bigger things to the agent.
 * The app is the microphone and the speaker; the session itself runs on the
 * gadget gateway (contracts/client-protocol.md, "Gadget Live"). Voice only:
 * without a microphone the page explains how to allow one, it never asks for typing.
 */
export default function GadgetLive({ gadget, onDone }: { gadget: Gadget; onDone: () => void }) {
  return (
    <LiveView
      title={`${gadget.name} · Live`}
      name={gadget.name}
      ticketPath={`/gadgets/pairings/${gadget.pairingId}/live`}
      gadget
      doneLabel="Back to gadget"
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
  const [state, dispatch] = useReducer(liveReducer, initialLiveState);
  const [error, setError] = useState<unknown>();
  const [micError, setMicError] = useState<VoiceInputError>();
  const [muted, setMuted] = useState(false);
  const audio = useRef<LiveAudio | null>(null);
  const socket = useRef<LiveSocket | null>(null);
  const orb = useRef<HTMLSpanElement>(null);
  const acting = runningTools(state, "gadget");
  const working = runningTools(state, "agent");

  useEffect(() => {
    let cancelled = false;
    const live = new LiveAudio((frame) => socket.current?.audio(frame));
    const link = new LiveSocket({
      onMessage: dispatch,
      onAudio: (data) => live.play(data),
      onInterrupted: () => live.interrupt(),
      onClose: (code, reason) => { if (code !== 1000) dispatch({ type: "live", on: false, reason: reason || "connection_lost" }); },
    });
    audio.current = live;
    socket.current = link;
    (async () => {
      try {
        const ticket = await api.mutate<Pick<GadgetLiveTicket, "url" | "ticket">>(ticketPath, taskId ? { taskId } : {});
        if (cancelled) return;
        link.open(`${ticket.url}?ticket=${encodeURIComponent(ticket.ticket)}`);
      } catch (cause) {
        if (!cancelled) { setError(cause); dispatch({ type: "live", on: false, reason: "unavailable" }); }
        return;
      }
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
  const end = () => { socket.current?.exit(); };
  const readings = Object.entries(state.readings).map(([name, value]) => `${name} ${typeof value === "object" ? JSON.stringify(value) : String(value)}`);
  const phase = state.phase === "ended" ? endedLabel(state.endedReason, !gadget) : micError ? "Microphone needed" : audio.current?.speaking ? phaseLabels.speaking : acting.length ? `Using ${acting[0].name}` : muted && state.phase === "listening" ? "Muted" : phaseLabels[state.phase];

  return (
    <VStack className="chat-page" gap={0}>
      <TopBar
        title={title}
        onBack={onDone}
        trailing={state.phase === "ended" ? undefined : <Button label="End" variant="ghost" onClick={end} />}
      />
      <VStack className="page live-page" gap={5}>
        <VStack className="live-stage" gap={3} hAlign="center">
          <span ref={orb} className="live-orb" data-phase="connecting" aria-hidden="true" />
          <small className="muted" aria-live="polite">{phase}</small>
          <p className="live-caption">{state.said || state.heard || " "}</p>
          {state.phase !== "ended" && !micError && (
            <Button label={muted ? "Unmute" : "Mute"} icon={muted ? <MicOff /> : <Mic />} variant="secondary" isDisabled={state.phase === "connecting"} onClick={() => setMuted((value) => !value)} />
          )}
        </VStack>
        {micError && state.phase !== "ended" && <MicrophoneNotice error={micError} listener={gadget ? "the gadget" : name} onRetry={retryMicrophone} />}
        <HStack gap={3} wrap="wrap" className="live-lanes">
          {gadget && (
            <VStack className="live-lane gadget" gap={1}>
              <small>Gadget</small>
              <span>{readings.length ? readings.join(" · ") : state.name || name}</span>
              {acting.length > 0 && <span className="muted">Running {acting.map((t) => t.name).join(", ")}</span>}
            </VStack>
          )}
          <VStack className="live-lane agent" gap={1}>
            <small>Agent</small>
            <span>{working.length ? `Working: ${String(working[working.length - 1].args?.task ?? "")}` : "Idle"}</span>
            {working.length > 0 && working[working.length - 1].text && <span className="muted excerpt">{working[working.length - 1].text}</span>}
          </VStack>
        </HStack>
        {!!error && <ErrorNotice error={error} />}
        {state.phase === "ended" && <Button label={doneLabel} variant="primary" onClick={onDone} />}
        <ol className="live-feed" aria-label={gadget ? "Live transcript" : "Call transcript"}>
          {/* Keyed by position from the start: a new line at the top keeps every other row. */}
          {[...state.transcript].reverse().map((entry, index) => (
            <li key={`${entry.at}-${state.transcript.length - 1 - index}`} className={entry.who}>
              <small>{{ you: "You", live: gadget ? "Live" : name, gadget: "Gadget", agent: gadget ? "Agent" : "Result" }[entry.who]}</small>
              <span>{entry.text}</span>
            </li>
          ))}
        </ol>
        {state.tools.length > 0 && (
          <VStack gap={1} className="live-tools">
            <small className="muted">Actions</small>
            {[...state.tools].reverse().slice(0, 8).map((tool) => (
              <span key={tool.id} className={`live-tool ${tool.lane} ${tool.state}`}>
                {tool.state === "running" ? "⏳" : tool.state === "done" ? "✓" : "✕"} {tool.lane === "agent" ? "Agent" : tool.name}
                {tool.args && tool.lane === "gadget" ? ` ${JSON.stringify(tool.args)}` : ""}
                {tool.ms ? ` · ${tool.ms < 1000 ? `${tool.ms} ms` : `${(tool.ms / 1000).toFixed(1)} s`}` : ""}
              </span>
            ))}
          </VStack>
        )}
        {state.latencyMs != null && <small className="muted">Voice latency after you stop talking: {state.latencyMs} ms</small>}
      </VStack>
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
          ? `In System Settings → Privacy & Security → Microphone, allow Impo. If macOS asks, quit and reopen Impo. You can still hear ${listener}.`
          : `Allow the microphone for this site in your browser’s site-permission controls, and check that your system lets this browser use it. You can still hear ${listener}.`;
      case "no-device":
        return `Connect or select a microphone in your system’s sound settings, then try again. You can still hear ${listener}.`;
      case "busy":
        return "Check that your microphone is connected. If another app is using it, stop that recording, then try again.";
      case "unsupported":
        return bridge ? `Update Impo Desktop to talk to ${listener}.` : `Use a current browser over HTTPS to talk to ${listener}.`;
      default:
        return "The microphone stopped. Try again to keep talking.";
    }
  })();
  return (
    <Banner status="warning" title={error.message} description={settingsFailed ? `${description} System Settings could not be opened: open Privacy & Security → Microphone yourself.` : description} collapsible={false}>
      <HStack gap={2} wrap="wrap">
        {error.kind === "denied" && !!bridge?.openMicrophoneSettings && (
          <Button
            label="Open Settings"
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
        {error.kind !== "unsupported" && <Button label="Try microphone again" variant="secondary" isDisabled={opening} onClick={onRetry} />}
      </HStack>
    </Banner>
  );
}
