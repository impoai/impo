import { useCallback, useEffect, useMemo, useRef, useState, type KeyboardEvent, type ReactNode } from "react";
import { Check, ChevronLeft } from "lucide-react";
import { t } from "./i18n/runtime";
import { Button, ConfirmDialog, Dialog, DialogBody, DialogHeader, HStack, TextInput, VStack } from "./ui";
import type { ImpoClient } from "./api/client";
import { ownerScope } from "./api/client";
import { chatDeliveryClient } from "./api/chat-delivery";
import { record, type DeliveredFile } from "./api/types";
import type { HistoryMessage } from "./timeline-rows";
import type { Attachment } from "./attachments";
import { composerFiles } from "./composer-files";
import { isComposerImage, type PreparedPreview } from "./composer-thumbnails";
import { loadDeliveredFile } from "./chat-image-actions";
import { parseVideo } from "./video-rules";
import { forwardableResult } from "./in-app-links";
import { messageWords } from "./MessageActionSurface";
import { callSession } from "./call-session";
import { gadgetOrigin } from "./gadget-conversation";
import { messageDriveFile } from "./drive-chat";
import { useActiveOwner, useFamilyOnly, useSpaceChoices, type SpaceChoice } from "./FamilyContext";
import { SpaceRowPicture } from "./SpacesPage";
import { drawnLook } from "./spaces";
import { matchesGroup } from "./wide-navigation";
import { personalAgentName } from "./personal-agent";
import {
  canDeleteSelected,
  copyAttachments,
  forwardAttachmentId,
  forwardComposerFiles,
  forwardOutgoing,
  forwardQuote,
  isSelectable,
  keepSelection,
  noForwardSelection,
  startSelection,
  toggleSelection,
  type CopiedAttachment,
  type ForwardEntry,
  type ForwardItem,
  type ForwardSelection,
} from "./forward-rules";

export interface ForwardDestination {
  owner: string | undefined;
  name: string;
}

export interface ForwardPick {
  id: string;
  entries: ForwardEntry[];
  source: string | undefined;
}

export interface ForwardDraft {
  quote: string;
  attachments: Attachment[];
  dropped: number;
}

export interface ForwardHost {
  selecting: boolean;
  selected: ReadonlySet<string>;
  me: string;
  start: (entry: ForwardEntry) => void;
  toggle: (entry: ForwardEntry) => void;
  open: (entries: ForwardEntry[]) => void;
  keep: (visible: ReadonlySet<string>) => void;
}

const drafts = new Map<string, ForwardDraft>();

export function keepForwardDraft(draft: ForwardDraft): string {
  const id = crypto.randomUUID();
  drafts.set(id, draft);
  return id;
}

export function takeForwardDraft(id: unknown): ForwardDraft | undefined {
  if (typeof id !== "string") return undefined;
  const draft = drafts.get(id);
  drafts.delete(id);
  return draft;
}

function messageFiles(message: Pick<HistoryMessage, "parts">): DeliveredFile[] {
  const seen = new Set<string>();
  return (message.parts ?? []).flatMap((part) => {
    const data = record(part.data);
    if (part.type !== "data-instant-file" || data?.schemaVersion !== 1 || typeof data.fileId !== "string" ||
        typeof data.name !== "string" || seen.has(data.fileId)) return [];
    seen.add(data.fileId);
    return [{
      ...data,
      mediaType: typeof data.mediaType === "string" ? data.mediaType : "",
      sizeBytes: typeof data.sizeBytes === "number" ? data.sizeBytes : 0,
    } as unknown as DeliveredFile];
  });
}

export function forwardEntry(message: HistoryMessage, names: { agent: string; me: string }, deletable: boolean): ForwardEntry {
  const origin = gadgetOrigin(message)?.origin;
  const isRecord = (message.role !== "user" && message.role !== "assistant") || !!message.gap || !!callSession(message) ||
    !!messageDriveFile(message.parts)?.change || origin === "event" || origin === "live_session";
  const accepted = !message.outgoing || message.outgoing.delivery.phase === "accepted";
  const finished = message.role !== "assistant" || (message.status === "completed" && !message.replyOpen);
  const placed = !message.placeholder && !message.unplaced && message.sequence > 0 && accepted && finished &&
    message.body !== "unavailable";
  const files = messageFiles(message);
  const author = message.role === "assistant" ? names.agent : message.author?.self === false ? message.author.name : names.me;
  const item: ForwardItem = {
    id: message.id,
    kind: isRecord ? { kind: "record" } : message.sticker ? { kind: "sticker", sticker: message.sticker }
      : !files.length && forwardableResult(message) ? { kind: "gameResult" } : { kind: "message" },
    text: message.sticker ? message.text : messageWords(message),
    author,
    attachmentIds: files.flatMap((file) => forwardAttachmentId(file.fileId) ?? []),
    fileNames: files.map((file) => file.name),
    placed,
  };
  return { item, sequence: message.sequence, files: files.filter((file) => !!forwardAttachmentId(file.fileId)), deletable };
}

