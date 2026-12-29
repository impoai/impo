import { t } from "./i18n/runtime";
import { useSearchParams } from "react-router";
import { useState } from "react";
import { SlidersHorizontal } from "lucide-react";
import { Button, Dialog, DialogBody, DialogHeader, HStack, RewindMark, TopBar, VStack } from "./ui";
import { RewindAudioSetting } from "./RewindAudioChoice";
import { EchoNoteList, EchoNoteReader } from "./EchoNotes";
import { DesktopRewindControl } from "./DesktopRewind";
import { BrowserRewindNotice } from "./BrowserRewindNotice";
import { rewindCueTime } from "./rewind-link";

/**
 * The Rewind page, laid out like the iOS Rewind tab: the Rewind mark beside its one-line lede
 * (the top bar already names the page), the controls, then every session grouped by day with its
 * summary or status. `?note=<id>` opens one Rewind.
 */
export default function Rewind() {
  const [params, setParams] = useSearchParams();
  const note = params.get("note");
  const [settings, setSettings] = useState(false);
  if (note)
    return (
      <EchoNoteReader
        key={note}
        id={note}
        at={rewindCueTime(params.get("at"))}
        seen={() => setParams({ note }, { replace: true })}
        back={() => setParams({})}
      />
    );
  return (
    <>
      <TopBar title={t("app.rewind")} trailing={<Button label={t("rewind.settings")} icon={<SlidersHorizontal />} isIconOnly
        variant="ghost" onClick={() => setSettings(true)} data-testid="rewind.settings" />} />
      <VStack className="page" gap={6}>
        <HStack gap={3} vAlign="center">
          <RewindMark size={42} />
          <p className="lede">
            {window.impoDesktop
              ? t("rewind.startRewindNowReturnDetails")
              : t("rewind.yourRewindsNotesTranscriptsOne")}
          </p>
        </HStack>
        <BrowserRewindNotice />
        <DesktopRewindControl openSession={(note) => setParams({ note })} />
        <EchoNoteList open={(note) => setParams({ note })} />
      </VStack>
      {settings && <Dialog isOpen width={480} onOpenChange={setSettings}>
        <DialogHeader title={t("rewind.settings")} onOpenChange={setSettings} />
        <DialogBody><RewindAudioSetting /></DialogBody>
      </Dialog>}
    </>
  );
}
