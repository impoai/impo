import type { Link, Nodes, Parent, PhrasingContent, Root, RootContent } from "mdast";
import { replyAddresses } from "./message-links";

function splitAddress(node: Link, source: string): PhrasingContent[] {
  const label = node.children[0];
  const start = node.position?.start.offset;
  if (node.children.length !== 1 || label?.type !== "text" || label.value !== node.url || !/[^!-~]/.test(label.value)) return [node];
  if (start !== undefined && (source[start] === "[" || source[start] === "<")) return [node];
  const text = label.value;
  const links = replyAddresses(text);
  if (links[0]?.start !== 0 || links[0].end === text.length) return [node];
  const parts: PhrasingContent[] = [];
  let offset = 0;
  for (const link of links) {
    if (offset < link.start) parts.push({ type: "text", value: text.slice(offset, link.start) });
    parts.push({ type: "link", url: link.href, children: [{ type: "text", value: link.text }] });
    offset = link.end;
  }
  if (offset < text.length) parts.push({ type: "text", value: text.slice(offset) });
  return parts;
}

export function remarkReplyAddresses() {
  return (tree: Root, file: { toString(): string }) => {
    const source = String(file);
    const visit = (node: Nodes) => {
      if (!("children" in node)) return;
      const parent = node as Parent;
      parent.children = parent.children.flatMap((child): RootContent[] => {
        if (child.type === "link") return splitAddress(child, source);
        visit(child);
        return [child];
      });
    };
    visit(tree);
  };
}
