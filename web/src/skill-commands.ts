type Command = { command: string };

function firstCommand(text: string) {
  return /^\/\S*/u.exec(text)?.[0];
}

export function matchingSkillCommands<T extends Command>(text: string, caret: number | null, skills: readonly T[]) {
  const word = firstCommand(text);
  if (!word || word.length !== text.length || caret === null || caret < 1 || caret > word.length) return [];
  const prefix = word.toLowerCase();
  return skills.filter(({ command }) => command.toLowerCase().startsWith(prefix)).slice(0, 6);
}

export function insertSkillCommand(text: string, command: string) {
  const prefix = command + " ";
  const rest = text.slice(firstCommand(text)?.length ?? 0).replace(/^ /, "");
  return { text: prefix + rest, caret: prefix.length };
}

export function startsWithSkillCommand(text: string, skills: readonly Command[]) {
  const word = firstCommand(text)?.toLowerCase();
  return !!word && skills.some(({ command }) => command.toLowerCase() === word);
}
