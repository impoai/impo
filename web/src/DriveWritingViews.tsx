import { useEffect, useRef, useState } from "react";
import { TextArea } from "@astryxdesign/core/TextArea";
import { MessageCircle, Sparkles } from "lucide-react";
import { useNavigate } from "react-router";
import type { DriveVersion } from "./api/drive";
import type { DriveWritingStore } from "./api/drive-writing-store";
import type { DriveChatDraft, DriveFileReference } from "./drive-chat";
import {
  discardDriveDraft, driveDraftDue, driveDraftInterval, driveTextBytes, driveTextHash, driveTextSize, driveUnsaved,
  finishDriveDraft, keepDriveDraft, validDriveText, writeInProgress, type DriveEditorSeed, type DriveWriting,
} from "./drive-writing";
import { useActiveOwner, useOpenGroupWork } from "./FamilyContext";
import { mainChatPreview } from "./main-chat-preview";
import { t } from "./i18n/runtime";
import { personalAgentName } from "./personal-agent";
import { useProfile, useSession } from "./session";
import { Button, ConfirmDialog, Dialog, DialogBody, DialogFooter, DialogHeader, ErrorNotice, HStack, VStack } from "./ui";

export function useDriveChatDraft(close: () => void) {
  const navigate = useNavigate();
  const { api } = useSession();
  const profile = useProfile().data;
  const { locked } = useOpenGroupWork();
  const { spaces } = useActiveOwner();
  const name = personalAgentName();
  return {
    ask: t("driveWriting.askAgent", { name }),
    comment: !!api.owner && !locked && mainChatPreview(profile, spaces.families[api.owner.toLowerCase()] ?? {}),
    open(file: DriveFileReference, toAgent: boolean, quote?: string) {
      const driveDraft: DriveChatDraft = { file, toAgent, quote, scope: api.scope };
      close();
      navigate("/", { state: { driveDraft } });
    },
  };
}

const anotherWriter = (version?: DriveVersion) => version?.impo ? personalAgentName() :
  version?.author && !version.author.self ? version.author.name || undefined : undefined;

export function driveWritingRow(entry: DriveWriting | undefined, store?: DriveWritingStore) {
  if (!entry) return;
  if (entry.refused) return t("driveWriting.notSaved");
  if (entry.pending) return t(store?.isSending(entry) ? "driveWriting.saving" : "driveWriting.savedHere");
  if (entry.draft !== undefined) return t("driveWriting.unfinished");
  if (entry.recreated && entry.saved) return t("driveWriting.savedAsNewShort");
  if (entry.saved?.version.merged) return t("driveWriting.combined");
}

