import { useCallback, useState, type ReactNode } from "react";
import { t } from "./i18n/runtime";
import { useFamilyJoin } from "./FamilyJoin";
import { addressParts, type ImageCodeAction } from "./image-codes";
import { Button, Dialog, DialogBody, DialogHeader, HStack, VStack } from "./ui";

type Shown = Exclude<ImageCodeAction, { kind: "invite" }>;

function ImageCodeDialog({ action, close }: { action: Shown; close: () => void }) {
  const copy = (text: string) => { void navigator.clipboard.writeText(text).catch(() => {}); close(); };
  const parts = action.kind === "link" ? addressParts(action.url) : undefined;
  return (
    <Dialog isOpen purpose="form" width={440} onOpenChange={(open) => !open && close()}>
      <DialogHeader title={action.kind === "link" ? t("imageCode.linkTitle") : t("imageCode.textTitle")}
        onOpenChange={(open) => !open && close()} />
      <DialogBody>
        <VStack gap={4}>
          {parts ? (
            <p className="image-code-address" data-image-code="address">{parts.before}<strong>{parts.host}</strong>{parts.after}</p>
          ) : action.kind === "text" && (
            <p className="image-code-text" data-image-code="text">{action.text}</p>
          )}
          <HStack hAlign="end" gap={2} wrap="wrap">
            <Button label={t("settings.cancel")} variant="ghost" onClick={close} />
            {action.kind === "link" ? <>
              <Button label={t("groupInvite.copyLink")} onClick={() => copy(action.url)} />
              <Button label={t("drive.open")} variant="primary" onClick={() => {
                window.open(new URL(action.url).href, "_blank", "noopener,noreferrer");
                close();
              }} />
            </> : action.kind === "text" && (
              <Button label={t("messageActionSurface.copy")} variant="primary" onClick={() => copy(action.text)} />
            )}
          </HStack>
        </VStack>
      </DialogBody>
    </Dialog>
  );
}

export function useImageCodeOpener(): { open: (action: ImageCodeAction, beforeInvite?: () => void) => void; dialog: ReactNode } {
  const join = useFamilyJoin();
  const start = join?.start;
  const [shown, setShown] = useState<Shown>();
  const open = useCallback((action: ImageCodeAction, beforeInvite?: () => void) => {
    if (action.kind !== "invite") { setShown(action); return; }
    beforeInvite?.();
    start?.(action.code);
  }, [start]);
  return { open, dialog: shown ? <ImageCodeDialog action={shown} close={() => setShown(undefined)} /> : null };
}
