import { t } from "./i18n/runtime";
import { Ellipsis, ThumbsDown, ThumbsUp } from "lucide-react";
import {
  DropdownMenu,
  DropdownMenuDivider,
  DropdownMenuItem,
  useDropdownMenuContext,
} from "@astryxdesign/core/DropdownMenu";
import { Button, HStack } from "./ui";
import type { FeedbackRating } from "./api/types";
import { useState, type ReactNode } from "react";

export const feedbackChoices = {
  positive: { get label() { return t("replyMoreMenu.goodResponse"); }, Icon: ThumbsUp },
  negative: { get label() { return t("replyMoreMenu.badResponse"); }, Icon: ThumbsDown },
} as const;

export function ReplyMoreMenu({
  items,
  loading = false,
  rating,
  onRate,
  onOpen,
}: {
  items: { label: string; icon?: ReactNode; onClick: () => void }[];
  loading?: boolean;
  rating?: FeedbackRating;
  onRate: (rating: FeedbackRating) => void;
  onOpen?: () => void;
}) {
  const [opened, setOpened] = useState(false);
  return (
    <DropdownMenu
      onOpenChange={(open) => {
        if (!open) return;
        setOpened(true);
        onOpen?.();
      }}
      button={{
        label: t("app.more"),
        isIconOnly: true,
        icon: <Ellipsis />,
        variant: "toolbar",
        size: "sm",
        tooltip: t("app.more"),
        className: "reply-action",
        isLoading: loading,
        isInterruptible: true,
      }}
      hasChevron={false}
    >
      {opened && items.map((item) => (
        <DropdownMenuItem
          key={item.label}
          label={item.label}
          icon={item.icon}
          onClick={item.onClick}
        />
      ))}
      {opened && items.length > 0 && <DropdownMenuDivider />}
      {opened && <FeedbackRow rating={rating} onRate={onRate} />}
    </DropdownMenu>
  );
}

function FeedbackRow({
  rating,
  onRate,
}: {
  rating?: FeedbackRating;
  onRate: (rating: FeedbackRating) => void;
}) {
  const menu = useDropdownMenuContext();
  return (
    <HStack gap={1} padding={1} role="group" aria-label={t("replyMoreMenu.feedback")}>
      {(["positive", "negative"] as const).map((value) => {
        const { label, Icon } = feedbackChoices[value];
        const chosen = rating === value;
        return (
          <Button
            key={value}
            label={label}
            isIconOnly
            icon={<Icon />}
            variant="toolbar"
            size="sm"
            aria-pressed={chosen}
            className={`reply-action${chosen ? " chosen" : ""}`}
            onClick={() => {
              menu?.closeMenu();
              onRate(value);
            }}
          />
        );
      })}
    </HStack>
  );
}
