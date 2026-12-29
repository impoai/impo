// Live Mode on one gadget, as the app sees it: the state the screen renders,
// reduced from the gateway's socket messages (contracts/client-protocol.md,
// "Gadget Live"). The reducer is pure so it can be tested without a browser;
// LiveSocket wraps the WebSocket and feeds it.
import { t as tr } from "./i18n/runtime";

export type LivePhase = "connecting" | "listening" | "thinking" | "speaking" | "ended";

export interface LiveEntry {
  at: number;
  who: "you" | "live" | "gadget" | "agent";
  text: string;
}

export interface LiveTool {
  id: string;
  lane: "gadget" | "agent";
  name: string;
  args?: Record<string, unknown>;
  state: "running" | "done" | "failed" | "cancelled";
  text?: string;
  ms?: number;
}

export interface LiveState {
  phase: LivePhase;
  name: string;
  by: "app" | "gadget" | null;
  startedAt: number | null;
  maxMs: number;
  readings: Record<string, unknown>;
  transcript: LiveEntry[];
  tools: LiveTool[];
  heard: string;      // what the person is saying, so far this turn
  said: string;       // what the live voice is saying, so far this turn
  mic: "mine" | "taken" | "free";
  latencyMs: number | null;
  reconnecting: boolean;
  endedReason: string | null;
}

export const initialLiveState: LiveState = {
  phase: "connecting", name: "", by: null, startedAt: null, maxMs: 15 * 60_000, readings: {}, transcript: [], tools: [],
  heard: "", said: "", mic: "free", latencyMs: null, reconnecting: false, endedReason: null,
};

const TRANSCRIPT_KEEP = 100;

const push = (transcript: LiveEntry[], entry: LiveEntry) => [...transcript, entry].slice(-TRANSCRIPT_KEEP);

/** One gateway message folded into the state. Unknown messages change nothing. */
export function liveReducer(state: LiveState, message: Record<string, unknown>): LiveState {
  const now = Date.now();
  switch (message.type) {
    case "snapshot": {
      const live = (message.live ?? {}) as { by?: "app" | "gadget"; started_at?: number };
      return { ...state, phase: (message.phase === "starting" ? "connecting" : (message.phase as LivePhase)) || "connecting",
        name: typeof message.name === "string" ? message.name : state.name, by: live.by ?? null, startedAt: live.started_at ?? null,
        maxMs: typeof message.max_ms === "number" ? message.max_ms : state.maxMs,
        readings: (message.readings as Record<string, unknown>) ?? {}, transcript: (message.transcript as LiveEntry[]) ?? [],
        tools: (message.tools as LiveTool[]) ?? [], mic: message.mic ? "mine" : "free", heard: "", said: "", reconnecting: false };
    }
    case "phase":
      return state.phase === "ended" ? state : { ...state, phase: message.phase as LivePhase };
    case "heard":
      return { ...state, heard: state.heard + String(message.text ?? ""), said: "" };
    case "said": {
      const transcript = state.heard.trim() ? push(state.transcript, { at: now, who: "you", text: state.heard.trim() }) : state.transcript;
      return { ...state, transcript, heard: "", said: state.said + String(message.text ?? "") };
    }
    case "turn": {
      let transcript = state.transcript;
      if (state.heard.trim()) transcript = push(transcript, { at: now, who: "you", text: state.heard.trim() });
      if (state.said.trim()) transcript = push(transcript, { at: now, who: "live", text: state.said.trim() });
      return { ...state, transcript, heard: "", said: "", phase: state.phase === "ended" ? "ended" : "listening" };
    }
    case "interrupted":
      return { ...state, transcript: state.said.trim() ? push(state.transcript, { at: now, who: "live", text: `${state.said.trim()} …` }) : state.transcript, said: "", phase: state.phase === "ended" ? "ended" : "listening" };
    case "typed":
      return { ...state, transcript: push(state.transcript, { at: now, who: "you", text: String(message.text ?? "") }) };
    case "stream":
      return { ...state, readings: { ...state.readings, [String(message.name)]: message.value } };
    case "event":
      return { ...state, transcript: push(state.transcript, { at: now, who: "gadget", text: `${String(message.name)}${message.data && Object.keys(message.data as object).length ? ` ${JSON.stringify(message.data)}` : ""}` }) };
    case "tool": {
      const tool = message as unknown as LiveTool;
      const index = state.tools.findIndex((t) => t.id === tool.id);
      const tools = index < 0 ? [...state.tools, tool].slice(-40) : state.tools.map((t, i) => (i === index ? { ...t, ...tool } : t));
      const transcript = tool.lane === "agent" && tool.state === "done" && tool.text ? push(state.transcript, { at: now, who: "agent", text: tool.text }) : state.transcript;
      return { ...state, tools, transcript };
    }
    case "mic":
      return { ...state, mic: message.yours ? "mine" : message.free ? "free" : "taken" };
    case "latency":
      return { ...state, latencyMs: typeof message.ms === "number" ? message.ms : state.latencyMs };
    case "reconnecting":
      return state.phase === "ended" ? state : { ...state, phase: "connecting", reconnecting: true, mic: "free" };
    case "live":
      return message.on === false && state.phase !== "ended" ? { ...state, phase: "ended", reconnecting: false, endedReason: String(message.reason ?? "ended") } : state;
    default:
      return state;
  }
}

/** The tools still running, by lane: what the status lanes show. */
export function runningTools(state: LiveState, lane: LiveTool["lane"]): LiveTool[] {
  return state.tools.filter((t) => t.lane === lane && t.state === "running");
}

