import { useRef, type MouseEvent, type PointerEvent, type ReactNode } from "react";
import type { MemberMention } from "../../contracts/main-chat-mentions";
import { t } from "./i18n/runtime";
import { MENTION_HOLD_MS } from "./member-mentions";
import { Button, HStack } from "./ui";

const HOLD_SLOP = 10;

export function MentionableFace({ person, mention, children }: {
  person?: MemberMention;
  mention?: (person: MemberMention) => void;
  children: ReactNode;
}) {
  const timer = useRef<number>(undefined);
  const start = useRef<{ x: number; y: number }>(undefined);
  const fired = useRef(false);
  if (!person || !mention) return <>{children}</>;
  const cancel = () => {
    window.clearTimeout(timer.current);
    timer.current = undefined;
    start.current = undefined;
  };
  return (
    <span
      className="message-face-hold"
      data-testid="chat.message.author.picture"
      onPointerDown={(event: PointerEvent<HTMLSpanElement>) => {
        if (event.button !== 0) return;
        event.preventDefault();
        cancel();
        fired.current = false;
        start.current = { x: event.clientX, y: event.clientY };
        timer.current = window.setTimeout(() => {
          timer.current = undefined;
          fired.current = true;
          mention(person);
        }, MENTION_HOLD_MS);
      }}
      onPointerMove={(event: PointerEvent<HTMLSpanElement>) => {
        const from = start.current;
        if (from && Math.hypot(event.clientX - from.x, event.clientY - from.y) > HOLD_SLOP) cancel();
      }}
      onPointerUp={cancel}
      onPointerLeave={cancel}
      onPointerCancel={cancel}
      onContextMenu={(event: MouseEvent<HTMLSpanElement>) => event.preventDefault()}
      onClickCapture={(event: MouseEvent<HTMLSpanElement>) => {
        if (!fired.current) return;
        fired.current = false;
        event.preventDefault();
        event.stopPropagation();
      }}
    >
      {children}
    </span>
  );
}

export function MentionJumpButton({ jump }: { jump: () => void }) {
  return (
    <HStack className="mention-jump" hAlign="end">
      <Button label={t("mentionJump.label")} variant="secondary" size="sm" elevation="low" onClick={jump}
        data-testid="chat.mentionJump">
        {t("mentionJump.button")}
      </Button>
    </HStack>
  );
}
