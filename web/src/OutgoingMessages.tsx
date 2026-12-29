import { t } from "./i18n/runtime";
import { useState } from "react";
import { useNavigate } from "react-router";
import { Popover } from "@astryxdesign/core/Popover";
import { MessageText } from "./MessageText";
import { HStack, VStack, Button, ConfirmDialog } from "./ui";
import { CopyText, MessageParts } from "./content";
import { waitsForAuthorization, type OutgoingCommand } from "./api/outgoing-commands";
import { canRetryDelivery } from "./api/outgoing-delivery";
import { deliveryPresentation, failureReason, mayHaveArrived } from "./outgoing-presentation";
import { StickerMessage } from "./Stickers";
import { MessageActionSurface } from "./MessageActionSurface";
import { chatFileCardPart } from "./delivered-images";
import { driveFileUnavailable } from "./drive-chat";
import { PersonAvatar, useOwnPerson } from "./FamilyContext";
export function OutgoingRecoveryNotice({ message, reload }: { message?: string; reload: () => void }) {
  return message ? <HStack className="notice" gap={2} wrap="wrap" role="status">
    <p>{message}</p><Button label={t("outgoingMessages.reloadSavedMessages")} variant="ghost" onClick={reload} />
  </HStack> : null;
}
export function OutgoingTaskLink({ row }: { row: OutgoingCommand }) {
  const navigate = useNavigate();
  const receipt = row.delivery.phase === "accepted" ? row.command.receipt : undefined;
  const taskId = receipt && "taskId" in receipt ? receipt.taskId : undefined;
  return taskId ? <Button label={t("outgoingMessages.openTask")} variant="ghost" onClick={() => navigate(`/tasks/${taskId}`)} /> : null;
}
export function OutgoingMark({ row, retry, dismiss, withoutFile }: {
  row: OutgoingCommand; retry?: (row: OutgoingCommand) => void; dismiss?: (row: OutgoingCommand) => void;
  withoutFile?: (row: OutgoingCommand) => void;
}) {
  const [open, setOpen] = useState(false);
  const [dismissing, setDismissing] = useState(false);
  const state = row.delivery;
  const shown = deliveryPresentation(state);
  if (shown === "indicator") return <span className="outgoing-sending" role="status"
    aria-label={t(waitsForAuthorization(row) ? "outgoingMessages.waitingForSignIn" : "outgoingMessages.sending")} data-testid="outgoing-sending">
    <i className="outgoing-spinner" aria-hidden="true" />
  </span>;
  if (shown !== "failed") return null;
  const reason = failureReason(row);
  const fileGone = state.failureCode === driveFileUnavailable;
  return <span className="outgoing-sending outgoing-failed" data-testid="outgoing-failed">
    <Popover isOpen={open} onOpenChange={setOpen} placement="above" alignment="end" width={280} label={reason}
      content={<VStack gap={2} role="status">
        <small className="outgoing-failed-reason">{reason}</small>
        <HStack gap={2} hAlign="end" vAlign="center" wrap="wrap">
          {retry && canRetryDelivery(state) && <Button label={t("outgoingMessages.retryMessage")} variant="ghost" size="sm" onClick={() => { setOpen(false); retry(row); }} />}
          {fileGone && withoutFile && <Button label={t("driveWriting.sendWithoutFile")} variant="ghost" size="sm"
            onClick={() => { setOpen(false); withoutFile(row); }} />}
          {dismiss && <Button label={t("ui.delete")} variant="ghost" size="sm" onClick={() => { setOpen(false); setDismissing(true); }} />}
        </HStack>
      </VStack>}>
      {(trigger) => <button {...trigger} type="button" className="outgoing-failed-mark" aria-label={reason}>!</button>}
    </Popover>
    {dismiss && <ConfirmDialog open={dismissing} onOpenChange={setDismissing} label={t("ui.delete")}
      title={t("outgoingMessages.deleteSavedMessage")} description={t(mayHaveArrived(row)
        ? "outgoingMessages.messageMayAlreadyHaveReached" : "outgoingMessages.deleteLocalDescription")}
      action={async () => dismiss(row)} />}
  </span>;
}
export function OutgoingRows({ rows, retry, canRetry, dismiss }: {
  rows: OutgoingCommand[];
  retry?: (row: OutgoingCommand) => void;
  canRetry?: (row: OutgoingCommand) => boolean;
  dismiss?: (row: OutgoingCommand) => void;
}) {
  const navigate = useNavigate();
  const own = useOwnPerson();
  return <VStack gap={3} className="chat-content-width" padding={3}>
    {rows.map((row) => {
      const message = { role: "user", text: row.delivery.text, parts: row.command.parts };
      const body = <VStack className="message-body" gap={3}>
        {typeof row.command.body.sticker === "string" ? (
          <StickerMessage id={row.command.body.sticker} emoji={row.command.stickerEmoji ?? ""} />
        ) : <>
          {message.text && <MessageText text={message.text} />}
          <MessageParts message={{ id: row.delivery.clientId, parts: message.parts }} alignEnd />
          {!message.text && !message.parts?.length && <p>{t("chat.attachedFiles")}</p>}
        </>}
        <OutgoingMark row={row} retry={canRetry?.(row) === false ? undefined : retry} dismiss={dismiss} />
      </VStack>;
      return <HStack key={row.delivery.clientId} gap={2} vAlign="start" className="message user" as="article" aria-label={t("conversationHistory.yourMessage")}
        aria-busy={deliveryPresentation(row.delivery) === "indicator" || undefined} data-message-id={row.delivery.clientId}>
        <VStack className="message-main" gap={1}>
          {row.command.body.addressedTo === "agent" && <small className="group-ask-badge">{t("groupAsk.tag")}</small>}
          {message.parts?.some(chatFileCardPart)
            ? <MessageActionSurface message={message} onShowInFiles={navigate}>
              {body}
            </MessageActionSurface>
            : body}
          <OutgoingTaskLink row={row} />
          {message.text.trim() && <HStack className="message-actions" gap={2} vAlign="center" hAlign="end">
            <CopyText text={message.text} label={t("conversationHistory.copyMessage")} compact />
          </HStack>}
        </VStack>
        <PersonAvatar {...own} size={36} />
      </HStack>;
    })}
  </VStack>;
}
