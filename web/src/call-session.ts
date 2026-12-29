import { t } from "./i18n/runtime";
import { record, type Message } from "./api/types";
import { liveMinutes } from "./gadget-conversation";

// A finished Call in Main Chat (contracts/client-protocol.md, Call).
export interface CallSession {
  startedAt: string;
  endedAt: string;
  transcript: { who: "person" | "agent"; text: string }[];
}

/** The Call a Main Chat message records; malformed parts render as ordinary messages. */
export function callSession(message: Message): CallSession | undefined {
  if (message.role !== "user") return undefined;
  const data = record(
    message.parts?.find((part) => part.type === "data-impo-call")?.data,
  );
  if (
    !data ||
    typeof data.startedAt !== "string" ||
    typeof data.endedAt !== "string" ||
    !Array.isArray(data.transcript)
  )
    return undefined;
  return {
    startedAt: data.startedAt,
    endedAt: data.endedAt,
    transcript: data.transcript.flatMap((line) => {
      const value = record(line);
      return value &&
        (value.who === "person" || value.who === "agent") &&
        typeof value.text === "string"
        ? [{ who: value.who, text: value.text }]
        : [];
    }),
  };
}

export const callLabel = (startedAt: string, endedAt: string) =>
  t("callSession.duration", { minutes: liveMinutes(startedAt, endedAt) });

export const callTranscriptLine = (
  line: CallSession["transcript"][number],
  name: string,
) => t("common.nameAndText", { name: line.who === "person" ? t("settings.you") : name, text: line.text });
