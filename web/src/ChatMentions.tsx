import { t } from "./i18n/runtime";
import { type KeyboardEvent, type RefObject, useCallback, useLayoutEffect, useRef, useState } from 'react';
import { Waypoints } from 'lucide-react';
import { PersonalAgentAvatar } from './PersonalAgentAvatar';
import { Button } from './ui';
import type { Gadget } from './api/types';
import { memberMentionChoices, type GadgetMentionTarget, type MemberMention } from '../../contracts/main-chat-mentions';
import type { DraftGadget } from './chat-draft';
import type { FamilyPerson } from './family';
import { PersonAvatar } from './FamilyContext';

type Target = { label: string; gadget?: GadgetMentionTarget; member?: MemberMention & { imageUrl?: string | null } };
const mentionQuery = /(?:^|[^\p{L}\p{N}_@]|\p{Script=Han})@([^\s@]*)$/u;

const isAgent = (target: Target) => !target.gadget && !target.member;

export function completeChatMention(value: string, caret: number, target: Target) {
  const match = mentionQuery.exec(value.slice(0, caret));
  if (!match) return;
  const start = caret - match[1].length - 1;
  const tail = value.slice(caret);
  const tokenEnd = tail.match(/^[\p{L}\p{N}_-]+/u)?.[0].length ?? 0;
  if (isAgent(target)) {
    const prefix = value.slice(0, start);
    const full = value.slice(start, caret + tokenEnd);
    let rest = /^(?:@impo|@eno)$/i.test(full) ? tail.slice(tokenEnd) : tail;
    if ((!prefix || /\s$/u.test(prefix)) && rest.startsWith(' ')) rest = rest.slice(1);
    return { text: prefix + rest, caret: start };
  }
  const remaining = tail.slice(tokenEnd) || ' ';
  const token = `@${target.label}`;
  return {
    text: value.slice(0, start) + token + remaining,
    caret: start + token.length + (remaining.startsWith(' ') ? 1 : 0),
  };
}

export function mentionCandidates(targets: readonly Target[], typed: string): Target[] {
  const query = typed.toLowerCase();
  const agents = targets.filter(target => isAgent(target) &&
    (target.label.toLowerCase().includes(query) || 'impo'.startsWith(query) || 'eno'.startsWith(query)));
  const people = memberMentionChoices(targets.filter(target => target.member).map(target => ({ name: target.label, target })), typed)
    .map(({ target }) => target);
  const gadgets = targets.filter(target => target.gadget && target.label.toLowerCase().includes(query));
  return [...agents, ...people, ...gadgets];
}

export function useChatMentions(input: RefObject<HTMLTextAreaElement | null>, value: string, write: (value: string, gadget?: DraftGadget | null, member?: MemberMention) => void, targets: Target[], onChooseAgent?: () => void) {
  const [caret, setCaret] = useState(0);
  const [closed, setClosed] = useState(true);
  const [active, setActive] = useState(0);
  const close = useCallback(() => setClosed(true), []);
  const match = !closed ? mentionQuery.exec(value.slice(0, caret)) : null;
  const candidates = match ? mentionCandidates(targets, match[1] ?? '') : [];
  const current = Math.min(active, Math.max(candidates.length - 1, 0));
  const anchor = match ? caret - match[1].length - 1 : -1;
  function choose(target: Target) {
    if (!match) return;
    const completion = completeChatMention(value, caret, target);
    if (!completion) return;
    write(completion.text,
      target.gadget ? { pairingId: target.gadget.pairingId, label: target.label } : target.member ? undefined : null,
      target.member && { userId: target.member.userId, name: target.member.name });
    if (isAgent(target)) onChooseAgent?.();
    setClosed(true);
    requestAnimationFrame(() => {
      input.current?.focus();
      input.current?.setSelectionRange(completion.caret, completion.caret);
    });
  }
  return {
    candidates, current, choose, input, anchor, value,
    changed(next: string) {
      setCaret(input.current?.selectionStart ?? next.length);
      setClosed(false);
      setActive(0);
      write(next);
    },
    select() {
      const field = input.current;
      if (field) setCaret(field.selectionStart === field.selectionEnd ? field.selectionStart : 0);
    },
    close,
    key(event: KeyboardEvent<HTMLTextAreaElement>) {
      if (!candidates.length || event.nativeEvent.isComposing || event.nativeEvent.keyCode === 229) return false;
      if (event.key === 'Escape') setClosed(true);
      else if (event.key === 'ArrowUp' || event.key === 'ArrowDown') setActive((current + (event.key === 'ArrowUp' ? -1 : 1) + candidates.length) % candidates.length);
      else if ((event.key === 'Enter' || event.key === 'Tab') && !event.shiftKey) choose(candidates[current]!);
      else return false;
      event.preventDefault();
      return true;
    },
  };
}

