import { t } from "./i18n/runtime";
import { useRef, useState } from "react";
import { Banner } from "@astryxdesign/core/Banner";
import { ArrowUpRight } from "lucide-react";
import { Button, Dialog, DialogBody, DialogHeader, HStack, VStack } from "./ui";

const downloads = [
  {
    platform: "iPhone",
    get distribution() { return t("mobileDownloadDialog.availableAppStore"); },
    url: "https://apps.apple.com/app/id6816377222",
    image: "/app/assets/download-ios-app-store.svg",
    get action() { return t("mobileDownloadDialog.openAppStore"); },
  },
  {
    platform: "Android",
    get distribution() { return t("mobileDownloadDialog.availableGooglePlay"); },
    url: "https://play.google.com/store/apps/details?id=ai.impo.android",
    image: "/app/assets/download-android-google-play.svg",
    get action() { return t("mobileDownloadDialog.openGooglePlay"); },
  },
] as const;

export function MobileDownloadDialog({ onClose }: { onClose(): void }) {
  const opening = useRef(false);
  const [pending, setPending] = useState<string>();
  const [failed, setFailed] = useState(false);
  return (
    <Dialog
      isOpen
      onOpenChange={(open) => !open && onClose()}
      purpose="info"
      width="calc(var(--spacing-10) * 14)"
    >
      <DialogHeader
        title={t("settings.impoYourPhone")}
        onOpenChange={(open) => !open && onClose()}
      />
      <DialogBody gap={5}>
        <p className="muted">
          {t("mobileDownloadDialog.scanWithYourPhoneS")}
        </p>
        {failed && (
          <Banner
            status="warning"
            title={t("mobileDownloadDialog.couldnTOpenYourBrowser")}
            description={t("mobileDownloadDialog.scanQrCodeOrCopy")}
            collapsible={false}
          />
        )}
        <HStack gap={6} wrap="wrap" hAlign="center" vAlign="start">
          {downloads.map((download) => (
            <VStack
              key={download.platform}
              className="mobile-download-platform"
              hAlign="center"
              gap={3}
            >
              <VStack gap={1} hAlign="center">
                <h3>{download.platform}</h3>
                <small>{download.distribution}</small>
              </VStack>
              <img
                className="mobile-download-qr"
                src={download.image}
                alt={t("mobileDownloadDialog.platformDownloadQrCode", { platform: download.platform })}
              />
              <Button
                label={download.action}
                href={download.url}
                target="_blank"
                rel="noopener noreferrer"
                variant="secondary"
                endContent={<ArrowUpRight />}
                isLoading={pending === download.url}
                isDisabled={!!pending && pending !== download.url}
                onClick={(event) => {
                  const desktop = window.impoDesktop;
                  if (!desktop) return;
                  event.preventDefault();
                  if (opening.current) return;
                  opening.current = true;
                  setPending(download.url);
                  setFailed(false);
                  void desktop
                    .openExternal(download.url)
                    .catch(() => setFailed(true))
                    .finally(() => {
                      opening.current = false;
                      setPending(undefined);
                    });
                }}
              />
              <small className="mobile-download-url" dir="ltr">
                {download.url}
              </small>
            </VStack>
          ))}
        </HStack>
      </DialogBody>
    </Dialog>
  );
}
