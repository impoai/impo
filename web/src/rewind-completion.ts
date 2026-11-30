/** Source delivery, chapter processing and optional speaker processing are independent facts. */
export interface RewindCompleteness {
  transcriptionIncomplete?: boolean | null;
  missingBatchCount?: number | null;
  chaptersIncomplete?: boolean | null;
  speakers?: { fallbackReason?: string | null } | null;
}
export function rewindCompletion(session: RewindCompleteness) {
  const missing = (session.missingBatchCount ?? 0) > 0;
  const sourceIncomplete = missing || session.transcriptionIncomplete === true;
  const messages: string[] = [];
  if (missing) messages.push("Some audio hasn't reached Impo. Sync this Rewind from the device that recorded it.");
  else if (sourceIncomplete) messages.push("Some audio couldn't be transcribed. This transcription is incomplete.");
  if (session.chaptersIncomplete) messages.push("Some chapters couldn't be completed. The available transcription is still shown.");
  if (session.speakers?.fallbackReason === 'empty_second_pass') messages.push("Speaker processing could not preserve all available speech. The original transcription is shown.");
  return { sourceIncomplete, messages };
}
export function rewindVisible(session: RewindCompleteness & { status: string }) {
  return session.status !== 'empty' || rewindCompletion(session).messages.length > 0;
}
export function rewindEmptyText(session: RewindCompleteness & { status: string }) {
  return rewindCompletion(session).sourceIncomplete || session.status === 'failed'
    ? 'No transcription is available yet.' : 'No speech was detected.';
}
