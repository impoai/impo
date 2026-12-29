import { useMessageFileAccess } from "./message-sync-view";
import { copyDeliveredImage, loadDeliveredFile, saveDeliveredFile, shareDeliveredImage } from "./chat-image-actions";
import { chatAttachmentPart, deliveredFileNames, deliveredImages, deliveredMedia, isDeliveredVideo } from "./delivered-images";
import { SessionContext } from "./session";
import { t } from "./i18n/runtime";
import { useCallback, useContext, useEffect, useMemo, useRef, useState, useSyncExternalStore, type MouseEvent as ReactMouseEvent, type ReactNode } from "react";
import type { NavigateFunction } from "react-router";
import { CaseSensitive, CircleCheck, Copy, Download, Flag, Folder, Maximize, Quote, Send, Share, Sparkles, TextCursor, Trash2 } from "lucide-react";
import { LazyContextMenu } from "./LazyContextMenu";
import { ChatFileCardActions } from "./ChatFileCard";
import { ImageActionProgress } from "./DeliveredImageGallery";
import { DriveLinkAction } from "./content";
import { driveItemLocation, driveLinksInMessage, parseDriveLink, type DriveLink } from "./drive-link";
import { driveReadDenied } from "./drive-queries";
import { DriveReplyTarget } from "./DriveReplyTarget";
import { driveTitle } from "./drive-text";
import { replyLinksAsLabels } from "./reply-parts";
import { messageTextParts } from "./MessageText";
import { ApiError } from "./api/client";
import { driveUploadId, findDriveFile } from "./api/drive";
import type { DeliveredFile, Message } from "./api/types";
import { usePageWork } from "./page-activity";
import { shareOrCopy } from "./share-or-copy";
import { Button, Dialog, DialogBody, DialogHeader, HStack } from "./ui";
import { useImageCode } from "./image-code-scanner";
import { useImageCodeOpener } from "./ImageCodeDialog";
import { stickerStore } from "./sticker-store";
import { stickerMenuItem } from "./Stickers";
import { voiceWords } from "./voice-message";

export function messageWords(message: Pick<Message, "role" | "text" | "parts">): string {
  if (!voiceWords(message).trim()) return "";
  const text = message.role === "assistant" ? replyLinksAsLabels(message.text) : messageTextParts(message.text).body;
  return text.trim() ? text : "";
}

function selectionInside(element: HTMLElement): boolean {
  const selected = window.getSelection();
  return !!selected && !selected.isCollapsed && !!selected.anchorNode && !!selected.focusNode &&
    element.contains(selected.anchorNode) && element.contains(selected.focusNode);
}

function afterMenu(surface: HTMLElement, run: () => void) {
  const sheet = document.activeElement?.closest("dialog[open]");
  if (!sheet || sheet.contains(surface)) {
    requestAnimationFrame(run);
    return;
  }
  const done = () => {
    window.clearTimeout(timer);
    sheet.removeEventListener("close", done);
    requestAnimationFrame(run);
  };
  const timer = window.setTimeout(done, 1500);
  sheet.addEventListener("close", done);
}

