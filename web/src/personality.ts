export function togglePersonalityChoice(text: string, sentence: string): string {
  if (!text.includes(sentence)) {
    return text + (text && !text.endsWith("\n") ? "\n" : "") + sentence;
  }
  return text.split("\n").flatMap((line) => {
    if (!line.includes(sentence)) return [line];
    const remaining = line.replaceAll(sentence, "");
    return remaining.trim() ? [remaining] : [];
  }).join("\n");
}
