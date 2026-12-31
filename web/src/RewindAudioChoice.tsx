import { t } from "./i18n/runtime";
import { Eyebrow, VStack } from "./ui";
import { NoteSettings } from "./DeviceNotes";

export const rewindAudioCopy = {
  get notKept() { return t("rewindAudioChoice.audioNotKeptThisRewind"); },
};

export function RewindAudioSetting() {
  return (
    <VStack gap={3}>
      <NoteSettings />
      <Eyebrow>{t("rewindAudioChoice.rewindAudio")}</Eyebrow>
      <p className="muted settings-help">{t(window.impoDesktop?.rewindHistory ? "localRewind.privacy" : "localRewind.browser")}</p>
      <p className="muted settings-help">{t("localRewind.settings")}</p>
    </VStack>
  );
}
