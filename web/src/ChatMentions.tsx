import { type KeyboardEvent, type RefObject, useLayoutEffect, useRef, useState } from 'react';
import { Waypoints } from 'lucide-react';
import { PersonalAgentAvatar } from './PersonalAgentAvatar';
import type { Gadget, Profile } from './api/types';
import type { GadgetMentionTarget } from '../../contracts/main-chat-mentions';

type Target = { label: string; gadget?: GadgetMentionTarget };

function hasGadgetMention(value: string, label: string) {
  const name = label.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
  return new RegExp(`(?:^|[^\\p{L}\\p{N}_@]|\\p{Script=Han})@${name}(?![\\p{L}\\p{N}_@-])`, 'u').test(value);
}

export function useChatMentions(input: RefObject<HTMLTextAreaElement | null>, value: string, write: (value: string) => void, targets: Target[]) {
  const [caret, setCaret] = useState(0);
  const [closed, setClosed] = useState(true);
  const [active, setActive] = useState(0);
  const [selected, setSelected] = useState<Target>();
  const match = !closed ? /(?:^|[^\p{L}\p{N}_@]|\p{Script=Han})@([^\s@]*)$/u.exec(value.slice(0, caret)) : null;
  const candidates = match ? targets.filter(target => {
    const query = (match[1] ?? '').toLowerCase();
    return target.label.toLowerCase().includes(query) || (!target.gadget && ('impo'.startsWith(query) || 'eno'.startsWith(query)));
  }).slice(0, 6) : [];
  const current = Math.min(active, Math.max(candidates.length - 1, 0));
  const anchor = match ? caret - match[0].length + (match[0].startsWith('@') ? 0 : 1) : -1;
  function choose(target: Target) {
    if (!match) return;
    const at = anchor;
    const token = `@${target.label} `;
    write(value.slice(0, at) + token + value.slice(caret));
    if (target.gadget) setSelected(target);
    setClosed(true);
    requestAnimationFrame(() => {
      input.current?.focus();
      input.current?.setSelectionRange(at + token.length, at + token.length);
    });
  }
  return {
    candidates, current, choose, input, anchor,
    changed(next: string) {
      setCaret(input.current?.selectionStart ?? next.length);
      setClosed(false);
      setActive(0);
      if (selected && !hasGadgetMention(next, selected.label)) setSelected(undefined);
      write(next);
    },
    close: () => setClosed(true),
    clear: () => { setSelected(undefined); setClosed(true); },
    key(event: KeyboardEvent<HTMLTextAreaElement>) {
      if (!candidates.length || event.nativeEvent.isComposing || event.nativeEvent.keyCode === 229) return false;
      if (event.key === 'Escape') setClosed(true);
      else if (event.key === 'ArrowUp' || event.key === 'ArrowDown') setActive((current + (event.key === 'ArrowUp' ? -1 : 1) + candidates.length) % candidates.length);
      else if ((event.key === 'Enter' || event.key === 'Tab') && !event.shiftKey) choose(candidates[current]!);
      else return false;
      event.preventDefault();
      return true;
    },
    target: selected?.gadget && hasGadgetMention(value, selected.label) ? selected.gadget : undefined,
  };
}

export function mentionTargets(agent: string, gadgets: Gadget[], inFamily: boolean): Target[] {
  const scope = inFamily ? 'family' as const : 'personal' as const;
  return [
    ...(inFamily ? [{ label: agent }] : []),
    ...gadgets.map(gadget => ({ label: gadget.name, gadget: { pairingId: gadget.pairingId, scope } })),
  ];
}

const mirrored = ['box-sizing', 'width', 'border-top-width', 'border-right-width', 'border-bottom-width', 'border-left-width',
  'padding-top', 'padding-right', 'padding-bottom', 'padding-left', 'font-style', 'font-variant', 'font-weight', 'font-stretch',
  'font-size', 'line-height', 'font-family', 'letter-spacing', 'word-spacing', 'text-transform', 'text-indent', 'tab-size'];

function caretLeft(field: HTMLTextAreaElement, index: number) {
  const style = getComputedStyle(field);
  const mirror = document.createElement('div');
  for (const name of mirrored) mirror.style.setProperty(name, style.getPropertyValue(name));
  Object.assign(mirror.style, { position: 'absolute', visibility: 'hidden', top: '0', left: '-9999px', whiteSpace: 'pre-wrap', overflowWrap: 'break-word' });
  mirror.textContent = field.value.slice(0, index);
  const mark = document.createElement('span');
  mark.textContent = field.value.slice(index, index + 1) || '@';
  mirror.append(mark);
  document.body.append(mirror);
  const left = mark.offsetLeft;
  mirror.remove();
  return left;
}

export function ChatMentionChoices({ menu, profile }: { menu: ReturnType<typeof useChatMentions>; profile?: Profile }) {
  const box = useRef<HTMLDivElement>(null);
  const [place, setPlace] = useState<{ left: number; bottom: number }>();
  const names = menu.candidates.map(target => target.label).join('\n');
  useLayoutEffect(() => {
    const field = menu.input.current, element = box.current, region = element?.offsetParent;
    if (!field || !element || !(region instanceof HTMLElement) || menu.anchor < 0) return;
    const at = caretLeft(field, menu.anchor);
    const fieldBox = field.getBoundingClientRect(), regionBox = region.getBoundingClientRect();
    const left = fieldBox.left - regionBox.left + at - 12;
    const top = (field.closest('.message-composer') ?? field).getBoundingClientRect().top - regionBox.top;
    setPlace({ left: Math.round(Math.max(0, Math.min(left, regionBox.width - element.offsetWidth))), bottom: Math.round(regionBox.height - top + 8) });
  }, [menu.input, menu.anchor, names]);
  if (!menu.candidates.length) return null;
  return (
    <div ref={box} className="mention-menu" role="group" aria-label="Mention suggestions"
      style={place ? { left: place.left, bottom: place.bottom } : { visibility: 'hidden' }}>
      {menu.candidates.map((target, index) => {
        const detail = !target.gadget ? 'Agent' : target.gadget.scope === 'family' ? 'Group gadget' : 'Your gadget';
        return (
          <button key={target.gadget ? `${target.gadget.scope}:${target.gadget.pairingId}` : 'agent'} type="button"
            className="mention-choice" data-active={index === menu.current || undefined}
            aria-label={`Mention ${target.label}, ${detail}`}
            onMouseDown={event => event.preventDefault()}
            onClick={() => menu.choose(target)}>
            <span className="mention-choice-icon" aria-hidden="true">
              {target.gadget ? <Waypoints strokeWidth={1.5} /> : <PersonalAgentAvatar profile={profile} size="sm" />}
            </span>
            <span className="mention-choice-name">{target.label}</span>
            <span className="mention-choice-detail">{detail}</span>
          </button>
        );
      })}
    </div>
  );
}
