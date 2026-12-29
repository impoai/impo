import { useId, useLayoutEffect, useRef, useState, type KeyboardEvent, type RefObject } from "react";
import type { DriveSkill } from "./api/drive";
import { t } from "./i18n/runtime";
import { insertSkillCommand, matchingSkillCommands } from "./skill-commands";
import { Button, VStack } from "./ui";

function fieldCaret(field: HTMLTextAreaElement | null) {
  return field && field.selectionStart === field.selectionEnd ? field.selectionStart : null;
}

export function useSkillCommands(
  input: RefObject<HTMLTextAreaElement | null>,
  value: string,
  skills: readonly DriveSkill[],
  write: (value: string) => void,
  enabled: boolean,
) {
  const listId = useId();
  const [caret, setCaret] = useState<number | null>(null);
  const [dismissed, setDismissed] = useState(false);
  const [active, setActive] = useState(0);
  const pendingCaret = useRef<number | null>(null);
  const candidates = enabled && !dismissed ? matchingSkillCommands(value, caret, skills) : [];
  const current = Math.min(active, Math.max(candidates.length - 1, 0));
  const optionId = (index: number) => `${listId}-${index}`;
  const close = () => setDismissed(true);
  useLayoutEffect(() => {
    if (pendingCaret.current === null) return;
    input.current?.setSelectionRange(pendingCaret.current, pendingCaret.current);
    pendingCaret.current = null;
  }, [input, value, dismissed]);

  function choose(command: string) {
    const selection = insertSkillCommand(value, command);
    pendingCaret.current = selection.caret;
    input.current?.focus({ preventScroll: true });
    write(selection.text);
    close();
  }

  return {
    candidates, choose, close, current, listId, optionId,
    suggestions: candidates.length ? { listId, activeId: optionId(current) } : undefined,
    focus() {
      setCaret(fieldCaret(input.current));
      setDismissed(false);
      setActive(0);
    },
    blur() {
      setCaret(null);
    },
    select() {
      setCaret(fieldCaret(input.current));
    },
    changed() {
      setCaret(fieldCaret(input.current));
      setDismissed(false);
      setActive(0);
    },
    key(event: KeyboardEvent<HTMLTextAreaElement>) {
      if (!candidates.length || event.nativeEvent.isComposing || event.nativeEvent.keyCode === 229 ||
          event.altKey || event.ctrlKey || event.metaKey) return false;
      if (event.key === "Escape") close();
      else if ((event.key === "Enter" || event.key === "Tab") && !event.shiftKey) choose(candidates[current].command);
      else if ((event.key === "ArrowUp" || event.key === "ArrowDown") && !event.shiftKey) {
        const direction = event.key === "ArrowUp" ? -1 : 1;
        setActive((current + direction + candidates.length) % candidates.length);
      } else return false;
      event.preventDefault();
      return true;
    },
  };
}

export function SkillCommandChoices({ menu }: { menu: ReturnType<typeof useSkillCommands> }) {
  const activeOption = useRef<HTMLButtonElement>(null);
  const activeCommand = menu.candidates[menu.current]?.command;
  useLayoutEffect(() => {
    activeOption.current?.scrollIntoView({ block: "nearest" });
  }, [activeCommand]);
  if (!menu.candidates.length) return null;
  return <VStack className="skill-command-list" gap={1} padding={1} role="listbox"
    id={menu.listId} aria-label={t("drive.skills")}>
    {menu.candidates.map(({ command, description }, index) => {
      const active = index === menu.current;
      return <Button key={command} ref={active ? activeOption : undefined} className="skill-command-choice"
        variant="row" label={description ? t("chatMentions.mentionLabelDetail", { label: command, detail: description }) : command}
        role="option" id={menu.optionId(index)} aria-selected={active} tabIndex={-1} data-active={active || undefined}
        onMouseDown={(event) => event.preventDefault()} onClick={() => menu.choose(command)}>
        <VStack as="span" className="skill-command-text" gap={0}>
          <strong>{command}</strong>
          {description && <small className="muted">{description}</small>}
        </VStack>
      </Button>;
    })}
  </VStack>;
}
