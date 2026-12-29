import { createContext, useContext, useMemo, useRef, useState, type MouseEvent, type ReactNode, type SyntheticEvent } from "react";
import { messageFold } from "./message-fold";
import { messageLinks, safeMessageHref } from "./message-links";
import { quotePreview, splitQuotedDraft } from "./quoted-draft";
import { mentionRanges } from "../../contracts/main-chat-mentions";
import { t } from "./i18n/runtime";
import { Button, Dialog, DialogBody, DialogFooter, DialogHeader, ErrorNotice } from "./ui";

export const MessageURLAction = createContext<((url: string) => boolean) | undefined>(undefined);

const LONG_PRESS_MS = 450;

function useMessageLinkPress() {
  const pressed = useRef(0);
  return {
    onTouchStart: () => { pressed.current = Date.now(); },
    ignore: (event: MouseEvent<HTMLAnchorElement>) => {
      const selected = window.getSelection();
      const longPress = event.detail !== 0 && pressed.current > 0 && Date.now() - pressed.current >= LONG_PRESS_MS;
      pressed.current = 0;
      return longPress || !!(selected && !selected.isCollapsed && event.currentTarget.closest("[data-message-context-menu]")?.contains(selected.anchorNode));
    },
  };
}

export function MessagePhoneLink({ href, children }: { href: string; children: string }) {
  const press = useMessageLinkPress();
  const [open, setOpen] = useState(false);
  const [error, setError] = useState(false);
  async function copy() {
    try {
      await navigator.clipboard.writeText(children);
      setOpen(false);
    } catch {
      setError(true);
    }
  }
  return <>
    <a href={href} draggable={false} aria-haspopup="dialog" data-message-link="phone"
      onTouchStart={press.onTouchStart} onAuxClick={(event) => event.preventDefault()}
      onClick={(event) => {
        event.preventDefault();
        if (press.ignore(event)) return;
        setError(false);
        setOpen(true);
      }}>{children}</a>
    {open && <Dialog isOpen width={360} onOpenChange={setOpen}>
      <DialogHeader title={children} onOpenChange={setOpen} />
      {error && <ErrorNotice error={t("content.tryCopyingAgain")} />}
      <DialogFooter>
        <Button label={t("messageText.copyNumber")} variant="secondary" onClick={() => void copy()} />
        <Button label={t("messageText.call")} variant="primary" href={href} onClick={() => setOpen(false)} />
      </DialogFooter>
    </Dialog>}
  </>;
}

export function messageTextParts(text: string): { quote: string | null; body: string } {
  const { quote, body } = splitQuotedDraft(text);
  return quote !== null && body.trim() ? { quote, body } : { quote: null, body: text };
}

export function LinkedText({ text, phonesOnly = false, mentions = [], linksEnd = text.length }: { text: string; phonesOnly?: boolean; mentions?: readonly string[]; linksEnd?: number }) {
  const press = useMessageLinkPress();
  const openURL = useContext(MessageURLAction);
  const nodes: ReactNode[] = [];
  const marked = mentions.length ? mentionRanges(text, mentions) : [];
  const plain = (from: number, to: number) => {
    let next = from;
    for (const range of marked) {
      if (range.start < next || range.end > to) continue;
      if (range.start > next) nodes.push(text.slice(next, range.start));
      nodes.push(<strong key={`mention-${range.start}`} className="message-mention">{text.slice(range.start, range.end)}</strong>);
      next = range.end;
    }
    if (next < to) nodes.push(text.slice(next, to));
  };
  let at = 0;
  for (const link of messageLinks(text)) {
    if (link.end > linksEnd || (phonesOnly && link.kind !== "phone")) continue;
    const href = safeMessageHref(link.href);
    if (!href) continue;
    if (link.start > at) plain(at, link.start);
    const web = link.kind === "url";
    nodes.push(link.kind === "phone" ? <MessagePhoneLink key={link.start} href={href}>{link.text}</MessagePhoneLink> : (
      <a
        key={link.start}
        href={href}
        target={web ? "_blank" : undefined}
        rel="noopener noreferrer"
        draggable={false}
        data-message-link={link.kind}
        onTouchStart={press.onTouchStart}
        onClick={(event: MouseEvent<HTMLAnchorElement>) => {
          if (press.ignore(event)) event.preventDefault();
          else if (web && !event.defaultPrevented && !event.ctrlKey && !event.metaKey && !event.shiftKey && !event.altKey &&
              openURL?.(href)) event.preventDefault();
        }}
      >
        {link.text}
      </a>),
    );
    at = link.end;
  }
  if (at < text.length) plain(at, text.length);
  return <>{nodes}</>;
}

export function MessageText({ text, mentions }: { text: string; mentions?: readonly string[] }) {
  const { quote, body } = messageTextParts(text);
  const preview = useMemo(() => messageFold(body), [body]);
  const [showsAll, setShowsAll] = useState(false);
  return (
    <>
      <p className="user-text" dir="auto">
        <LinkedText text={preview ?? body} mentions={mentions} linksEnd={preview === null ? undefined : preview.length - 2} />
        {preview !== null && <button type="button" className="message-show-all" onClick={() => setShowsAll(true)}>{t("messageText.showAll")}</button>}
      </p>
      {showsAll && <FullMessage text={body} mentions={mentions} close={() => setShowsAll(false)} />}
      {quote !== null && <MessageQuote quote={quote} />}
    </>
  );
}

const keepInside = (event: SyntheticEvent) => event.stopPropagation();

function FullMessage({ text, mentions, close }: { text: string; mentions?: readonly string[]; close: () => void }) {
  const [copied, setCopied] = useState(false);
  const [error, setError] = useState(false);
  async function copy() {
    try {
      await navigator.clipboard.writeText(text);
      setCopied(true);
      setError(false);
    } catch {
      setError(true);
    }
  }
  const onOpenChange = (open: boolean) => { if (!open) close(); };
  return <Dialog isOpen width={640} maxHeight="90dvh" onOpenChange={onOpenChange} onContextMenu={keepInside} onPointerDown={keepInside}
    onTouchStart={keepInside} onKeyDown={keepInside}>
    <DialogHeader title={t("messageText.fullTitle")} onOpenChange={onOpenChange} />
    <DialogBody><p className="full-message-text" dir="auto"><LinkedText text={text} mentions={mentions} /></p></DialogBody>
    {error && <ErrorNotice error={t("content.tryCopyingAgain")} />}
    <DialogFooter>
      <Button label={t(copied ? "messageText.copied" : "messageText.copy")} variant="secondary" onClick={() => void copy()} />
    </DialogFooter>
  </Dialog>;
}

export function MessageQuote({ quote }: { quote: string }) {
  return <p className="message-quote" dir="auto">
    <span className="visually-hidden">{t("messageText.quoted")} </span><span className="message-quote-text">{quotePreview(quote)}</span>
  </p>;
}
