import { t } from "./i18n/runtime";
export interface RewindCompleteness {
  transcriptionRoute?: "device" | "cloud";
  transcriptionIncomplete?: boolean | null;
  missingBatchCount?: number | null;
  chaptersIncomplete?: boolean | null;
}
export function rewindCompletion(session: RewindCompleteness) {
  const missing = (session.missingBatchCount ?? 0) > 0;
  const sourceIncomplete = missing || session.transcriptionIncomplete === true;
  const messages: string[] = [];
  if (missing) messages.push(t("rewindCompletion.someAudioDidnTReach"));
  else if (sourceIncomplete) messages.push(t("rewindCompletion.someAudioCouldnTBe"));
  if (session.chaptersIncomplete) messages.push(t("rewindCompletion.someChaptersCouldnTBe"));
  return { sourceIncomplete, messages };
}
export function rewindVisible(session: RewindCompleteness & { status: string }) {
  return session.transcriptionRoute === 'device' || session.status !== 'empty' || rewindCompletion(session).messages.length > 0;
}
export function rewindEmptyText(session: RewindCompleteness & { status: string }) {
  return rewindCompletion(session).sourceIncomplete || session.status === 'failed'
    ? t("rewindCompletion.noTranscriptionAvailableYet") : t("echoNoteSession.noSpeechWasDetected");
}
