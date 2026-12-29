import type { ReactNode } from "react";
import { Volume2 } from "lucide-react";
import { t } from "./i18n/runtime";
import { stopReading, useReadAloudPhase } from "./read-aloud";
import { Button } from "./ui";

export function HeaderSpeaking() {
  if (useReadAloudPhase() !== "playing") return null;
  const stop = t("replyActions.stopReading");
  return <Button label={`${stop}. ${t("readAloud.impoIsSpeaking")}`} tooltip={stop}
    className="header-speaking" variant="ghost" icon={<Volume2 />} isIconOnly
    onClick={() => stopReading()} data-testid="stop-header-speech" />;
}

export const useHeaderSpeaking = () => useReadAloudPhase() === "playing";

export function speakingLabel() {
  return `${t("replyActions.stopReading")}. ${t("readAloud.impoIsSpeaking")}`;
}

export function SpeakingFace({ speaking, children }: { speaking: boolean; children: ReactNode }) {
  return <span className="speaking-face" data-speaking={speaking || undefined}>
    {children}
    {speaking && <span className="speaking-face-badge" aria-hidden="true"><Volume2 /></span>}
  </span>;
}

export function PersonalHeaderFace({ children }: { children: ReactNode }) {
  return <Button label={speakingLabel()} tooltip={t("replyActions.stopReading")} variant="ghost" isIconOnly
    icon={<SpeakingFace speaking>{children}</SpeakingFace>} onClick={() => stopReading()} data-testid="stop-header-speech" />;
}
