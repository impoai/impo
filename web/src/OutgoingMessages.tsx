import { useNavigate } from "react-router";
import { HStack, VStack, Button, Confirm } from "./ui";
import { CopyText, MessageParts } from "./content";
import type { OutgoingCommand } from "./api/outgoing-commands";
import { canRetryDelivery, projectDelivery } from "./api/outgoing-delivery";
import { deliveryPresentation } from "./outgoing-presentation";
import type { Message } from "./api/types";
export function OutgoingRecoveryNotice({ message, reload }: { message?: string; reload: () => void }) {
  return message ? <HStack className="notice" gap={2} wrap="wrap" role="status">
    <p>{message}</p><Button label="Reload saved messages" variant="ghost" onClick={reload} />
  </HStack> : null;
}
export const outgoingForMessage = (rows: OutgoingCommand[], message: Message) => message.author?.self === false ? undefined :
  rows.find((row) => projectDelivery(row.delivery.scope, row.delivery, [{ scope: row.delivery.scope, id: message.id, role: message.role, clientId: message.clientMessageId }]).matchedServerId === message.id);
export function OutgoingStatus({ row, retry, dismiss }: { row: OutgoingCommand; retry: (row: OutgoingCommand) => void; dismiss?: (row: OutgoingCommand) => void }) {
  const navigate = useNavigate();
  const state = row.delivery;
  if (state.phase === "accepted") return row.command.receipt && "taskId" in row.command.receipt && row.command.receipt.taskId
    ? <Button label="Open conversation" variant="ghost" onClick={() => navigate(`/tasks/${(row.command.receipt as { taskId: string }).taskId}`)} /> : null;
  if (deliveryPresentation(state) === "indicator") return null;
  return <HStack gap={2} hAlign="end" vAlign="center" role="status" wrap="wrap">
    <small>Couldn’t confirm this message.</small>
    {canRetryDelivery(state) && <Button label="Retry message" variant="ghost" size="sm" onClick={() => retry(row)} />}
    {state.phase === "failed" && dismiss && <Confirm label="Dismiss retry" title="Dismiss this saved retry?" description="The message may already have reached Impo. Dismissing does not cancel work on the server." action={async () => dismiss(row)} />}
  </HStack>;
}
export function OutgoingSending({ row }: { row: OutgoingCommand | undefined }) {
  return deliveryPresentation(row?.delivery) === "indicator" ? <span className="outgoing-sending" role="status" aria-label="Sending" data-testid="outgoing-sending">
    <i className="outgoing-spinner" aria-hidden="true" />
  </span> : null;
}
export function OutgoingRows({ rows, retry, dismiss }: { rows: OutgoingCommand[]; retry: (row: OutgoingCommand) => void; dismiss?: (row: OutgoingCommand) => void }) {
  return <VStack gap={3} className="chat-content-width" padding={3}>
    {rows.map((row) => <VStack key={row.delivery.clientId} gap={1} className="message user" as="article" aria-label="Your message"
      aria-busy={deliveryPresentation(row.delivery) === "indicator" || undefined} data-message-id={row.delivery.clientId}>
      <VStack className="message-body" gap={3}>
        {row.delivery.text && <p className="user-text" dir="auto">{row.delivery.text}</p>}
        <MessageParts message={{ id: row.delivery.clientId, parts: row.command.parts }} alignEnd />
        {!row.delivery.text && !row.command.parts?.length && <p>Attached files</p>}
        <OutgoingSending row={row} />
      </VStack>
      <OutgoingStatus row={row} retry={retry} dismiss={dismiss} />
      {row.delivery.text.trim() && <HStack className="message-actions" gap={2} vAlign="center" hAlign="end">
        <CopyText text={row.delivery.text} label="Copy message" compact />
      </HStack>}
    </VStack>)}
  </VStack>;
}
