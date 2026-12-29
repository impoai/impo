import { IndexedDbVoiceStore, listDictations } from "@nomoat/voice-input/client";
import { keepOutgoingRecording, outgoingUpload } from "./api/download-cache";
import { t } from "./i18n/runtime";
import { keepSentFile, sentFile } from "./sent-files";
import { encodeVoice, voiceMediaType, wavSamples } from "./voice-encode";
import { VoiceNotReady } from "./voice-message";

export interface VoicePlace {
  outboxKey: string;
  clientId: string;
  signal: AbortSignal;
}

interface HeldVoice {
  scope: string;
  sound: Blob;
  clip?: Blob;
  saved?: boolean;
  saving?: Promise<unknown>;
  forgetWords?: () => void;
}

const ENCODE_LIMIT_MS = 45_000;

function untilAborted<T>(work: Promise<T>, signal: AbortSignal): Promise<T> {
  return new Promise((resolve, reject) => {
    const stop = () => reject(signal.reason);
    if (signal.aborted) return stop();
    signal.addEventListener("abort", stop, { once: true });
    void work.then(resolve, reject).finally(() => signal.removeEventListener("abort", stop));
  });
}

const belongsTo = (account: string, scope: string) =>
  scope === account || scope.startsWith(`${account}:`) || scope.startsWith(`${account}~`);

export class VoiceRecordings {
  private held = new Map<string, HeldVoice>();
  private listeners = new Set<() => void>();

  constructor(
    private readonly encode: (samples: Int16Array) => Promise<Blob> = encodeVoice,
    private readonly encodeLimitMs = ENCODE_LIMIT_MS,
  ) {}

  subscribe = (listener: () => void) => {
    this.listeners.add(listener);
    return () => { this.listeners.delete(listener); };
  };

  unsaved(id: string): boolean {
    const row = this.held.get(id);
    return !!row && !row.saved && !row.saving;
  }

  unsavedIn(scope: string): boolean {
    return [...this.held].some(([id, row]) => row.scope === scope && this.unsaved(id));
  }

  hold(scope: string, id: string, sound: Blob, forgetWords?: () => void) {
    this.held.set(id, { scope, sound, forgetWords });
    this.publish();
  }

  save(id: string, place: VoicePlace): Promise<void> {
    const row = this.held.get(id);
    return row ? this.write(row.scope, id, row.sound, place).catch(() => {}) : Promise.resolve();
  }

  async clip(scope: string, id: string, place: VoicePlace): Promise<Blob | undefined> {
    const row = this.own(scope, id);
    await row?.saving?.catch(() => {});
    const kept = await outgoingUpload(scope, id);
    const encoded = kept?.type === voiceMediaType;
    let clip = row?.clip ?? (encoded ? kept : undefined);
    if (!clip) {
      const sound = row?.sound ?? kept;
      if (!sound) return;
      try {
        clip = await untilAborted(this.encode(await wavSamples(sound)), AbortSignal.any([place.signal, AbortSignal.timeout(this.encodeLimitMs)]));
      } catch (error) {
        place.signal.throwIfAborted();
        throw new VoiceNotReady(t("voiceMessage.couldNotPrepare"), { cause: error });
      }
      if (row) row.clip = clip;
    }
    if (!encoded)
      try { await this.write(scope, id, clip, place); }
      catch (error) {
        place.signal.throwIfAborted();
        if (kept || !row) throw new VoiceNotReady(t("voiceMessage.couldNotSave"), { cause: error });
      }
    keepSentFile(scope, id, clip);
    return clip;
  }

  async sound(scope: string, id: string): Promise<Blob | undefined> {
    return this.own(scope, id)?.sound ?? sentFile(scope, id) ?? await outgoingUpload(scope, id);
  }

  forget(id: string) {
    const row = this.held.get(id);
    if (!row) return;
    this.held.delete(id);
    row.forgetWords?.();
    this.publish();
  }

  clear(account: string) {
    for (const [id, row] of this.held) if (belongsTo(account, row.scope)) this.forget(id);
  }

  private own(scope: string, id: string): HeldVoice | undefined {
    const row = this.held.get(id);
    return row?.scope === scope ? row : undefined;
  }

  private async write(scope: string, id: string, bytes: Blob, place: VoicePlace) {
    const row = this.own(scope, id);
    const saving = keepOutgoingRecording(scope, place.outboxKey, place.clientId, id, bytes, place.signal);
    if (row) row.saving = saving;
    try {
      await saving;
      if (!row) return;
      row.saved = true;
      row.forgetWords?.();
      row.forgetWords = undefined;
    } finally {
      if (row) row.saving = undefined;
      this.publish();
    }
  }

  private publish() {
    this.listeners.forEach((listener) => listener());
  }
}

export const voiceRecordings = new VoiceRecordings();

export async function forgetDictations(account: string) {
  if (!IndexedDbVoiceStore.available()) return;
  const store = new IndexedDbVoiceStore();
  for (const { session, target } of await listDictations(store))
    if (belongsTo(account, target)) await store.remove(session);
}
