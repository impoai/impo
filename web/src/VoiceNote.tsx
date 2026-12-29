import { useContext, useSyncExternalStore, type ReactNode } from "react";
import { Spinner } from "@astryxdesign/core/Spinner";
import { t } from "./i18n/runtime";
import { ChatFileCardActions } from "./ChatFileCard";
import { MessageText } from "./MessageText";
import { Button, HStack, VStack } from "./ui";
import { onHeardVoices } from "./voice-heard";
import { voiceBubbleWidth, voiceSeconds } from "./voice-message";
import { voiceRecordings } from "./voice-recordings";
import { playVoiceNote, stopVoiceNote, useVoiceNotePhase, useVoiceTextOpen, type VoiceNoteItem } from "./voice-notes";

export function VoiceNote({ item, durationMs, words, mentions, unsent, mark }: {
  item: () => VoiceNoteItem | undefined;
  durationMs: number;
  words: string;
  mentions?: string[];
  unsent?: string;
  mark?: (bubble: ReactNode) => ReactNode;
}) {
  const { canActivate } = useContext(ChatFileCardActions);
  const note = item();
  const unheard = useSyncExternalStore(onHeardVoices, () => item()?.unheard ?? false, () => false);
  const unsaved = useSyncExternalStore(voiceRecordings.subscribe, () => !!unsent && voiceRecordings.unsaved(unsent), () => false);
  const phase = useVoiceNotePhase(note?.key ?? "");
  const textOpen = useVoiceTextOpen(note?.key ?? "");
  const seconds = voiceSeconds(durationMs);
  const active = phase === "loading" || phase === "playing";
  const name = t("voiceMessage.label", { seconds });
  const bubble = (
    <Button
      className="voice-note"
      variant="ghost"
      label={unsaved ? `${name}, ${t("voiceMessage.notSaved")}` : unheard ? `${name}, ${t("voiceMessage.notPlayed")}` : name}
      aria-pressed={active}
      data-phase={phase}
      style={{ width: unsaved ? "auto" : voiceBubbleWidth(durationMs) }}
      onClick={(event) => {
        if (!canActivate(event.detail === 0)) return;
        if (active) stopVoiceNote();
        else if (note) playVoiceNote(note);
      }}
    >
      <span className="voice-note-face" aria-hidden="true">
        {phase === "loading" ? <Spinner size="sm" shade="inherit" /> : <span className="voice-note-waves"><i /><i /><i /></span>}
        <span>{seconds}″</span>
        {unsaved && <span className="voice-note-unsaved">{t("voiceMessage.notSaved")}</span>}
      </span>
    </Button>
  );
  return (
    <VStack className="voice-message" gap={1}>
      <HStack gap={2} vAlign="center">
        {mark ? mark(bubble) : bubble}
        {unheard && <i className="voice-note-dot" aria-hidden="true" />}
      </HStack>
      {textOpen && (words.trim()
        ? <MessageText text={words} mentions={mentions} />
        : <small className="muted" role="status">{t("voiceMessage.noWords")}</small>)}
      {phase === "failed" && <small className="reply-notice" role="alert">{t("voiceMessage.couldNotPlay")}</small>}
    </VStack>
  );
}
