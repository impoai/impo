import type { Nodes, PhrasingContent, Root, Text } from "mdast";
import { messageLinks } from "./message-links";

export const isPhoneHref = (url?: string): url is string => /^tel:\+?[0-9]{7,15}$/.test(url ?? "");

function phoneLinks(node: Text): PhrasingContent[] {
  const links = messageLinks(node.value).filter((link) => link.kind === "phone");
  if (!links.length) return [node];
  const parts: PhrasingContent[] = [];
  let offset = 0;
  for (const link of links) {
    if (offset < link.start) parts.push({ type: "text", value: node.value.slice(offset, link.start) });
    parts.push({
      type: "link", url: link.href, children: [{ type: "text", value: link.text }],
      data: { hProperties: { dataMessagePhone: "true" } },
    });
    offset = link.end;
  }
  if (offset < node.value.length) parts.push({ type: "text", value: node.value.slice(offset) });
  return parts;
}

export function remarkReplyPhoneLinks() {
  const visit = (node: Nodes) => {
    switch (node.type) {
      case "link":
      case "linkReference":
        return;
      case "paragraph":
      case "heading":
      case "tableCell":
      case "strong":
      case "emphasis":
      case "delete":
        node.children = node.children.flatMap((child) => {
          if (child.type === "text") return phoneLinks(child);
          visit(child);
          return [child];
        });
        return;
      default:
        if ("children" in node) node.children.forEach(visit);
    }
  };
  return (tree: Root) => visit(tree);
}