async function composerAttachment(api: ImpoClient, copy: CopiedAttachment, source: DeliveredFile | undefined): Promise<Attachment> {
  const { attachment } = copy;
  const video = parseVideo(attachment.video);
  let bytes: Blob | undefined;
  let poster: PreparedPreview | undefined;
  if (video) {
    const shown = source?.preview;
    const blob = shown && await loadDeliveredFile(api, { fileId: shown.fileId }).catch(() => undefined);
    if (shown && blob) poster = { blob, width: shown.width, height: shown.height };
  } else if (source && isComposerImage({ name: attachment.name, type: attachment.mediaType })) {
    const shown = source.preview ? { fileId: source.preview.fileId } : source;
    bytes = await loadDeliveredFile(api, shown).catch(() => undefined);
  }
  const preview = attachment.preview ?? undefined;
  return {
    id: attachment.id,
    file: new File(bytes ? [bytes] : [], attachment.name, { type: attachment.mediaType }),
    previewId: preview?.fileId.startsWith("upload_") ? preview.fileId.slice("upload_".length) : crypto.randomUUID(),
    ...(preview ? { preview: { width: preview.width, height: preview.height } } : {}),
    status: "ready",
    copied: { mediaType: attachment.mediaType, sizeBytes: attachment.sizeBytes },
    ...(video ? { video } : {}),
    ...(poster ? { poster } : {}),
  };
}

