import { t } from "./i18n/runtime";
import { Zap } from "lucide-react";
import { HStack, VStack } from "./ui";
import { groupEventMessage, groupEventText } from "./group-events";
import type { HistoryMessage } from "./timeline-rows";

export function GroupEventLine({ message, agent, newMessages }: { message: HistoryMessage; agent: string; newMessages?: boolean }) {
  const event = groupEventMessage(message);
  return (
    <VStack className="virtual-message-row chat-content-width" gap={0} data-time-label={!!message.timeLabel || undefined}
      data-quiet={!event || undefined}>
      {newMessages && (
        <HStack className="message-day new-messages" role="separator" aria-label={t("conversationHistory.newMessages")} gap={3}
          vAlign="center" data-new-messages>
          <span>{t("conversationHistory.newMessages")}</span>
        </HStack>
      )}
      {message.timeLabel && (
        <HStack className="time-label" role="heading" aria-level={3} hAlign="center">
          <time dateTime={message.createdAt}>{message.timeLabel}</time>
        </HStack>
      )}
      {event && (
        <HStack className="group-event" hAlign="center" role="note" data-message-id={message.id}
          data-sequence={message.unplaced ? undefined : message.sequence} data-group-event={event.kind}>
          <span>
            {event.kind === "boosted" && <Zap className="group-event-icon" fill="currentColor" aria-hidden="true" />}
            {groupEventText(event, message.author, agent)}
          </span>
        </HStack>
      )}
    </VStack>
  );
}