export function DriveWriteStatus({ entry, store, versions = [], edit }: {
  entry: DriveWriting; store: DriveWritingStore; versions?: DriveVersion[]; edit: () => void;
}) {
  const [discarding, setDiscarding] = useState(false);
  const [error, setError] = useState<unknown>();
  const [retrying, setRetrying] = useState(false);
  const version = entry.saved?.version;
  const merge = version?.merged;
  const busy = store.isSending(entry);
  const author = anotherWriter(versions.find((candidate) => candidate.id === version?.baseVersionId));
  const conflict = entry.refused?.kind === "conflict";
  let message: string | undefined;
  let action: "retry" | "continue" | "replace" | undefined;
  if (entry.refused) {
    message = conflict ? t("driveWriting.conflict") :
      entry.refused.kind === "rejected" && entry.refused.message || t("driveWriting.failed");
    action = conflict ? "replace" : "retry";
  } else if (entry.draft !== undefined) {
    message = t("driveWriting.unfinishedNotice");
    action = "continue";
  } else if (entry.pending) {
    message = t(busy ? "driveWriting.saving" : "driveWriting.savedOffline");
    if (!busy) action = "retry";
  } else if (entry.recreated && entry.saved) {
    message = t("driveWriting.savedAsNew");
  } else if (merge) {
    message = merge.keptBoth > 0
      ? author ? t("driveWriting.sameLinesWith", { author, count: merge.keptBoth }) : t("driveWriting.sameLines", { count: merge.keptBoth })
      : author ? t("driveWriting.combinedWith", { author }) : t("driveWriting.combined");
  }
  async function retry() {
    setError(undefined);
    setRetrying(true);
    try { await store.retry(entry, conflict); }
    catch (cause) { setError(cause); }
    finally { setRetrying(false); }
  }
  if (!message) return null;
  return <VStack className="drive-writing-status" gap={2}>
    <HStack gap={2} vAlign="center" wrap="wrap">
      <small className="muted" role="status">{message}</small>
      {action && <Button label={t(action === "continue" ? "driveWriting.continue" : action === "replace" ? "driveWriting.useMyText" : "app.tryAgain")}
        variant="ghost" size="sm" isLoading={retrying} isDisabled={busy && action !== "continue"}
        onClick={action === "continue" ? edit : () => void retry()} />}
      {(entry.refused || entry.draft !== undefined) && <Button label={t("driveWriting.discard")} variant="ghost"
        size="sm" isDisabled={retrying} onClick={() => setDiscarding(true)} />}
    </HStack>
    {error != null && <ErrorNotice error={error} />}
    {discarding && <ConfirmDialog open onOpenChange={(open) => !open && setDiscarding(false)}
      label={t("driveWriting.discard")} title={t("driveWriting.discardText")} description={t("driveWriting.onlyHere")}
      action={() => store.change(entry, (current) => current && discardDriveDraft(current, !!current.refused))} />}
  </VStack>;
}