export function useMessageForwarding({ account, source, me, openPersonal, sentHere, openDestination }: {
  account: ImpoClient;
  source: string | undefined;
  me: string;
  openPersonal: (draft: ForwardDraft) => void;
  sentHere: () => void;
  openDestination: (owner: string | undefined) => void;
}) {
  const [selection, setSelection] = useState<ForwardSelection>(noForwardSelection);
  const current = useRef(selection);
  const chosen = useRef(new Map<string, ForwardEntry>());
  const [full, setFull] = useState(false);
  const [pick, setPick] = useState<ForwardPick>();
  const [sending, setSending] = useState<string>();
  const [failed, setFailed] = useState<string>();
  const [notice, setNotice] = useState<ForwardDestination>();
  const [deleting, setDeleting] = useState(false);
  const mounted = useRef(true);
  useEffect(() => {
    mounted.current = true;
    return () => { mounted.current = false; };
  }, []);
  useEffect(() => {
    if (!notice) return;
    const timer = window.setTimeout(() => setNotice(undefined), 4000);
    return () => window.clearTimeout(timer);
  }, [notice]);
  useEffect(() => {
    if (!full) return;
    const timer = window.setTimeout(() => setFull(false), 3000);
    return () => window.clearTimeout(timer);
  }, [full]);
  const update = useCallback((next: ForwardSelection) => {
    current.current = next;
    setSelection(next);
  }, []);
  const start = useCallback((entry: ForwardEntry) => {
    chosen.current = new Map(isSelectable(entry.item) ? [[entry.item.id, entry]] : []);
    setFull(false);
    update(startSelection(entry.item));
  }, [update]);
  const toggle = useCallback((entry: ForwardEntry) => {
    const { selection: next, change } = toggleSelection(current.current, entry.item);
    if (change === "added") chosen.current.set(entry.item.id, entry);
    if (change === "removed") chosen.current.delete(entry.item.id);
    setFull(change === "full");
    if (next !== current.current) update(next);
  }, [update]);
  const cancel = useCallback(() => {
    chosen.current = new Map();
    setFull(false);
    if (current.current.active) update(noForwardSelection);
  }, [update]);
  const keep = useCallback((visible: ReadonlySet<string>) => {
    const next = keepSelection(current.current, visible);
    if (next === current.current) return;
    for (const id of chosen.current.keys()) if (!visible.has(id)) chosen.current.delete(id);
    update(next);
  }, [update]);
  const open = useCallback((entries: ForwardEntry[]) => {
    const ordered = entries.filter((entry) => isSelectable(entry.item)).sort((a, b) => a.sequence - b.sequence);
    if (!ordered.length) return;
    setFailed(undefined);
    setPick({ id: crypto.randomUUID().toLowerCase(), entries: ordered, source });
  }, [source]);
  const selectedEntries = () => current.current.ids.flatMap((id) => chosen.current.get(id) ?? []);
  const forwardSelected = () => open(selectedEntries());
  const canDelete = selection.active && canDeleteSelected(selection.ids, (id) => chosen.current.get(id)?.deletable === true);
  const deleteSelected = async (remove: (id: string) => Promise<void>) => {
    const ids = [...current.current.ids];
    if (!canDeleteSelected(ids, (id) => chosen.current.get(id)?.deletable === true)) return;
    setDeleting(true);
    try {
      for (const id of ids) await remove(id);
      cancel();
    } catch {
      throw new Error(t("conversationHistory.couldNotDelete"));
    } finally {
      if (mounted.current) setDeleting(false);
    }
  };
  const closePick = () => {
    if (!sending) setPick(undefined);
  };
  const send = async (chosenPick: ForwardPick, destination: ForwardDestination) => {
    if (sending) return;
    setSending(chosenPick.id);
    setFailed(undefined);
    const items = chosenPick.entries.map((entry) => entry.item);
    try {
      if (destination.owner) {
        const client = chatDeliveryClient(account, destination.owner);
        for (const message of forwardOutgoing(items, chosenPick.id)) {
          if (message.gameMessageId) {
            if (!chosenPick.source) throw new Error(t("content.linkNeedsUpdate"));
            await client.mutate("/mini-games/forward", {
              version: 1, clientMessageId: message.clientMessageId, sourceOwnerId: chosenPick.source, sourceMessageId: message.gameMessageId,
            });
            continue;
          }
          const ids = message.attachmentIds.length
            ? (await copyAttachments(client, message.attachmentIds, chosenPick.source)).map((copy) => copy.attachment.id)
            : [];
          await client.mutate("/family/main-chat/messages", message.sticker
            ? { clientMessageId: message.clientMessageId, sticker: message.sticker }
            : { clientMessageId: message.clientMessageId, text: message.text, ...(ids.length ? { attachmentIds: ids } : {}) });
        }
        if (!mounted.current) return;
        setNotice(destination);
        if ((destination.owner ?? "").toLowerCase() === (source ?? "").toLowerCase()) sentHere();
      } else {
        const existing = composerFiles.get(`${ownerScope(account.account)}:main`).length;
        const files = forwardComposerFiles(items, existing);
        const copies = files.ids.length ? await copyAttachments(chatDeliveryClient(account, undefined), files.ids, chosenPick.source) : [];
        const sources = new Map(chosenPick.entries.flatMap((entry) => entry.files)
          .flatMap((file) => { const id = forwardAttachmentId(file.fileId); return id ? [[id, file] as const] : []; }));
        const shownFrom = chatDeliveryClient(account, chosenPick.source);
        const attachments = await Promise.all(copies.map((copy) => composerAttachment(shownFrom, copy, sources.get(copy.sourceId.toLowerCase()))));
        const quote = forwardQuote(items, (author, text) => t("forward.line", { author, text }));
        if (!mounted.current) return;
        openPersonal({ quote, attachments, dropped: files.dropped });
      }
      setPick(undefined);
      cancel();
    } catch {
      if (mounted.current) setFailed(chosenPick.id);
    } finally {
      if (mounted.current) setSending(undefined);
    }
  };
  const selected = useMemo(() => new Set(selection.ids), [selection.ids]);
  const host = useMemo<ForwardHost>(() => ({ selecting: selection.active, selected, me, start, toggle, open, keep }),
    [selection.active, selected, me, start, toggle, open, keep]);
  return {
    host, selecting: selection.active, count: selection.ids.length, full, canDelete, deleting,
    cancel, forwardSelected, deleteSelected, pick, closePick, send, sending, failed, notice,
    dismissNotice: () => setNotice(undefined), openDestination,
  };
}

