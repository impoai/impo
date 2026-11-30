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
          <h2 id="rewind-recording-title">Record in the Impo app.</h2>
          <p>
            Rewind recording requires the Impo app for Mac, iPhone or Android.
            Recording is not available in this browser.
          </p>
          <p className="muted">
            Sign in with the same account to read your synced Rewinds, summaries
            and transcripts here.
          </p>
        </VStack>
        <HStack gap={3} wrap="wrap">
          <Button
            label="Get Impo for Mac"
            href="https://impo.ai/mac.dmg"
            variant="secondary"
            endContent={<ArrowUpRight />}
          />
          <Button
            label="Get Impo on your phone"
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
