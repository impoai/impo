/** A leading Markdown quote followed by an empty line; matches iOS QuotedDraft. */
export function splitQuotedDraft(draft: string): {
  prefix: string;
  quote: string | null;
  body: string;
} {
  const end = draft.indexOf("\n\n");
  const lines = draft.slice(0, end).split("\n");
  if (
    !draft.startsWith(">") ||
    end < 0 ||
    !lines.every((line) => line.startsWith(">"))
  )
    return { prefix: "", quote: null, body: draft };
  return {
    prefix: draft.slice(0, end + 2),
    quote: lines
      .map((line) => line.slice(line.startsWith("> ") ? 2 : 1))
      .join("\n"),
    body: draft.slice(end + 2),
  };
}

export function quotePreview(quote: string): string {
  return quote
    .split(/[\n\r\u000B\u000C\u0085\u2028\u2029]/)
    .map((line) =>
      line.replace(/^\s*(#{1,6}\s+|[-*+]\s+|\d+[.)]\s+|>\s?)+/, "").trim(),
    )
    .filter((line) => line && !/^(?:`{3,}|~{3,})/.test(line))
    .join(" ")
    .replace(/!?\[([^\]]*)\]\((?:[^()\n]|\([^()\n]*\))*\)|!?\[([^\]]*)\]\[[^\]]*\]/g,
      (_match, label: string | undefined, reference: string | undefined) => label ?? reference ?? "")
    .replace(/(\*\*\*|___|\*\*|__|~~|\*|_|`+)(?=\S)(.+?)(?<=\S)\1/g, "$2");
}
