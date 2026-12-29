import { useEffect, useRef, useState } from "react";
import { RadioList, RadioListItem } from "@astryxdesign/core/RadioList";
import { t } from "./i18n/runtime";
import { useSession } from "./session";
import { reportNote, reportReasonLabel, reportReasons, sendReport, type ReportReason } from "./content-report";
import { Button, Dialog, DialogBody, DialogHeader, ErrorNotice, HStack, TextArea, VStack } from "./ui";

export type ReportTarget = { owner: string | undefined; messageId?: string };

export function ContentReportDialog({ target, close }: { target: ReportTarget; close: () => void }) {
  const { api } = useSession();
  const [reason, setReason] = useState<ReportReason>();
  const [note, setNote] = useState("");
  const [sending, setSending] = useState(false);
  const [error, setError] = useState<unknown>();
  const [sent, setSent] = useState(false);
  const request = useRef<AbortController>(undefined);
  useEffect(() => () => request.current?.abort(), []);
  const title = target.messageId ? t("messageActionSurface.report") : t("report.group");
  const submit = async () => {
    if (!reason || sending) return;
    const controller = new AbortController();
    request.current = controller;
    setSending(true);
    setError(undefined);
    try {
      await sendReport(api, target.owner, reason, note, target.messageId, AbortSignal.any([controller.signal, api.controller.signal]));
      if (!controller.signal.aborted) setSent(true);
    } catch (cause) {
      if (!controller.signal.aborted) setError(cause);
    } finally {
      if (!controller.signal.aborted) setSending(false);
    }
  };
  return (
    <Dialog isOpen purpose="form" width={440} onOpenChange={(open) => !open && close()}>
      <DialogHeader title={title} onOpenChange={(open) => !open && close()} />
      <DialogBody className="content-report">
        {sent ? (
          <VStack gap={4}>
            <p role="status">{t("report.received")}</p>
            <HStack hAlign="end">
              <Button label={t("drive.done")} variant="primary" onClick={close} />
            </HStack>
          </VStack>
        ) : (
          <VStack gap={4}>
            <RadioList label={t("report.why")} value={reason ?? ""} isDisabled={sending} width="100%"
              onChange={(choice) => setReason(reportReasons.find((item) => item === choice))}>
              {reportReasons.map((item) => <RadioListItem key={item} value={item} label={reportReasonLabel(item)} />)}
            </RadioList>
            <TextArea label={t("report.note")} value={note} rows={3} width="100%" isDisabled={sending}
              onChange={(value: string) => setNote(reportNote(value))} />
            {!!error && <ErrorNotice error={error} />}
            <HStack hAlign="end" gap={2}>
              <Button label={t("settings.cancel")} variant="ghost" isDisabled={sending} onClick={close} />
              <Button label={sending ? t("report.sending") : t("report.submit")} variant="primary"
                isDisabled={!reason || sending} isLoading={sending} onClick={() => void submit()} />
            </HStack>
            <small className="muted">{t("report.private")}</small>
          </VStack>
        )}
      </DialogBody>
    </Dialog>
  );
}
