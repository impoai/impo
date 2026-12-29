import { t } from "./i18n/runtime";
import { useState } from "react";
import { ArrowUpRight, Smartphone } from "lucide-react";
import { Button, HStack, VStack } from "./ui";
import { MobileDownloadDialog } from "./MobileDownloadDialog";

/** Browsers read synced Rewinds; recording stays in the native apps. */
export function BrowserRewindNotice() {
  const [phoneApps, setPhoneApps] = useState(false);
  if (window.impoDesktop) return null;
  return (
    <>
      <VStack
        as="section"
        gap={4}
        padding={5}
        className="rewind-browser-notice"
        aria-labelledby="rewind-recording-title"
      >
        <VStack gap={2}>
          <h2 id="rewind-recording-title">{t("browserRewindNotice.recordImpoApp")}</h2>
          <p>
            {t("browserRewindNotice.rewindRecordingRequiresImpoApp")}
          </p>
          <p className="muted">
            {t("browserRewindNotice.signWithSameAccountRead")}
          </p>
        </VStack>
        <HStack gap={3} wrap="wrap">
          <Button
            label={t("browserRewindNotice.getImpoMac")}
            href="https://impo.ai/mac.dmg"
            variant="secondary"
            endContent={<ArrowUpRight />}
          />
          <Button
            label={t("browserRewindNotice.getImpoYourPhone")}
            variant="secondary"
            icon={<Smartphone />}
            onClick={() => setPhoneApps(true)}
          />
        </HStack>
      </VStack>
      {phoneApps && (
        <MobileDownloadDialog onClose={() => setPhoneApps(false)} />
      )}
    </>
  );
}
