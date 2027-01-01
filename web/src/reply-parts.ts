import { defaultUrlTransform } from "react-markdown";
import type {
  Blockquote,
  List,
  Nodes,
  Paragraph,
  Parent,
  PhrasingContent,
  Root,
  RootContent,
} from "mdast";
import type { Message } from "./api/types";
import { taskResultLink } from "./api/task-result";
import { widgetFromBlock } from "./api/generated-ui";
import { isFamilyLinkAddress, parseFamilyLink } from "./family-places";
import { isRewindLinkAddress } from "./rewind-link";
import { parseDriveLink } from "./drive-link";

// Reply parts: copy blocks and reply links (contracts/reply-parts.md).
const REPLY_URL = "ai.impo://reply";

export const isReplyLink = (url: unknown) =>
  typeof url === "string" && url.trim().toLowerCase() === REPLY_URL;

/** react-markdown's sanitizer drops unknown schemes; keep reply, trail and Family photo links so they can render. */
export const markdownURL = (url: string) =>
  isReplyLink(url)
    ? REPLY_URL
    : isFamilyLinkAddress(url) || isRewindLinkAddress(url) || parseDriveLink(url)
      ? url.trim()
      : defaultUrlTransform(url);

function inlineText(nodes: PhrasingContent[]): string {
  return nodes
    .map((node) => {
      switch (node.type) {
        case "text":
        case "inlineCode":
        case "inlineMath":
          return node.value;
        case "break":
          return "\n";
        case "image":
          return node.alt || "";
        case "link":
        case "emphasis":
        case "strong":
        case "delete":
          return inlineText(node.children);
        default:
          return "";
      }
    })
    .join("");
}

function blockText(node: RootContent): string {
  switch (node.type) {
    case "paragraph":
    case "heading":
      return inlineText(node.children);
    case "code":
    case "math":
      return node.value;
    case "blockquote":
      return blocksText(node.children);
    case "list":
      return node.children
        .map((item, index) => {
          const marker = node.ordered ? `${(node.start ?? 1) + index}. ` : "- ";
          return (
            marker + item.children.map(blockText).filter(Boolean).join("\n")
          );
        })
        .join("\n");
    case "table":
      return node.children
        .map((row) =>
          row.children.map((cell) => inlineText(cell.children)).join("\t"),
        )
        .join("\n");
    default:
      return "";
  }
}

const blocksText = (nodes: RootContent[]) =>
  nodes
    .map(blockText)
    .filter((text) => text.trim())
    .join("\n\n");

/** A blockquote's readable text: no Markdown, no `>`, paragraphs one blank line apart. */
export const blockquoteText = (quote: Blockquote) => blocksText(quote.children);

/** The labels of a list made only of reply links, or undefined for any other list. */
export function replyChipLabels(list: List): string[] | undefined {
  const labels: string[] = [];
  for (const item of list.children) {
    const [paragraph, ...rest] = item.children;
    if (rest.length || paragraph?.type !== "paragraph") return undefined;
    const content = paragraph.children.filter(
      (node) => node.type !== "text" || node.value.trim(),
    );
    const link = content[0];
    if (content.length !== 1 || link.type !== "link" || !isReplyLink(link.url))
      return undefined;
    const label = inlineText(link.children).trim();
    if (!label) return undefined;
    labels.push(label);
  }
  return labels.length ? labels : undefined;
}

/**
 * A paragraph that is only a trail or Family photo link with a label (contracts/reply-parts.md): the line the model
 * writes on its own. A link inside a sentence stays its label.
 */
export function familyCardLink(paragraph: Paragraph): { address: string; label: string } | undefined {
  const content = paragraph.children.filter(
    (node) => node.type !== "text" || node.value.trim(),
  );
  const link = content[0];
  if (content.length !== 1 || link.type !== "link" || !parseFamilyLink(link.url))
    return undefined;
  const label = inlineText(link.children).trim();
  return label ? { address: link.url.trim(), label } : undefined;
}

/**
 * Marks each trail or Family photo link alone on its line, at the top level or as the only content of an
 * unordered list item (iOS ReplyLayout), so the renderer draws its card there.
 */
function markFamilyCards(nodes: RootContent[]) {
  for (const node of nodes) {
    if (node.type === "paragraph") {
      const card = familyCardLink(node);
      if (card) properties(node, { dataFamilyLink: card.address, dataFamilyLabel: card.label });
    } else if (node.type === "list" && !node.ordered) {
      for (const item of node.children) {
        const [first, ...rest] = item.children;
        const card = !rest.length && first?.type === "paragraph" ? familyCardLink(first) : undefined;
        if (card) properties(item, { dataFamilyLink: card.address, dataFamilyLabel: card.label });
        else markFamilyCards(item.children.filter((child) => child.type === "list"));
      }
    }
  }
}