export function DriveEditor({ seed, store, current, close, chat }: {
  seed: DriveEditorSeed; store: DriveWritingStore; current?: DriveVersion; close: () => void;
  chat?: { ask: string; comment: boolean; open: (quote: string, toAgent: boolean, entry?: DriveWriting) => void };
}) {
  const [text, setText] = useState(seed.text);
  const [selection, setSelection] = useState("");
  const [discarding, setDiscarding] = useState(false);
  const [error, setError] = useState(false);
  const [finishing, setFinishing] = useState(false);
  const field = useRef<HTMLTextAreaElement>(null);
  const latest = useRef(seed.text);
  const lastText = useRef(seed.entry.draft ?? seed.text);
  const lastWrite = useRef(-Infinity);
  const trailing = useRef<ReturnType<typeof setTimeout>>(undefined);
  const settled = useRef(false);
  const submitting = useRef(false);
  useEffect(() => {
    const input = field.current;
    if (input) input.setSelectionRange(input.value.length, input.value.length);
  }, []);
  const fresh = !seed.entry.base && !driveUnsaved(seed.entry);
  const blank = fresh && !text.trim();
  const valid = blank || validDriveText(text);
  const changed = text !== seed.text || seed.entry.draft !== undefined;
  const newer = current && current.id !== seed.entry.base?.versionId && !current.author?.self;
  const writer = newer ? anotherWriter(current) : undefined;

  function keep() {
    clearTimeout(trailing.current);
    if (settled.current || submitting.current || lastText.current === latest.current) return;
    const value = latest.current;
    lastText.current = value;
    lastWrite.current = performance.now();
    void store.change(seed.entry, (entry) => keepDriveDraft(entry, seed, value)).catch(() => {
      if (lastText.current === value) lastText.current = seed.text;
      setError(true);
    });
  }
  useEffect(() => {
    const background = () => { if (document.visibilityState === "hidden") keep(); };
    document.addEventListener("visibilitychange", background);
    window.addEventListener("blur", keep);
    window.addEventListener("pagehide", keep);
    return () => {
      document.removeEventListener("visibilitychange", background);
      window.removeEventListener("blur", keep);
      window.removeEventListener("pagehide", keep);
      keep();
    };
  }, [seed, store]);

  async function finish(toChat?: { quote: string; toAgent: boolean }) {
    if (submitting.current || !valid) return;
    keep();
    submitting.current = true;
    setFinishing(true);
    setError(false);
    clearTimeout(trailing.current);
    try {
      const value = blank ? "" : latest.current;
      const hash = await driveTextHash(value);
      const committed = await store.change(seed.entry, (entry) => {
        if (!changed && entry?.draft === undefined && !entry?.refused) return entry;
        const previous = keepDriveDraft(entry, seed, value);
        return finishDriveDraft(previous, { id: crypto.randomUUID(), text: value }, hash);
      });
      settled.current = true;
      if (committed) store.send(committed);
      if (toChat && chat) chat.open(toChat.quote, toChat.toAgent, committed);
      else close();
    } catch { setError(true); }
    finally { submitting.current = false; setFinishing(false); }
  }

  function cancel() {
    if (submitting.current) return;
    if (changed || latest.current !== lastText.current) { setDiscarding(true); return; }
    if (lastWrite.current === -Infinity) { settled.current = true; close(); return; }
    setDiscarding(true);
  }

  return <Dialog isOpen onOpenChange={(open) => !open && cancel()} width="min(52rem, calc(100vw - var(--spacing-6)))" purpose="form">
    <DialogHeader title={seed.entry.name} onOpenChange={(open) => !open && cancel()} />
    <DialogBody className="drive-document">
      <VStack gap={2}>
        {!valid ? <small className="muted" role="status">{t(
          !text ? "driveWriting.emptyFile" : driveTextSize(text) > driveTextBytes ? "driveWriting.tooLong" : "driveWriting.failed",
        )}</small> : newer && <small className="muted" role="status">{writer
          ? t("driveWriting.newerBy", { author: writer }) : t("driveWriting.newer")}</small>}
        {error && <ErrorNotice error={t("driveWriting.deviceSaveFailed")} />}
        <TextArea ref={field} label={seed.entry.name} isLabelHidden rows={16} width="100%" hasAutoFocus
          autoComplete="off" value={text} isReadOnly={finishing}
          onSelect={() => {
            const input = field.current;
            setSelection(input ? input.value.slice(input.selectionStart, input.selectionEnd) : "");
          }}
          onChange={(value) => {
            latest.current = value;
            setText(value);
            setSelection("");
            const now = performance.now();
            if (driveDraftDue(lastWrite.current, now)) keep();
            else {
              clearTimeout(trailing.current);
              trailing.current = setTimeout(keep, Math.ceil(driveDraftInterval - (now - lastWrite.current)));
            }
          }} />
      </VStack>
      {discarding && <ConfirmDialog open onOpenChange={(open) => !open && setDiscarding(false)}
        title={t("driveWriting.discardChangesTitle")} label={t("driveWriting.discardChanges")}
        description={t("driveWriting.onlyHere")} action={async () => {
          settled.current = true;
          clearTimeout(trailing.current);
          try {
            await store.change(seed.entry, (entry) => entry && discardDriveDraft(entry, false));
            close();
          } catch (cause) { settled.current = false; throw cause; }
        }} />}
    </DialogBody>
    <DialogFooter wrap="wrap">
      {chat && selection.trim() && <>
        <Button label={chat.ask} icon={<Sparkles />} variant="ghost" isDisabled={!valid || finishing}
          onClick={() => void finish({ quote: selection, toAgent: true })} />
        {chat.comment && <Button label={t("driveWriting.comment")} icon={<MessageCircle />} variant="ghost" isDisabled={!valid || finishing}
          onClick={() => void finish({ quote: selection, toAgent: false })} />}
      </>}
      <Button label={t("settings.cancel")} variant="secondary" isDisabled={finishing} onClick={cancel} />
      <Button label={t("drive.done")} variant="primary" isDisabled={!valid} isLoading={finishing} onClick={() => void finish()} />
    </DialogFooter>
  </Dialog>;
}

export function driveEditorReference(item: { id: string; name: string; currentVersion?: DriveVersion }, entry?: DriveWriting) {
  return { itemId: entry?.itemId ?? item.id, name: item.name,
    ...(writeInProgress(entry) ? {} : { versionId: entry?.saved?.version.id ?? item.currentVersion?.id }) };
}
