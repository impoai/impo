import { BellOff } from "lucide-react";
import { SpaceMarkView, type SpaceChoice } from "./FamilyContext";
import { interfaceDate, interfaceTime, t } from "./i18n/runtime";
import { groupRowPreview } from "./member-mentions";
import { spaceMarkLabel } from "./read-state-logic";
import { HStack, VStack } from "./ui";
import { boostedName } from "./BoostBadge";

export const spaceRowLabel = (choice: SpaceChoice, hideDraft = false) => {
  const shown = groupRowPreview(choice.mentioned === true, hideDraft ? undefined : choice.draft);
  return [
    choice.owner && choice.boosted ? boostedName(choice.title) : choice.title,
    choice.muted ? t("groupMute.muted") : undefined,
    shown.kind === "mentioned" ? t("groupRow.mentioned") : shown.kind === "draft" ? `${t("groupRow.draft")} ${shown.text}` : undefined,
    spaceMarkLabel(choice.mark),
  ].filter(Boolean).join(", ");
};

export function SpaceRowLines({ choice, status, note, hideDraft = false }: { choice: SpaceChoice; status?: string; note?: string; hideDraft?: boolean }) {
  const shown = groupRowPreview(choice.mentioned === true, hideDraft ? undefined : choice.draft);
  const marker = shown.kind === "mentioned" ? t("groupRow.mentioned") : shown.kind === "draft" ? t("groupRow.draft") : undefined;
  const preview = shown.kind === "draft" ? shown.text : choice.message?.text;
  const date = choice.message?.date;
  const time = date && (date.toDateString() === new Date().toDateString()
    ? interfaceTime(date, { hour: "numeric", minute: "2-digit" })
    : interfaceDate(date, { month: "short", day: "numeric" }));
  const marks = (status || choice.mark || choice.muted) && <span className="spaces-row-end">
    {status && <small className="space-row-status space-row-text">{status}</small>}
    {choice.muted && <BellOff className="space-row-muted" aria-hidden="true" data-testid="group.row.muted" />}
    <SpaceMarkView mark={choice.mark} muted={choice.muted} />
  </span>;
  return (
    <VStack as="span" className="space-row-lines" gap={0}>
      <HStack as="span" className="space-row-title" gap={2} vAlign="center">
        <span className="space-row-text">{choice.title}</span>
        {time && <small>{time}</small>}
        {!preview && !marker && marks}
      </HStack>
      {(preview || marker) && <HStack as="span" className="space-row-preview" gap={2} vAlign="center">
        <span className="space-row-text">
          {marker && <span className="space-row-marker" data-testid={shown.kind === "mentioned" ? "group.row.mentioned" : "group.row.draft"}>{marker} </span>}
          {preview}
        </span>
        {marks}
      </HStack>}
      {note && <small className="muted space-row-text">{note}</small>}
    </VStack>
  );
}
