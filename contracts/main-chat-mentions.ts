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