export type MessageForwarding = ReturnType<typeof useMessageForwarding>;

export function ForwardRowFrame({ mark, label, onToggle, children }: {
  mark?: { selectable: boolean; selected: boolean };
  label: string;
  onToggle: () => void;
  children: ReactNode;
}) {
  if (!mark) return <>{children}</>;
  const { selectable, selected } = mark;
  const keyDown = (event: KeyboardEvent<HTMLDivElement>) => {
    if (event.target !== event.currentTarget || (event.key !== " " && event.key !== "Enter")) return;
    event.preventDefault();
    if (!event.repeat) onToggle();
  };
  return (
    <div
      className="forward-row"
      data-selectable={selectable || undefined}
      role={selectable ? "checkbox" : undefined}
      aria-checked={selectable ? selected : undefined}
      aria-label={selectable ? label : undefined}
      tabIndex={selectable ? 0 : undefined}
      onClick={selectable ? onToggle : undefined}
      onKeyDown={selectable ? keyDown : undefined}
      onContextMenuCapture={(event) => event.preventDefault()}
      data-testid={selectable ? "chat-forward-row" : undefined}
    >
      <span className="forward-check" data-selected={selected || undefined} data-hidden={!selectable || undefined} aria-hidden="true">
        {selected && <Check strokeWidth={3} />}
      </span>
      <div className="forward-row-content" inert>{children}</div>
    </div>
  );
}

export function ForwardSelectionHeader({ forwarding }: { forwarding: MessageForwarding }) {
  return (
    <HStack className="forward-selection-header" gap={2} vAlign="center" data-testid="chat-forward-header">
      <Button label={t("settings.cancel")} variant="ghost" onClick={forwarding.cancel} data-testid="chat-forward-cancel" />
      <b className="grow forward-selection-count" role="status">{t("forward.selected", { count: forwarding.count })}</b>
    </HStack>
  );
}

export function ForwardSelectionBar({ forwarding, remove }: { forwarding: MessageForwarding; remove: (id: string) => Promise<void> }) {
  const [confirming, setConfirming] = useState(false);
  const count = forwarding.count;
  return (
    <VStack className="composer-region forward-selection-bar" gap={2} data-testid="chat-forward-bar">
      {forwarding.full && <p className="notice" role="status">{t("forward.limit")}</p>}
      <HStack gap={3} hAlign="center">
        <Button label={t("forward.forward")} variant="primary" isDisabled={!count || forwarding.deleting}
          onClick={forwarding.forwardSelected} data-testid="chat-forward-selected" />
        <Button label={t("ui.delete")} variant="destructive" isDisabled={!forwarding.canDelete || forwarding.deleting}
          onClick={() => setConfirming(true)} data-testid="chat-forward-delete" />
      </HStack>
      <ConfirmDialog open={confirming} onOpenChange={setConfirming}
        title={t("forward.deleteTitle", { count })} description={t("forward.deleteDetail")}
        action={() => forwarding.deleteSelected(remove)} />
    </VStack>
  );
}

export function ForwardNotice({ forwarding }: { forwarding: MessageForwarding }) {
  const notice = forwarding.notice;
  if (!notice) return null;
  return (
    <HStack className="notice" gap={2} wrap="wrap" vAlign="center" data-testid="chat-forward-notice">
      <p role="status">{t("forward.sentTo", { name: notice.name })}</p>
      <Button label={t("drive.open")} variant="ghost" size="sm" onClick={() => {
        forwarding.dismissNotice();
        forwarding.openDestination(notice.owner);
      }} />
    </HStack>
  );
}

function previewLine(item: ForwardItem): string {
  const words = item.text.split(/\s+/u).filter(Boolean).join(" ");
  return [words, item.fileNames.join(", ")].filter(Boolean).join(" · ");
}

function ForwardPreview({ items }: { items: ForwardItem[] }) {
  return (
    <VStack className="forward-preview" gap={1} data-testid="chat-forward-preview">
      {items.length > 1 && <small className="muted"><b>{t("forward.messages", { count: items.length })}</b></small>}
      {items.slice(0, 3).map((item) => (
        <span key={item.id} className="forward-preview-line" data-several={items.length > 1 || undefined}>
          {items.length > 1 ? t("forward.line", { author: item.author, text: previewLine(item) }) : previewLine(item)}
        </span>
      ))}
      {items.length > 3 && <span className="muted">…</span>}
    </VStack>
  );
}

