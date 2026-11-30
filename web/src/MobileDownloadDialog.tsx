import { useRef, useState } from "react";
import { Banner } from "@astryxdesign/core/Banner";
import { ArrowUpRight } from "lucide-react";
import { Button, Dialog, DialogBody, DialogHeader, HStack, VStack } from "./ui";

const downloads = [
  {
    platform: "iPhone",
    distribution: "Available on the App Store",
    url: "https://apps.apple.com/app/id6816377222",
    image: "/app/assets/download-ios-app-store.svg",
    action: "Open App Store",
  },
  {
    platform: "Android",
    distribution: "Available on Google Play",
    url: "https://play.google.com/store/apps/details?id=ai.impo.android",
    image: "/app/assets/download-android-google-play.svg",
    action: "Open Google Play",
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
        title="Impo on your phone"
        onOpenChange={(open) => !open && onClose()}
      />
      <DialogBody gap={5}>
        <p className="muted">
          Scan with your phone’s camera, or open a download link.
        </p>
        {failed && (
          <Banner
            status="warning"
            title="Couldn’t open your browser"
            description="Scan the QR code or copy the link below."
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
                alt={`${download.platform} download QR code`}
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
