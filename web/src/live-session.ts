// Live Mode on one gadget, as the app sees it: the state the screen renders,
// reduced from the gateway's socket messages (contracts/client-protocol.md,
// "Gadget Live"). The reducer is pure so it can be tested without a browser;
// LiveSocket wraps the WebSocket and feeds it.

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
  endedReason: string | null;
}

export const initialLiveState: LiveState = {
  phase: "connecting", name: "", by: null, startedAt: null, maxMs: 15 * 60_000, readings: {}, transcript: [], tools: [],
  heard: "", said: "", mic: "free", latencyMs: null, endedReason: null,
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
        tools: (message.tools as LiveTool[]) ?? [], mic: message.mic ? "mine" : "free" };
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
    case "live":
      return message.on === false ? { ...state, phase: "ended", endedReason: String(message.reason ?? "ended") } : state;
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
    case "voice": return "Ended by voice";
    case "app": return "Ended";
    case "gadget": return "Ended on the gadget";
    case "gadget_offline": return "The gadget went offline";
    case "max_duration": return "Reached the 15 minute limit";
    case "no_app": return "Ended: nobody was listening";
    case "brain_lost": case "brain_unavailable": return call ? "Calls are unavailable right now" : "Live is unavailable right now";
    case "admin": return "Ended by Impo";
    case null: return "Ended";
    default: return `Ended: ${reason.replaceAll("_", " ")}`;
  }
}

/** Audio frames arrive separately from the state: the socket hands them straight to playback. */
export class LiveSocket {
  private ws: WebSocket | null = null;

  constructor(private readonly handlers: {
    onMessage: (message: Record<string, unknown>) => void;
    onAudio: (base64: string) => void;
    onInterrupted: () => void;
    onClose: (code: number, reason: string) => void;
  }) {}

  open(url: string) {
    const ws = new WebSocket(url);
    this.ws = ws;
    ws.onmessage = (event) => {
      let message: Record<string, unknown>;
      try { message = JSON.parse(String(event.data)); } catch { return; }
      if (message.type === "audio") { this.handlers.onAudio(String(message.data)); return; }
      if (message.type === "interrupted") this.handlers.onInterrupted();
      this.handlers.onMessage(message);
    };
    ws.onclose = (event) => { if (this.ws === ws) { this.ws = null; this.handlers.onClose(event.code, event.reason); } };
    return ws;
  }

  private send(message: Record<string, unknown>) {
    if (this.ws?.readyState === WebSocket.OPEN) this.ws.send(JSON.stringify(message));
  }

  audio(base64: string) { this.send({ type: "audio", data: base64 }); }
  exit() { this.send({ type: "exit" }); }
  close() { const ws = this.ws; this.ws = null; ws?.close(1000, "left"); }
}