function properties(node: Nodes, values: Record<string, string>) {
  node.data = {
    ...node.data,
    hProperties: { ...node.data?.hProperties, ...values },
  };
}

/**
 * Marks reply parts for the renderer: each blockquote outside another one
 * carries its copy text, each reply link its label, and a trailing list of
 * reply links its chip labels. An `impo-widget` block this app cannot read
 * is removed, so it shows nothing (contracts/reply-parts.md, Widgets); a
 * readable one stays a code block that the renderer draws as the widget.
 */
export function remarkReplyParts() {
  return (tree: Root) => {
    const dropUnreadableWidgets = (node: Nodes) => {
      if (!("children" in node)) return;
      const parent = node as Parent;
      parent.children = parent.children.filter(
        (child) =>
          child.type !== "code" ||
          child.lang !== "impo-widget" ||
          !!widgetFromBlock(child.value.trim()),
      );
      for (const child of parent.children)
        dropUnreadableWidgets(child as Nodes);
    };
    dropUnreadableWidgets(tree);
    const visit = (node: Nodes, quoted: boolean) => {
      if (node.type === "blockquote" && !quoted)
        properties(node, { dataCopyText: blockquoteText(node) });
      if (node.type === "link" && isReplyLink(node.url))
        properties(node, { dataReplyLabel: inlineText(node.children).trim() });
      if (node.type === "link" && parseDriveLink(node.url))
        properties(node, { dataDriveLink: "true" });
      if ("children" in node)
        for (const child of (node as Parent).children)
          visit(child as Nodes, quoted || node.type === "blockquote");
    };
    visit(tree, false);
    markFamilyCards(tree.children);
    const last = tree.children.at(-1);
    const labels = last?.type === "list" ? replyChipLabels(last) : undefined;
    if (last && labels)
      properties(last, { dataReplyChips: JSON.stringify(labels) });
  };
}

type ReplyLinkSource = Pick<Message, "id" | "role" | "status" | "parts" | "body">;

const completedReply = (message: ReplyLinkSource) =>
  message.role === "assistant" && message.status === "completed" && !taskResultLink(message);

export const offersMainChatLinks = (message: ReplyLinkSource & Pick<Message, "author" | "text">) =>
  completedReply(message) && message.body !== "unavailable" && !!message.text && !message.author;

export function oneShotMessageId(
  messages: ReplyLinkSource[],
  running: boolean,
): string | undefined {
  if (running) return undefined;
  for (let i = messages.length - 1; i >= 0; i--)
    if (messages[i].role === "assistant")
      return completedReply(messages[i]) ? messages[i].id : undefined;
  return undefined;
}

/** The summary of a compiled widget block's JSON, or "" when it is unreadable. */
function widgetSummary(json: string): string {
  try {
    const summary = (JSON.parse(json) as { summary?: unknown }).summary;
    return typeof summary === "string" ? summary.trim() : "";
  } catch {
    return "";
  }
}

/**
 * The reply's Markdown for Copy and Share: each reply, trail and Family photo link
 * becomes its label and each widget its summary on its own line
 * (contracts/reply-parts.md, Widgets, Trail links and Family photo links).
 */
export function replyLinksAsLabels(text: string): string {
  let fence:
    | { marker: string; length: number; widget: string[] | undefined }
    | undefined;
  const lines: string[] = [];
  for (const line of text.split("\n")) {
    const marker = /^ {0,3}(`{3,}|~{3,})(.*)$/.exec(line);
    if (marker) {
      if (!fence) {
        const widget = marker[2].trim().toLowerCase() === "impo-widget";
        fence = {
          marker: marker[1][0],
          length: marker[1].length,
          widget: widget ? [] : undefined,
        };
        if (!widget) lines.push(line);
        continue;
      }
      if (
        marker[1][0] === fence.marker &&
        marker[1].length >= fence.length &&
        !marker[2].trim()
      ) {
        if (fence.widget) {
          const summary = widgetSummary(fence.widget.join("\n"));
          if (summary) lines.push(summary);
        } else lines.push(line);
        fence = undefined;
        continue;
      }
    }
    if (fence) {
      if (fence.widget) fence.widget.push(line);
      else lines.push(line);
      continue;
    }
    // Inline code keeps its text; links are replaced only between code spans.
    lines.push(
      line
        .split(/(`+[^`]*`+)/)
        .map((segment, index) =>
          index % 2
            ? segment
            : segment
                .replace(/!?\[([^[\]\n]+)\]\(ai\.impo:\/\/sticker\/made\/[0-9a-f]{24}\)/g, "$1")
                .replace(
                  /(?<!!)\[((?:[^[\]\\]|\\.)*)\]\(\s*<?ai\.impo:\/\/(?:reply|map|(?:family\/(?:trail|photos)|rewind|files)\/[^\s()<>]*)>?\s*\)/gi,
                  "$1",
                ),
        )
        .join(""),
    );
  }
  return lines.join("\n");
}