export function mentionTargets(agent: string, gadgets: Gadget[], inFamily: boolean, people: readonly FamilyPerson[] = []): Target[] {
  const scope = inFamily ? 'family' as const : 'personal' as const;
  return [
    ...(inFamily ? [{ label: agent }] : []),
    ...(inFamily ? people.filter(person => person.name.trim()).map(person => ({
      label: person.name, member: { userId: person.userId, name: person.name, imageUrl: person.imageUrl },
    })) : []),
    ...gadgets.map(gadget => ({ label: gadget.name, gadget: { pairingId: gadget.pairingId, scope } })),
  ];
}

const mirrored = ['box-sizing', 'width', 'border-top-width', 'border-right-width', 'border-bottom-width', 'border-left-width',
  'padding-top', 'padding-right', 'padding-bottom', 'padding-left', 'font-style', 'font-variant', 'font-weight', 'font-stretch',
  'font-size', 'line-height', 'font-family', 'letter-spacing', 'word-spacing', 'text-transform', 'text-indent', 'tab-size',
  'direction', 'word-break', 'overflow-wrap'];

function caretLeft(field: HTMLTextAreaElement, index: number) {
  const style = getComputedStyle(field);
  const mirror = document.createElement('div');
  for (const name of mirrored) mirror.style.setProperty(name, style.getPropertyValue(name));
  Object.assign(mirror.style, { position: 'absolute', visibility: 'hidden', top: '0', left: '-9999px', whiteSpace: 'pre-wrap' });
  mirror.textContent = field.value.slice(0, index);
  const mark = document.createElement('span');
  mark.textContent = field.value.slice(index, index + 1) || '@';
  mirror.append(mark, field.value.slice(index + 1));
  document.body.append(mirror);
  const left = mark.offsetLeft;
  mirror.remove();
  return left;
}

export function ChatMentionChoices({ menu }: { menu: ReturnType<typeof useChatMentions> }) {
  const box = useRef<HTMLDivElement>(null);
  const [place, setPlace] = useState<{ left: number; bottom: number }>();
  const names = menu.candidates.map(target => target.label).join('\n');
  useLayoutEffect(() => {
    const field = menu.input.current, element = box.current, region = element?.offsetParent;
    if (!field || !element || !(region instanceof HTMLElement) || menu.anchor < 0) {
      setPlace(undefined);
      return;
    }
    const composer = field.closest('.message-composer') ?? field;
    const position = () => {
      const at = caretLeft(field, menu.anchor);
      const fieldBox = field.getBoundingClientRect(), regionBox = region.getBoundingClientRect();
      const caret = fieldBox.left - regionBox.left + at - field.scrollLeft;
      const left = Math.round(Math.max(0, Math.min(caret - 12, regionBox.width - element.offsetWidth)));
      const bottom = Math.round(regionBox.bottom - composer.getBoundingClientRect().top + 8);
      setPlace(current => current?.left === left && current.bottom === bottom ? current : { left, bottom });
    };
    position();
    const observer = new ResizeObserver(position);
    observer.observe(field);
    observer.observe(region);
    observer.observe(element);
    field.addEventListener('scroll', position);
    return () => {
      observer.disconnect();
      field.removeEventListener('scroll', position);
    };
  }, [menu.input, menu.anchor, menu.value, names]);
  if (!menu.candidates.length) return null;
  return (
    <div ref={box} className="mention-menu" role="group" aria-label={t("chatMentions.mentionSuggestions")}
      style={place ? { left: place.left, bottom: place.bottom } : { visibility: 'hidden' }}>
      {menu.candidates.map((target, index) => {
        const detail = target.member ? t("family.member") : !target.gadget ? t("settings.agent")
          : target.gadget.scope === 'family' ? t("chatMentions.groupGadget") : t("chatMentions.yourGadget");
        return (
          <Button key={target.gadget ? `${target.gadget.scope}:${target.gadget.pairingId}` : target.member ? `member:${target.member.userId}` : 'agent'}
            data-testid={target.member ? `chat.mention.member.${target.member.userId}` : undefined}
            className="mention-choice" data-active={index === menu.current || undefined} variant="ghost"
            label={t("chatMentions.mentionLabelDetail", { label: target.label, detail })}
            onMouseDown={event => event.preventDefault()}
            onClick={() => menu.choose(target)}>
            <span className="mention-choice-content">
              <span className="mention-choice-icon" aria-hidden="true">
                {target.gadget ? <Waypoints strokeWidth={1.5} /> : target.member
                  ? <PersonAvatar name={target.member.name} imageUrl={target.member.imageUrl} size={24} />
                  : <PersonalAgentAvatar size="sm" />}
              </span>
              <span className="mention-choice-name">{target.label}</span>
              <span className="mention-choice-detail">{detail}</span>
            </span>
          </Button>
        );
      })}
    </div>
  );
}
