import type { ReactNode } from "react";
import {
  ArrowUpRight,
  Circle,
  CircleCheck,
  CircleUser,
  Clock3,
  Ellipsis,
  History,
  MessageCircle,
  Plug,
  Sparkles,
  Star,
} from "lucide-react";
import { Badge } from "@astryxdesign/core/Badge";
import { DropdownMenu } from "@astryxdesign/core/DropdownMenu";
import type { Brief, FeedCard, Profile } from "./api/types";
import { briefPublishedAt } from "./feed-time";
import { ImpoMark } from "./ImpoMark";
import { momentTimeLabel, momentTimeZone, namesOrigin } from "./moments";
import { avatarURL, personalAgentName } from "./personal-agent";
import { PersonalAgentAvatar } from "./PersonalAgentAvatar";
import { Button, HStack, Text, VStack } from "./ui";
import { useMinuteClock } from "./use-minute-clock";

const originIcons: Record<string, typeof Sparkles> = {
  impo: Sparkles,
  rewind: History,
  trigger: Clock3,
  profile: CircleUser,
  connection: Plug,
};
export const originIcon = (origin?: string) =>
  originIcons[origin ?? "impo"] ?? Sparkles;

export type MomentsLook = Pick<Profile, "assistantName" | "avatarIndex">;

export function MomentsAvatar({ look }: { look?: MomentsLook }) {
  if (avatarURL(look?.avatarIndex))
    return <PersonalAgentAvatar profile={look} size={40} />;
  return (
    <span className="brand-mark moments-avatar" aria-hidden="true">
      <ImpoMark />
    </span>
  );
}

export function MomentsPostTime({
  brief,
}: {
  brief: Pick<Brief, "completedAt" | "createdAt" | "timeZone">;
}) {
  const now = useMinuteClock();
  const at = briefPublishedAt(brief);
  if (!at) return null;
  const timeZone = momentTimeZone(brief.timeZone);
  const label = momentTimeLabel(at, now, undefined, timeZone);
  return (
    <time
      dateTime={at}
      title={new Date(at).toLocaleString(undefined, {
        timeZone,
        timeZoneName: "short",
      })}
      aria-label={`Published ${label}`}
    >
      {label}
    </time>
  );
}

export function MomentsPostHeader({
  brief,
  look,
  isNew,
  actions,
}: {
  brief: Pick<
    Brief,
    "origin" | "label" | "completedAt" | "createdAt" | "timeZone"
  >;
  look?: MomentsLook;
  isNew?: boolean;
  actions?: ReactNode;
}) {
  const Origin = originIcon(brief.origin);
  const named = namesOrigin(brief.origin) && !!brief.label;
  return (
    <HStack as="header" className="moments-post-header" gap={3} vAlign="center">
      <MomentsAvatar look={look} />
      <VStack gap={0} className="grow">
        <HStack gap={2} vAlign="center">
          <b className="moments-author">{personalAgentName()}</b>
          {isNew && (
            <Badge variant="info" label="New" data-testid="brief-new" />
          )}
        </HStack>
        <Text type="supporting" textWrap="nowrap" className="moments-post-meta">
          <MomentsPostTime brief={brief} />
          {named && (
            <>
              <span aria-hidden="true"> · </span>
              <Origin
                className="moments-origin-icon"
                strokeWidth={1.5}
                aria-hidden="true"
              />
              <span className="moments-origin">{brief.label}</span>
            </>
          )}
        </Text>
      </VStack>
      {actions && (
        <HStack gap={1} className="no-print" vAlign="center">
          {actions}
        </HStack>
      )}
    </HStack>
  );
}

export function MomentsCardFooter({
  card,
  discuss,
  star,
  action,
  complete,
  hide,
}: {
  card: FeedCard;
  discuss: () => Promise<void>;
  star: () => Promise<void>;
  action: () => Promise<void>;
  complete: (completed: boolean) => void;
  hide: (value: "snooze" | "dismiss") => void;
}) {
  const completed = card.completed ?? false;
  const suggestion = card.type === "suggestion" || card.kind === "suggestion";
  return (
    <HStack
      gap={1}
      vAlign="center"
      wrap="wrap"
      className="no-print feed-card-actions moments-actions"
    >
      <Button
        label="Discuss"
        isIconOnly
        icon={<MessageCircle />}
        size="sm"
        variant="ghost"
        clickAction={discuss}
      />
      <Button
        label={card.starred ? "Starred" : "Star"}
        isIconOnly
        icon={<Star />}
        size="sm"
        variant="ghost"
        tooltip={card.starred ? "Starred" : "Star"}
        aria-pressed={card.starred ?? false}
        className={card.starred ? "chosen" : undefined}
        clickAction={star}
      />
      {card.action && (
        <Button
          label={card.action.label}
          icon={<ArrowUpRight />}
          size="sm"
          variant="ghost"
          clickAction={action}
        />
      )}
      {(!!card.intent || suggestion) && (
        <HStack className="grow" hAlign="end" gap={1} vAlign="center">
          {card.intent && (
            <Button
              label="Done"
              isIconOnly
              icon={completed ? <CircleCheck /> : <Circle />}
              size="sm"
              variant="ghost"
              tooltip={completed ? "Done" : "Mark as done"}
              aria-pressed={completed}
              className={completed ? "chosen" : undefined}
              onClick={() => complete(!completed)}
            />
          )}
          {suggestion && (
            <DropdownMenu
              button={{
                label: "Suggestion options",
                isIconOnly: true,
                icon: <Ellipsis />,
                variant: "toolbar",
              }}
              hasChevron={false}
              items={[
                { label: "Hide for a week", onClick: () => hide("snooze") },
                {
                  label: "Hide this suggestion",
                  onClick: () => hide("dismiss"),
                },
              ]}
            />
          )}
        </HStack>
      )}
    </HStack>
  );
}
