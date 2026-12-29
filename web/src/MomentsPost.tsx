import { t, interfaceLanguage } from "./i18n/runtime";
import type { ReactNode } from "react";
import {
  ArrowUpRight,
  Circle,
  CircleCheck,
  CircleUser,
  Clock3,
  Dice5,
  Ellipsis,
  History,
  MessageCircle,
  Play,
  Plug,
  Sparkles,
  Star,
} from "lucide-react";
import { DropdownMenu } from "@astryxdesign/core/DropdownMenu";
import type { Brief, Connector, FeedCard } from "./api/types";
import { ConnectorLogo } from "./ConnectorLogo";
import { briefPublishedAt } from "./feed-time";
import { momentTimeLabel, momentTimeZone, namesOrigin } from "./moments";
import { personalAgentName } from "./personal-agent";
import { PersonalAgentAvatar } from "./PersonalAgentAvatar";
import { Button, HStack, Text, VStack } from "./ui";
import { useMinuteClock } from "./use-minute-clock";

const originIcons: Record<string, typeof Sparkles> = {
  impo: Sparkles,
  rewind: History,
  trigger: Clock3,
  profile: CircleUser,
  connection: Plug,
  game: Dice5,
};
export const originIcon = (origin?: string) =>
  originIcons[origin ?? "impo"] ?? Sparkles;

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
      title={new Date(at).toLocaleString(interfaceLanguage(), {
        timeZone,
        timeZoneName: "short",
      })}
      aria-label={t("momentsPost.publishedLabel", { label })}
    >
      {label}
    </time>
  );
}

export function MomentsPostHeader({
  brief,
  isNew,
  actions,
}: {
  brief: Pick<
    Brief,
    "origin" | "label" | "completedAt" | "createdAt" | "timeZone"
  >;
  isNew?: boolean;
  actions?: ReactNode;
}) {
  const Origin = originIcon(brief.origin);
  const named = namesOrigin(brief.origin) && !!brief.label;
  return (
    <HStack as="header" className="moments-post-header" gap={3} vAlign="center">
      <PersonalAgentAvatar size={40} />
      <VStack gap={0} className="grow">
        <HStack gap={2} vAlign="center">
          <b className="moments-author">{personalAgentName()}</b>
          {isNew && (
            <span className="moments-new" data-testid="brief-new">
              <span className="moments-new-dot" aria-hidden="true" />
              {t("momentsPost.new")}
            </span>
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
  feedback = true,
  locked = false,
  connector,
  discuss,
  star,
  action,
  complete,
  hide,
}: {
  card: FeedCard;
  feedback?: boolean;
  locked?: boolean;
  connector?: Connector;
  discuss: () => Promise<void>;
  star: () => Promise<void>;
  action: () => Promise<void>;
  complete: (completed: boolean) => void;
  hide: (value: "snooze" | "dismiss") => void;
}) {
  const completed = card.completed ?? false;
  return (
    <HStack
      gap={1}
      vAlign="center"
      wrap="wrap"
      className="no-print feed-card-actions moments-actions"
    >
      {card.intent && (
        <Button
          label={t(completed ? "aboutYou.done" : "momentsPost.markAsDone")}
          icon={completed ? <CircleCheck /> : <Circle />}
          size="sm"
          variant="ghost"
          aria-pressed={completed}
          className={completed ? "chosen" : undefined}
          onClick={() => complete(!completed)}
        />
      )}
      <Button
        label={t("momentsPost.discuss")}
        icon={<MessageCircle />}
        size="sm"
        variant="ghost"
        isDisabled={locked}
        clickAction={discuss}
      />
      <Button
        label={card.starred ? t("momentsPost.starred") : t("momentsPost.star")}
        isIconOnly
        icon={<Star />}
        size="sm"
        variant="ghost"
        tooltip={card.starred ? t("momentsPost.starred") : t("momentsPost.star")}
        aria-pressed={card.starred ?? false}
        className={card.starred ? "chosen" : undefined}
        clickAction={star}
      />
      {card.action && (
        <Button
          label={card.action.label}
          icon={card.action.kind === "connect" ? <ConnectorLogo compact app={connector ?? { toolkit: card.action.target, name: card.action.target }} />
            : card.action.kind === "open_game" ? <Play /> : <ArrowUpRight />}
          size="sm"
          variant="ghost"
          isDisabled={locked}
          clickAction={action}
        />
      )}
      {feedback && card.action?.kind !== "open_rewind" && (
        <HStack className="grow" hAlign="end" gap={1} vAlign="center">
          <DropdownMenu
            button={{
              label: t("momentsPost.suggestionOptions"),
              isIconOnly: true,
              icon: <Ellipsis />,
              variant: "toolbar",
            }}
            hasChevron={false}
            items={[
              { label: t("momentsPost.hideWeek"), onClick: () => hide("snooze") },
              { label: t("momentsPost.hideThisSuggestion"), onClick: () => hide("dismiss") },
            ]}
          />
        </HStack>
      )}
    </HStack>
  );
}
