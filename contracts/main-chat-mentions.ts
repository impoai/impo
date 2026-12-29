export const IMPO_AGENT_NAME = 'impo';

export const containsAgentMention = (text: string) => /(?:^|[^\p{L}\p{N}_@]|\p{Script=Han})@(?:impo|eno)(?![\p{Script=Latin}\p{N}_@-])/iu.test(text);

export function appendAgentMention(draft: string, name: string): string {
  const lines = draft.split('\n');
  const last = lines.at(-1)!;
  const trailing = /(?:^|[^\p{L}\p{N}_@]|\p{Script=Han})@([^\s@]*)$/u.exec(last)?.[1];
  if (lines.some(line => !line.startsWith('>') && containsAgentMention(line))) {
    return !last.startsWith('>') && /^(impo|eno)$/i.test(trailing ?? '') ? draft + ' ' : draft;
  }
  if (last.startsWith('>')) return `${draft}\n@${name} `;
  if (trailing === '') return `${draft.slice(0, -1)}@${name} `;
  const separator = draft && !/\s$/u.test(draft) ? ' ' : '';
  return `${draft}${separator}@${name} `;
}

export interface GadgetMentionTarget {
  pairingId: string;
  scope: 'personal' | 'family';
}

export interface MemberMention {
  userId: string;
  name: string;
}

export interface MentionRange {
  start: number;
  end: number;
  name: string;
}

const mentionFold = (value: string) => value.normalize('NFKD').replace(/\p{M}/gu, '').toLowerCase();
const mentionStart = /(?:[^\p{L}\p{N}_@]|\p{Script=Han})$/u;
const latinEnd = /[\p{Script=Latin}\p{N}_]$/u;
const latinNext = /^[\p{Script=Latin}\p{N}_]/u;

export function memberMentionChoices<T extends { name: string }>(members: readonly T[], query: string): T[] {
  const typed = mentionFold(query.trim());
  const named = members.filter(member => member.name.trim());
  if (!typed) return [...named];
  const starts = (member: T) => mentionFold(member.name).split(/\s+/u).some(word => word.startsWith(typed));
  return [...named.filter(starts), ...named.filter(member => !starts(member) && mentionFold(member.name).includes(typed))];
}

function mentionAt(text: string, at: number, name: string): boolean {
  if (!name || text[at] !== '@' || !text.startsWith(name, at + 1)) return false;
  if (at > 0 && !mentionStart.test(text.slice(0, at))) return false;
  return !latinEnd.test(name) || !latinNext.test(text.slice(at + 1 + name.length));
}

export function mentionRanges(text: string, names: readonly string[]): MentionRange[] {
  const ordered = [...new Set(names.filter(name => name.trim()))].sort((a, b) => b.length - a.length);
  const ranges: MentionRange[] = [];
  for (let at = text.indexOf('@'); at >= 0; at = text.indexOf('@', at + 1)) {
    const name = ordered.find(candidate => mentionAt(text, at, candidate));
    if (!name) continue;
    ranges.push({ start: at, end: at + 1 + name.length, name });
    at += name.length;
  }
  return ranges;
}

export function sentMentions(text: string, picked: readonly MemberMention[]): string[] {
  const body = text.split('\n').filter(line => !line.startsWith('>')).join('\n');
  const found = new Set(mentionRanges(body, picked.map(person => person.name)).map(range => range.name));
  return [...new Set(picked.filter(person => found.has(person.name)).map(person => person.userId))];
}
