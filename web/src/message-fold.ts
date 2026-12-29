const maxLines = 20;
const maxCharacters = 1000;
const shownRows = 12;
const rowWidth = 36;
const lineBreak = /^(?:\r\n|[\n\r\v\f\x85\u2028\u2029])$/;
const graphemes = new Intl.Segmenter(undefined, { granularity: "grapheme" });

export function messageFold(text: string): string | null {
  if (text.length <= maxLines) return null;
  let lines = 1, characters = 0, row = 1, column = 0, cut = -1;
  for (const { segment, index } of graphemes.segment(text)) {
    characters++;
    if (lineBreak.test(segment)) {
      lines++;
      row++;
      column = 0;
    } else {
      const width = segment.codePointAt(0)! >= 0x1100 ? 2 : 1;
      if (column + width > rowWidth) { row++; column = 0; }
      column += width;
    }
    if (cut < 0 && row > shownRows) cut = index;
    if (lines > maxLines || characters > maxCharacters) return cut < 0 ? null : `${text.slice(0, cut).trimEnd()}…`;
  }
  return null;
}
