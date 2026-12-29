import type { GadgetMentionTarget, MemberMention } from "../../contracts/main-chat-mentions";
import type { Gadget } from "./api/types";
import { readDriveFileReference, type DriveFileReference } from "./drive-chat";
import { keptMentions } from "./member-mentions";

const envelope = "\0impo-chat-draft:1:";

export interface DraftGadget {
  pairingId: string | null;
  label: string;
}

export interface ChatDraft {
  text: string;
  gadget?: DraftGadget;
  file?: DriveFileReference;
  fileAsk?: boolean;
  members?: MemberMention[];
}

export const chatDraftKey = (scope: string, key: string) => `impo:draft:${encodeURIComponent(scope)}:${key}`;

function readMembers(value: unknown): MemberMention[] | undefined {
  if (!Array.isArray(value)) return undefined;
  const members = value.flatMap((entry): MemberMention[] => {
    const { userId, name } = (entry ?? {}) as Record<string, unknown>;
    return typeof userId === "string" && userId && typeof name === "string" && name.trim() ? [{ userId, name }] : [];
  });
  return members.length ? members : undefined;
}

export function readChatDraft(value: string | null): ChatDraft {
  if (value?.startsWith(envelope)) {
    try {
      const draft = JSON.parse(value.slice(envelope.length)) as Partial<ChatDraft>;
      if (typeof draft?.text === "string") {
        const { gadget } = draft;
        const file = readDriveFileReference(draft.file);
        const members = readMembers(draft.members);
        const picked = members ? { members } : {};
        if (file) return { text: draft.text, file, ...(typeof draft.fileAsk === "boolean" ? { fileAsk: draft.fileAsk } : {}), ...picked };
        if (gadget && typeof gadget.label === "string" && gadget.label &&
            (gadget.pairingId === null || (typeof gadget.pairingId === "string" && gadget.pairingId))) {
          return { text: draft.text, gadget: { pairingId: gadget.pairingId, label: gadget.label }, ...picked };
        }
        return { text: draft.text, ...picked };
      }
    } catch {}
  }
  return { text: value ?? "" };
}

export function writeChatDraft(draft: ChatDraft, revision?: string): string {
  if (revision) return envelope + JSON.stringify({ ...draft, revision });
  return draft.gadget || draft.file || draft.members?.length || draft.text.startsWith(envelope) ? envelope + JSON.stringify(draft) : draft.text;
}

function gadgetMention(label: string, global = false) {
  const name = label.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
  return new RegExp(`(^|[^\\p{L}\\p{N}_@]|\\p{Script=Han})@${name}(?![\\p{L}\\p{N}_@-])`, global ? "gu" : "u");
}

function replaceGadgetMention(text: string, label: string, replacement: string): string {
  const mention = gadgetMention(label, true);
  return text.split("\n").map(line => line.startsWith(">") ? line :
    line.replace(mention, (_match, prefix: string) => prefix + replacement)).join("\n");
}

export function editChatDraft(draft: ChatDraft, text: string, gadget: DraftGadget | null | undefined = draft.gadget,
  member?: MemberMention): ChatDraft {
  if (gadget === null) gadget = undefined;
  const mention = gadget && gadgetMention(gadget.label);
  if (mention && !text.split("\n").some((line) => !line.startsWith(">") && mention.test(line))) gadget = undefined;
  const picked = member ? [...(draft.members ?? []).filter((person) => person.userId !== member.userId), member] : draft.members;
  const members = keptMentions(text, picked, draft.members);
  return draft.text === text && draft.gadget === gadget && draft.members === members ? draft :
    { text, gadget, ...(draft.file && !gadget ? { file: draft.file, fileAsk: draft.fileAsk } : {}), ...(members ? { members } : {}) };
}

export function appendHomeQuestion(draft: ChatDraft, question: string): ChatDraft {
  const separator = !draft.text.trim() ? "" : draft.text.endsWith("\n\n") ? "" : draft.text.endsWith("\n") ? "\n" : "\n\n";
  const text = draft.text.trim() ? draft.text + separator + question : question;
  const updated = editChatDraft(draft, text, null);
  return updated.file ? { ...updated, fileAsk: true } : updated;
}

export function reconcileDraftGadget(draft: ChatDraft, gadgets: readonly Pick<Gadget, "pairingId" | "name">[] | undefined): ChatDraft {
  draft = editChatDraft(draft, draft.text);
  const selected = draft.gadget;
  if (!selected?.pairingId || !gadgets) return draft;
  const gadget = gadgets.find(({ pairingId }) => pairingId === selected.pairingId);
  if (!gadget) return { text: draft.text, gadget: { label: selected.label, pairingId: null }, ...(draft.members ? { members: draft.members } : {}) };
  if (gadget.name === selected.label) return draft;
  return editChatDraft(draft, replaceGadgetMention(draft.text, selected.label, `@${gadget.name}`),
    { pairingId: gadget.pairingId, label: gadget.name });
}

export function draftDestination(draft: ChatDraft, verified: boolean, scope: GadgetMentionTarget["scope"]):
  { kind: "default" | "checking" | "missing" } | { kind: "gadget"; target: GadgetMentionTarget } {
  if (!draft.gadget) return { kind: "default" };
  if (draft.gadget.pairingId === null) return { kind: "missing" };
  if (!verified) return { kind: "checking" };
  return { kind: "gadget", target: { pairingId: draft.gadget.pairingId, scope } };
}
