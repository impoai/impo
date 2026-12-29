import type { HistoryMessage } from "./timeline-rows";
import { messageVoice, voicePartType } from "./voice-message";

const LINE = 24;
const LINE_UNITS = 84;
const ROW = 78;
const REPLY_ACTIONS = 36;
const FILE = 210;
const VOICE = 44;

const lineUnits = (line: string) => {
  let units = 0;
  for (let index = 0; index < line.length; index++) units += line.charCodeAt(index) > 0x2e7f ? 2 : 1;
  return units;
};

export function estimatedMessageHeight(message: HistoryMessage): number {
  if (message.gap || message.role === "system") return ROW;
  const voice = !!messageVoice(message.parts);
  const text = voice ? "" : message.text.slice(0, 8000);
  const lines = text ? text.split("\n").reduce((total, line) => total + Math.max(1, Math.ceil(lineUnits(line) / LINE_UNITS)), 0) : 0;
  const files = message.parts?.filter((part) => part.type !== "text" && part.type !== voicePartType).length ?? 0;
  return ROW + lines * LINE + (message.role === "assistant" ? REPLY_ACTIONS : 0) + Math.min(files, 3) * FILE + (message.sticker ? 120 : 0) + (voice ? VOICE : 0);
}
