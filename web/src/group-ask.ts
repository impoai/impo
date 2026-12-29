import { containsAgentMention } from "../../contracts/main-chat-mentions";
import type { Message } from "./api/types";

export const GROUP_ASK_IDLE_MS = 10 * 60 * 1000;

export function isGroupAskOn(deadline: number | null, now: number) {
  return deadline !== null && now < deadline;
}

export function groupAskAfterSend(deadline: number | null, now: number, idleMs: number) {
  return isGroupAskOn(deadline, now) ? now + idleMs : null;
}

type GroupDestination = "members" | "agent" | "legacy-agent";

export function groupDestination(toAgent: boolean, text: string, hasGadget: boolean): GroupDestination {
  if (toAgent) return "agent";
  return hasGadget || mentionsAgentInBody(text) ? "legacy-agent" : "members";
}

function mentionsAgentInBody(text: string): boolean {
  return text.split("\n").some((line) => !line.startsWith(">") && containsAgentMention(line));
}

type Question = Pick<Message, "role" | "text" | "addressedTo">;

export function isGroupQuestion(message: Question): boolean {
  return message.role === "user" && (message.addressedTo === "agent" || mentionsAgentInBody(message.text));
}

export function showsGroupAgentIntro(inGroupChat: boolean, locked: boolean, seen: boolean) {
  return inGroupChat && !locked && !seen;
}

export function groupAgentIntroSeenAfter(seen: boolean, action: "dismiss" | "switch-on" | "switch-off") {
  return seen || action !== "switch-off";
}
