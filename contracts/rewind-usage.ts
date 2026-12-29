/** Owned diagnostics returned only for Rewind reads with usage=true. Durations describe model input audio, not elapsed recording time. */
export interface RewindTranscriptionUsage {
  version: 1;
  coverage: 'complete' | 'partial' | 'unavailable';
  confirmedMilliseconds: number;
  realtimeMilliseconds: number;
  speakerMilliseconds: number;
  confirmedRequests: number;
  unconfirmedMilliseconds: number;
  unconfirmedRequests: number;
  rejectedRequests: number;
  unmeasuredRequests: number;
  models: string[];
}

/** Provider acknowledgements are observable; invoice charges and lost responses are not. */
export function rewindUsageText(usage?: RewindTranscriptionUsage | null): string {
  if (!usage || usage.coverage === 'unavailable') return 'Transcription audio: unavailable for this Rewind.';
  const minutes = (milliseconds: number) => (milliseconds / 60_000).toFixed(2);
  const earlier = usage.speakerMilliseconds > 0 ? `${minutes(usage.realtimeMilliseconds)} transcription + ${minutes(usage.speakerMilliseconds)} earlier speaker pass; ` : '';
  const parts = [`Transcription audio: ${minutes(usage.confirmedMilliseconds)} min confirmed (${earlier}${usage.confirmedRequests} requests, including retries)`];
  if (usage.coverage === 'partial') parts.push('Partial history');
  if (usage.unconfirmedRequests) parts.push(`${minutes(usage.unconfirmedMilliseconds)} min unconfirmed (${usage.unconfirmedRequests} requests)`);
  if (usage.unmeasuredRequests) parts.push(`${usage.unmeasuredRequests} requests with unknown audio length`);
  if (usage.rejectedRequests) parts.push(`${usage.rejectedRequests} rejected requests`);
  if (usage.models.length) parts.push(usage.models.join(', '));
  return parts.join(' · ');
}
