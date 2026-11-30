import { Ellipsis, ThumbsDown, ThumbsUp } from "lucide-react";
import {
  DropdownMenu,
  DropdownMenuDivider,
  DropdownMenuItem,
  useDropdownMenuContext,
} from "@astryxdesign/core/DropdownMenu";
import { Button, HStack } from "./ui";
import type { FeedbackRating } from "./api/types";

export const feedbackChoices = {
  positive: { label: "Good response", Icon: ThumbsUp },
  negative: { label: "Bad response", Icon: ThumbsDown },
} as const;

export function ReplyMoreMenu({
  items,
  rating,
  onRate,
}: {
  items: { label: string; onClick: () => void }[];
  rating?: FeedbackRating;
  onRate: (rating: FeedbackRating) => void;
}) {
  return (
    <DropdownMenu
      button={{
        label: "More",
        isIconOnly: true,
        icon: <Ellipsis />,
        variant: "toolbar",
        size: "sm",
        tooltip: "More",
        className: "reply-action",
      }}
      hasChevron={false}
    >
      {items.map((item) => (
        <DropdownMenuItem
          key={item.label}
          label={item.label}
          onClick={item.onClick}
        />
      ))}
      {items.length > 0 && <DropdownMenuDivider />}
      <FeedbackRow rating={rating} onRate={onRate} />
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
    <HStack gap={1} padding={1} role="group" aria-label="Feedback">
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