export function MessageActionSurface({ message, onReply, replyToAgent, askGroupAgent, onDelete, onForward, onSelectMessages, onReport, imageActions, onShowInFiles, voiceText, children }: {
  message: Pick<Message, "role" | "text" | "parts" | "sticker">;
  onReply?: (text: string, toAgent?: boolean) => void;
  replyToAgent?: boolean;
  askGroupAgent?: boolean;
  onDelete?: () => void;
  onForward?: () => void;
  onSelectMessages?: () => void;
  onReport?: () => void;
  imageActions?: boolean;
  onShowInFiles?: NavigateFunction;
  voiceText?: { open: boolean; toggle: () => void };
  children: ReactNode;
}) {
  const api = useContext(SessionContext)?.api;
  const guard = useMessageFileAccess();
  const surface = useRef<HTMLDivElement>(null);
  const pageWork = usePageWork();
  const pressedImage = useRef<string | undefined>(undefined);
  const action = useRef<AbortController | undefined>(undefined);
  const [openingImage, setOpeningImage] = useState<string>();
  const pressedBlock = useRef<Element | null>(null);
  const pressedFile = useRef<DriveLink>(undefined);
  const pressedAttachment = useRef<string>(undefined);
  const suppressTap = useRef(false);
  const selectOnClose = useRef(false);
  const endSelecting = useRef<() => void>(undefined);
  const [shareNotice, setShareNotice] = useState<"copied" | "failed">();
  const [menuFile, setMenuFile] = useState<DriveLink>();
  const [menuFiles, setMenuFiles] = useState<ReturnType<typeof driveLinksInMessage>>([]);
  const [choosingFile, setChoosingFile] = useState(false);
  const [menuAttachment, setMenuAttachment] = useState<DeliveredFile>();
  const [menuImage, setMenuImage] = useState<DeliveredFile>();
  const menuCode = useImageCode(menuImage?.fileId);
  const codes = useImageCodeOpener();
  const [downloadingFileId, setDownloadingFileId] = useState<string>();
  const [downloadFailure, setDownloadFailure] = useState<string>();
  const revealing = useRef<AbortController>(undefined);
  const [reveal, setReveal] = useState<{ fileId: string; status: "loading" | "unavailable" | "failed"; retryable?: boolean }>();
  const [driveRequest, setDriveRequest] = useState<{ link: DriveLink; showInFiles: boolean; attempt: number }>();
  const openFile = useCallback((link: DriveLink, showInFiles: boolean) => {
    revealing.current?.abort();
    setReveal(undefined);
    setDriveRequest((previous) => ({ link, showInFiles, attempt: (previous?.attempt ?? 0) + 1 }));
  }, []);
  const canActivate = useCallback((keyboard: boolean) =>
    (!suppressTap.current || keyboard) && !!surface.current && !selectionInside(surface.current), []);
  const tapFile = useCallback((link: DriveLink, keyboard: boolean) => {
    if (canActivate(keyboard)) openFile(link, false);
  }, [canActivate, openFile]);
  const closeFile = useCallback(() => setDriveRequest(undefined), []);
  const words = useMemo(() => messageWords(message), [message]);
  const text = useMemo(() => words || deliveredFileNames(message), [message, words]);
  const canSelect = !!words && !message.sticker && (!voiceText || voiceText.open);
  const stickers = useSyncExternalStore(stickerStore.subscribe, stickerStore.get);
  const stickerSaved = !!message.sticker && stickers.saved.some((sticker) => sticker.id === message.sticker);
  const images = useMemo(() => imageActions && !words ? deliveredImages(message) : [], [imageActions, message, words]);
  const videos = useMemo(() => imageActions && !words ? deliveredMedia(message).filter(isDeliveredVideo) : [], [imageActions, message, words]);
  const videoOnly = !images.length && videos.length > 0;
  const imageAction = async (share: boolean) => {
    const pressedVideo = share ? videos.find((video) => video.fileId === pressedAttachment.current) : undefined;
    const file = pressedVideo ?? images.find((image) => image.fileId === pressedImage.current) ?? images[0] ?? (share ? videos[0] : undefined);
    if (!api || !file || action.current) return;
    const controller = new AbortController();
    action.current = controller;
    setOpeningImage(file.fileId);
    setShareNotice(undefined);
    try {
      const original = loadDeliveredFile(api, file, controller.signal, guard(file.fileId));
      if (share) await shareDeliveredImage(await original, file.name, file.mediaType);
      else { await copyDeliveredImage(original); setShareNotice("copied"); }
    } catch { if (!controller.signal.aborted) setShareNotice("failed"); }
    finally { action.current = undefined; setOpeningImage(undefined); }
  };
  const downloadAttachment = async (file: DeliveredFile) => {
    if (!api || action.current) return;
    const controller = new AbortController();
    action.current = controller;
    setDownloadingFileId(file.fileId);
    setDownloadFailure(undefined);
    try {
      const blob = await loadDeliveredFile(api, file, controller.signal, guard(file.fileId));
      saveDeliveredFile(blob, file.name);
    } catch {
      if (!controller.signal.aborted && !api.controller.signal.aborted) setDownloadFailure(file.name);
    } finally {
      action.current = undefined;
      if (!controller.signal.aborted) setDownloadingFileId(undefined);
    }
  };
  const downloadImage = async (file: DeliveredFile) => {
    if (!api || action.current) return;
    const controller = new AbortController();
    action.current = controller;
    setOpeningImage(file.fileId);
    setDownloadFailure(undefined);
    try {
      saveDeliveredFile(await loadDeliveredFile(api, file, controller.signal, guard(file.fileId)), file.name);
    } catch {
      if (!controller.signal.aborted && !api.controller.signal.aborted) setDownloadFailure(file.name);
    } finally {
      action.current = undefined;
      setOpeningImage(undefined);
    }
  };
  const revealAttachment = async (fileId: string) => {
    if (!api || !onShowInFiles) return;
    const current = pageWork();
    if (!current()) return;
    revealing.current?.abort();
    const controller = new AbortController();
    revealing.current = controller;
    closeFile();
    setReveal({ fileId, status: "loading" });
    try {
      const detail = await findDriveFile(api, fileId, controller.signal);
      if (!current() || controller.signal.aborted || api.controller.signal.aborted) return;
      if (!detail) {
        setReveal({ fileId, status: "unavailable" });
        return;
      }
      setReveal(undefined);
      onShowInFiles(driveItemLocation(detail.item), { state: { drivePath: detail.path, fromDriveLink: true } });
    } catch (error) {
      if (!current() || controller.signal.aborted || api.controller.signal.aborted) return;
      if (driveReadDenied(error)) setReveal({ fileId, status: "unavailable" });
      else setReveal({ fileId, status: "failed", retryable: !(error instanceof ApiError) ||
        error.retryable || error.status === 408 || error.status === 429 });
    } finally {
      if (revealing.current === controller) {
        revealing.current = undefined;
        if (!current() || controller.signal.aborted || api.controller.signal.aborted) setReveal(undefined);
      }
    }
  };
  useEffect(() => () => endSelecting.current?.(), []);
  useEffect(() => () => {
    action.current?.abort();
    revealing.current?.abort();
  }, []);
  useEffect(() => {
    if (!shareNotice) return;
    const timer = window.setTimeout(() => setShareNotice(undefined), 3000);
    return () => window.clearTimeout(timer);
  }, [shareNotice]);
  if (!text && !voiceText && !onDelete && !onForward && !onSelectMessages && !onReport) return children;

  const selectInPlace = (block?: Element | null) => {
    const element = surface.current;
    const body = element?.querySelector(".message-body");
    const content = words ? body?.querySelector(".user-text, .markdown") : body;
    const selection = window.getSelection();
    if (!element || !content || !selection) return;
    endSelecting.current?.();
    element.dataset.selecting = "";
    element.focus({ preventScroll: true });
    const range = document.createRange();
    range.selectNodeContents(block && content.contains(block) ? block : content);
    selection.removeAllRanges();
    selection.addRange(range);
    const check = () => {
      const now = window.getSelection();
      if (now && !now.isCollapsed && now.rangeCount > 0 && now.getRangeAt(0).intersectsNode(element)) return;
      stop();
    };
    const stop = () => {
      delete element.dataset.selecting;
      document.removeEventListener("selectionchange", check);
      if (endSelecting.current === stop) endSelecting.current = undefined;
    };
    document.addEventListener("selectionchange", check);
    endSelecting.current = stop;
  };
  const copy = async () => {
    if (images.length && api) return await imageAction(false);
    try { await navigator.clipboard.writeText(text); }
    catch { if (surface.current) afterMenu(surface.current, selectInPlace); }
  };
  const share = async () => {
    if ((images.length || videos.length) && api) return await imageAction(true);
    setShareNotice(undefined);
    try {
      if (await shareOrCopy(navigator, { text }) === "copied") setShareNotice("copied");
    } catch {
      setShareNotice("failed");
    }
  };
  const rememberTarget = (target: EventTarget) => {
    const element = target instanceof Element ? target : null;
    pressedImage.current = element?.closest<HTMLElement>("[data-chat-image]")?.dataset.chatImage;
    pressedBlock.current = element?.closest("p, li, pre, blockquote, h1, h2, h3, h4, h5, h6, td, th") ?? null;
    pressedFile.current = parseDriveLink(element?.closest("[data-drive-link]")?.getAttribute("data-drive-link"));
    pressedAttachment.current = element?.closest<HTMLElement>("[data-chat-file]")?.dataset.chatFile;
  };
  const reply = (toAgent = false) => {
    const element = surface.current;
    if (!onReply || !element) return;
    if (toAgent) afterMenu(element, () => { if (element.isConnected) onReply(text, true); });
    else queueMicrotask(() => onReply(text));
  };
  return (<>
    <LazyContextMenu
      ref={surface}
      label={t("messageActionSurface.messageActions")}
      data-message-context-menu=""
      presentation="adaptive"
      tabIndex={0}
      onOpenChange={(open) => {
        if (open) {
          setMenuFile(pressedFile.current);
          setMenuFiles(!pressedFile.current && !pressedAttachment.current && surface.current
            ? driveLinksInMessage(surface.current) : []);
          const attachment = pressedAttachment.current;
          setMenuAttachment(attachment ? message.parts?.map(chatAttachmentPart).find((file) => file?.fileId === attachment) : undefined);
          const shownImages = imageActions ? deliveredImages(message) : [];
          setMenuImage(shownImages.find((image) => image.fileId === pressedImage.current) ?? (images.length ? images[0] : undefined));
          suppressTap.current = true;
          selectOnClose.current = false;
          if (endSelecting.current) {
            window.getSelection()?.removeAllRanges();
            endSelecting.current();
          }
          return;
        }
        if (!selectOnClose.current || !surface.current) return;
        selectOnClose.current = false;
        const block = pressedBlock.current;
        afterMenu(surface.current, () => selectInPlace(block));
      }}
      onPointerDownCapture={(event) => {
        if (!event.currentTarget.contains(event.target as Node)) return;
        suppressTap.current = false;
        rememberTarget(event.target);
      }}
      onContextMenuCapture={(event: ReactMouseEvent<HTMLDivElement>) => {
        if (!event.currentTarget.contains(event.target as Node) || selectionInside(event.currentTarget)) event.stopPropagation();
        else rememberTarget(event.target);
      }}
      onKeyDown={(event) => {
        const target = event.target;
        if (!(target instanceof Element) || (target !== event.currentTarget && !target.closest("[data-drive-link], [data-chat-file]")) ||
            selectionInside(event.currentTarget) ||
            (event.key !== "ContextMenu" && !(event.shiftKey && event.key === "F10"))) return;
        event.preventDefault();
        target.dispatchEvent(new MouseEvent("contextmenu", { bubbles: true, cancelable: true }));
      }}
      items={() => [
        ...(voiceText ? [{
          label: voiceText.open ? t("voiceMessage.hideText")
            : <><span aria-hidden="true">{t("composerHold.textMark")}</span><span className="visually-hidden">{t("voiceMessage.toText")}</span></>,
          icon: <CaseSensitive />, onClick: voiceText.toggle,
        }] : []),
        ...(onReply && text ? [{
          label: t("messageActionSurface.reply"), icon: <Quote />, onClick: () => reply(replyToAgent),
        }] : []),
        ...(onReply && askGroupAgent && text ? [{
          label: t("messageActionSurface.askImpo"),
          icon: <Sparkles />,
          onClick: () => reply(true),
        }] : []),
        ...(text && !videoOnly ? [{ label: t("messageActionSurface.copy"), icon: <Copy />, onClick: () => void copy() }] : []),
        ...(canSelect ? [{ label: t("messageActionSurface.selectText"), icon: <TextCursor />, onClick: () => { selectOnClose.current = true; } }] : []),
        ...(onForward ? [{ label: t("forward.forward"), icon: <Send />, onClick: () => { if (surface.current) afterMenu(surface.current, onForward); } }] : []),
        ...(text ? [{ label: t("messageActionSurface.share"), icon: <Share />, onClick: () => void share() }] : []),
        ...(message.sticker ? [stickerMenuItem(message.sticker, stickerSaved)] : []),
        ...(menuImage && api ? [{
          label: t("content.download"), icon: <Download />, onClick: () => void downloadImage(menuImage),
        }] : []),
        ...(menuImage && menuCode ? [{
          label: t("messageActionSurface.openQrCode"), icon: <Maximize />,
          onClick: () => { if (surface.current) afterMenu(surface.current, () => codes.open(menuCode)); },
        }] : []),
        ...(menuAttachment && api && onShowInFiles && driveUploadId(menuAttachment.fileId) ? [{
          label: t("drive.showInFiles"), icon: <Folder />, onClick: () => void revealAttachment(menuAttachment.fileId),
        }] : []),
        ...(menuFile ? [{
          label: t("drive.showInFiles"), icon: <Folder />, onClick: () => openFile(menuFile, true),
        }] : !menuAttachment && menuFiles.length ? [{
          label: t("drive.showInFiles"), icon: <Folder />,
          onClick: () => {
            if (menuFiles.length === 1) openFile(menuFiles[0].link, true);
            else if (surface.current) afterMenu(surface.current, () => setChoosingFile(true));
          },
        }] : []),
        ...(menuAttachment && api ? [{
          label: t("content.download"), icon: <Download />, onClick: () => void downloadAttachment(menuAttachment),
        }] : []),
        ...(onSelectMessages ? [{ label: t("forward.select"), icon: <CircleCheck />, onClick: onSelectMessages }] : []),
        ...(onReport ? [{ label: t("messageActionSurface.report"), icon: <Flag />, onClick: onReport }] : []),
        ...(onDelete ? [{ label: t("ui.delete"), icon: <Trash2 />, onClick: onDelete, variant: "destructive" as const }] : []),
      ]}
    >
      <DriveLinkAction.Provider value={tapFile}>
        <ChatFileCardActions.Provider value={{ canActivate, downloadingFileId }}>
          <ImageActionProgress.Provider value={openingImage}>{children}</ImageActionProgress.Provider>
        </ChatFileCardActions.Provider>
      </DriveLinkAction.Provider>
      {downloadFailure && <small role="alert" className="reply-notice">{t("drive.openFailed", { name: downloadFailure })}</small>}
      {shareNotice && (
        <small role="status" className="reply-notice">
          {shareNotice === "copied" ? t("content.copiedClipboard") : t(images.length ? "deliveredImageGallery.couldNotOpen" : "messageActionSurface.couldNotShare")}
        </small>
      )}
    </LazyContextMenu>
    {reveal?.status === "loading" && <small role="status" className="reply-notice">{t("settings.loading")}</small>}
    {reveal?.status === "unavailable" && <small role="alert" className="reply-notice">{t("drive.fileNotFound")}</small>}
    {reveal?.status === "failed" && <HStack gap={2} vAlign="center">
      <small role="alert" className="reply-notice">{t("drive.loadFailed")}</small>
      {reveal.retryable && <Button label={t("app.tryAgain")} variant="ghost" size="sm" onClick={() => void revealAttachment(reveal.fileId)} />}
    </HStack>}
    {choosingFile && <Dialog isOpen onOpenChange={setChoosingFile}>
      <DialogHeader title={t("drive.showInFiles")} onOpenChange={setChoosingFile} />
      <DialogBody gap={1}>{menuFiles.map(({ link, label }) => <Button key={link.itemId} label={label || driveTitle(!!api?.owner)}
        icon={<Folder />} variant="row" onClick={() => { setChoosingFile(false); openFile(link, true); }} />)}</DialogBody>
    </Dialog>}
    {driveRequest && <DriveReplyTarget key={driveRequest.attempt} link={driveRequest.link}
      showInFiles={driveRequest.showInFiles} close={closeFile} />}
    {codes.dialog}
  </>);
}