function DestinationRow({ choice, title, detail, disabled, choose }: {
  choice: Pick<SpaceChoice, "look" | "owner">;
  title: string;
  detail?: string;
  disabled: boolean;
  choose: () => void;
}) {
  return (
    <Button variant="row" width="100%" label={title} aria-description={detail} isDisabled={disabled} onClick={choose}
      data-testid={`chat-forward-destination-${choice.owner ?? "personal"}`}>
      <HStack as="span" gap={3} vAlign="center" className="row-inner">
        <SpaceRowPicture choice={{ look: choice.look }} />
        <VStack as="span" className="space-row-lines grow" gap={0}>
          <span className="space-row-text">{title}</span>
          {detail && <small className="muted space-row-text">{detail}</small>}
        </VStack>
      </HStack>
    </Button>
  );
}

export function ForwardDialog({ forwarding }: { forwarding: MessageForwarding }) {
  return forwarding.pick ? <OpenForwardDialog key={forwarding.pick.id} forwarding={forwarding} pick={forwarding.pick} /> : null;
}

function OpenForwardDialog({ forwarding, pick }: { forwarding: MessageForwarding; pick: NonNullable<MessageForwarding["pick"]> }) {
  const choices = useSpaceChoices();
  const familyOnly = useFamilyOnly();
  const { spaces } = useActiveOwner();
  const [search, setSearch] = useState("");
  const [chosen, setChosen] = useState<ForwardDestination>();
  const agent = personalAgentName();
  const mine = t("forward.myImpo");
  const personal = choices.find((choice) => !choice.owner) ?? { owner: undefined, look: drawnLook(undefined, spaces, {}) };
  const showsMine = !familyOnly && matchesGroup(search, mine, personal.look);
  const groups = choices.filter((choice) => choice.owner && matchesGroup(search, choice.title, choice.look));
  const sending = forwarding.sending === pick.id;
  const failed = forwarding.failed === pick.id;
  const close = (open: boolean) => { if (!open) forwarding.closePick(); };
  const chosenChoice = chosen && (chosen.owner ? choices.find((choice) => choice.owner === chosen.owner) : personal);
  return (
    <Dialog isOpen onOpenChange={close} purpose="form" data-testid="chat-forward-dialog">
      <DialogHeader title={t("forward.to")} onOpenChange={close} />
      {chosen ? (
        <DialogBody gap={3}>
          <HStack gap={2} vAlign="center">
            <Button label={t("ui.back")} icon={<ChevronLeft />} isIconOnly variant="ghost" isDisabled={sending}
              onClick={() => setChosen(undefined)} data-testid="chat-forward-back" />
            {chosenChoice && <SpaceRowPicture choice={{ look: chosenChoice.look }} />}
            <b className="grow">{chosen.name}</b>
          </HStack>
          <ForwardPreview items={pick.entries.map((entry) => entry.item)} />
          {failed && <small role="alert" className="reply-notice" data-testid="chat-forward-failed">{t("forward.failed")}</small>}
          <HStack hAlign="end">
            <Button
              variant="primary"
              isLoading={sending}
              label={sending ? (chosen.owner ? t("forward.forwarding") : t("sharePage.opening"))
                : chosen.owner ? t("groupInvite.send") : t("forward.continueInMyImpo")}
              onClick={() => void forwarding.send(pick, chosen)}
              data-testid="chat-forward-send"
            />
          </HStack>
        </DialogBody>
      ) : (
        <DialogBody gap={2}>
          <TextInput label={t("spacesPage.searchGroups")} placeholder={t("spacesPage.searchGroups")} isLabelHidden hasClear
            width="100%" value={search} onChange={setSearch} />
          {showsMine && <DestinationRow choice={personal} title={mine} detail={t("forward.justYouAnd", { agent })} disabled={false}
            choose={() => setChosen({ owner: undefined, name: mine })} />}
          {groups.map((choice) => (
            <DestinationRow key={choice.owner} choice={choice} title={choice.title}
              detail={choice.inviteRequired ? t("groupWork.inviteRequired") : undefined} disabled={!!choice.inviteRequired}
              choose={() => setChosen({ owner: choice.owner, name: choice.title })} />
          ))}
        </DialogBody>
      )}
    </Dialog>
  );
}