/** Why a Live or a Call ended, in the person's terms. */
export function endedLabel(reason: string | null, call = false): string {
  switch (reason) {
    case "voice": return tr("liveSession.endedByVoice");
    case "app": return tr("gadgetLive.ended");
    case "gadget": return tr("liveSession.endedGadget");
    case "gadget_offline": return tr("liveSession.gadgetWentOffline");
    case "max_duration": return tr("liveSession.reached15MinuteLimit");
    case "no_app": return tr("liveSession.endedNobodyWasListening");
    case "brain_lost": case "brain_unavailable": return call ? tr("liveSession.callsAreUnavailableRightNow") : tr("liveSession.liveUnavailableRightNow");
    case "admin": return tr("liveSession.endedByImpo");
    case "connection_lost": return tr("liveSession.connectionLost");
    case null: return tr("gadgetLive.ended");
    default: return tr("liveSession.endedValue", { value: reason.replaceAll("_", " ") });
  }
}

export interface LiveTicket { url: string; ticket: string; live?: unknown; call?: unknown }

let appClient: string | undefined;
export const liveClient = () => appClient ??= crypto.randomUUID();

export const liveSocketURL = (ticket: LiveTicket, client = liveClient()) =>
  `${ticket.url}?ticket=${encodeURIComponent(ticket.ticket)}&client=${encodeURIComponent(client)}`;

const nothingRuns = (ticket: LiveTicket) => ticket.live === null || ticket.call === null;
const replacedByThisApp = 4000;
export const reconnectLimitMs = 45_000;
const attemptMs = 10_000;
const unsentLimit = 256 * 1024;
export const reconnectDelay = (attempt: number) => Math.min(5000, 500 * 2 ** attempt);

export class LiveSocket {
  private ws: WebSocket | null = null;
  private over = false;
  private joined = false;
  private lost: ReturnType<typeof setTimeout> | undefined;
  private wait: ReturnType<typeof setTimeout> | undefined;
  private attempt = 0;
  private readonly request = new AbortController();

  constructor(private readonly handlers: {
    ticket: (signal: AbortSignal) => Promise<LiveTicket>;
    onMessage: (message: Record<string, unknown>) => void;
    onAudio: (base64: string) => void;
    onInterrupted: () => void;
    onRefused: (error: unknown) => void;
  }) {}

  async start(): Promise<boolean> {
    try {
      const ticket = await this.handlers.ticket(this.request.signal);
      if (this.over) return false;
      this.open(ticket);
      return true;
    } catch (error) {
      if (this.over) return false;
      this.finish("unavailable");
      this.handlers.onRefused(error);
      return false;
    }
  }

  private open(ticket: LiveTicket) {
    const ws = new WebSocket(liveSocketURL(ticket));
    this.ws = ws;
    const stuck = setTimeout(() => ws.close(), attemptMs);
    ws.onopen = () => clearTimeout(stuck);
    ws.onmessage = (event) => {
      if (this.ws !== ws) return;
      let message: Record<string, unknown>;
      try { message = JSON.parse(String(event.data)); } catch { return; }
      if (message.type === "audio") { this.handlers.onAudio(String(message.data)); return; }
      if (message.type === "snapshot") this.found();
      if (message.type === "live" && message.on === false) this.settle();
      if (message.type === "interrupted") this.handlers.onInterrupted();
      this.handlers.onMessage(message);
    };
    ws.onclose = (event) => {
      clearTimeout(stuck);
      if (this.ws !== ws) return;
      this.ws = null;
      if (!this.over && event.code !== replacedByThisApp) this.reconnect();
    };
  }

  private found() {
    this.joined = true;
    this.attempt = 0;
    clearTimeout(this.lost);
    this.lost = undefined;
  }

  private reconnect() {
    if (!this.lost) {
      this.lost = setTimeout(() => this.finish("connection_lost"), reconnectLimitMs);
      this.handlers.onMessage({ type: "reconnecting" });
    }
    this.wait = setTimeout(() => void this.join(), reconnectDelay(this.attempt++));
  }

  private async join() {
    try {
      const ticket = await this.handlers.ticket(AbortSignal.any([this.request.signal, AbortSignal.timeout(attemptMs)]));
      if (this.over) return;
      if (this.joined && nothingRuns(ticket)) this.finish("connection_lost");
      else this.open(ticket);
    } catch (error) {
      if (this.over) return;
      if ((error as { retryable?: boolean } | undefined)?.retryable === false) this.finish("connection_lost");
      else this.reconnect();
    }
  }

  private settle() {
    this.over = true;
    clearTimeout(this.lost);
    clearTimeout(this.wait);
    this.request.abort();
  }

  private finish(reason: string) {
    if (this.over) return;
    this.settle();
    const ws = this.ws;
    this.ws = null;
    ws?.close();
    this.handlers.onMessage({ type: "live", on: false, reason });
  }

  private send(message: Record<string, unknown>) {
    if (this.ws?.readyState !== WebSocket.OPEN) return false;
    this.ws.send(JSON.stringify(message));
    return true;
  }

  audio(base64: string) {
    const ws = this.ws;
    if (ws && ws.readyState === WebSocket.OPEN && ws.bufferedAmount > unsentLimit) {
      this.ws = null;
      ws.close();
      this.reconnect();
    } else this.send({ type: "audio", data: base64 });
  }
  text(text: string) { return this.send({ type: "text", text }); }
  exit() {
    const ws = this.ws;
    this.ws = null;
    this.finish("app");
    if (!ws) return;
    const leave = () => { ws.send(JSON.stringify({ type: "exit" })); ws.close(1000, "left"); };
    if (ws.readyState === WebSocket.OPEN) leave();
    else if (ws.readyState === WebSocket.CONNECTING) ws.onopen = leave;
  }
  close() {
    this.settle();
    const ws = this.ws;
    this.ws = null;
    ws?.close(1000, "left");
  }
}
