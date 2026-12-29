import { t } from "./i18n/runtime";
import { usePageWork } from "./page-activity";
import { useRef, useState, type ReactNode } from "react";
import { useNavigate } from "react-router";
import { Globe, Link, MessageCircle } from "lucide-react";
import { Button, Dialog, DialogBody, DialogHeader, HStack, VStack } from "./ui";
import { Markdown } from "./content";
import { useSession } from "./session";
import { replyLinksAsLabels } from "./reply-parts";
import { SpaceMarkView, SpacePicture, useSpaceChoices, useSwitchSpace } from "./FamilyContext";
import { sameOwner } from "./family";
import { spaceRowLabel } from "./SpaceRowLines";

/** contracts/shares.md: one public link, as the share routes and `GET /shares` return it. */
export interface Share {
  id: string;
  url: string;
  kind: "reply" | "rewind" | "post";
  title: string;
  createdAt: string;
  omittedFiles?: number;
}

const brand = (path: string) => (
  <svg
    viewBox="0 0 24 24"
    width="20"
    height="20"
    fill="currentColor"
    aria-hidden="true"
  >
    <path d={path} />
  </svg>
);
const xMark = brand(
  "M18.901 1.153h3.68l-8.04 9.19L24 22.846h-7.406l-5.8-7.584-6.638 7.584H.474l8.6-9.83L0 1.154h7.594l5.243 6.932ZM17.61 20.644h2.039L6.486 3.24H4.298Z",
);
const linkedInMark = brand(
  "M20.447 20.452h-3.554v-5.569c0-1.328-.027-3.037-1.852-3.037-1.853 0-2.136 1.445-2.136 2.939v5.667H9.351V9h3.414v1.561h.046c.477-.9 1.637-1.85 3.37-1.85 3.601 0 4.267 2.37 4.267 5.455v6.286zM5.337 7.433a2.062 2.062 0 1 1 0-4.125 2.062 2.062 0 0 1 0 4.125zm1.782 13.019H3.555V9h3.564v11.452zM22.225 0H1.771C.792 0 0 .774 0 1.729v20.542C0 23.227.792 24 1.771 24h20.451C23.2 24 24 23.227 24 22.271V1.729C24 .774 23.2 0 22.222 0h.003z",
);
const redditMark = brand(
  "M12 0C5.373 0 0 5.373 0 12c0 3.314 1.343 6.314 3.515 8.485l-2.286 2.286C.775 23.225 1.097 24 1.738 24H12c6.627 0 12-5.373 12-12S18.627 0 12 0Zm4.388 3.199c1.104 0 1.999.895 1.999 1.999 0 1.105-.895 2-1.999 2-.946 0-1.739-.657-1.947-1.539v.002c-1.147.162-2.032 1.15-2.032 2.341v.007c1.776.067 3.4.567 4.686 1.363.473-.363 1.064-.58 1.707-.58 1.547 0 2.802 1.254 2.802 2.802 0 1.117-.655 2.081-1.601 2.531-.088 3.256-3.637 5.876-7.997 5.876-4.361 0-7.905-2.617-7.998-5.87-.954-.447-1.614-1.415-1.614-2.538 0-1.548 1.255-2.802 2.803-2.802.645 0 1.239.218 1.712.585 1.275-.79 2.881-1.291 4.64-1.365v-.01c0-1.663 1.263-3.034 2.88-3.207.188-.911.993-1.595 1.959-1.595Zm-8.085 8.376c-.784 0-1.459.78-1.506 1.797-.047 1.016.64 1.429 1.426 1.429.786 0 1.371-.369 1.418-1.385.047-1.017-.553-1.841-1.338-1.841Zm7.406 0c-.786 0-1.385.824-1.338 1.841.047 1.017.634 1.385 1.418 1.385.785 0 1.473-.413 1.426-1.429-.046-1.017-.721-1.797-1.506-1.797Zm-3.703 4.013c-.974 0-1.907.048-2.77.135-.147.015-.241.168-.183.305.483 1.154 1.622 1.964 2.953 1.964 1.33 0 2.47-.81 2.953-1.964.057-.137-.037-.29-.184-.305-.863-.087-1.795-.135-2.769-.135Z",
);

/** Opens a share page in the browser: the system browser on Desktop, a new tab on Web. */
function openExternal(url: string) {
  if (window.impoDesktop)
    return void window.impoDesktop.openExternal(url).catch(() => {});
  window.open(url, "_blank", "noopener,noreferrer");
}

/** What is shared: the route that makes its link and the word the dialog calls it. */
export type ShareSource = {
  path: string;
  noun: "reply" | "Rewind" | "post";
};
export const replySource = (messageId: string): ShareSource => ({
  path: `/messages/${encodeURIComponent(messageId)}/share`,
  noun: "reply",
});

/** contracts/shares.md: a preview of what is shared and the ways to share its public link. */
export function ShareDialog({
  source,
  text,
  onClose,
}: {
  source: ShareSource;
  text: string;
  onClose(): void;
}) {
  const { api } = useSession();
  const navigate = useNavigate();
  const switchSpace = useSwitchSpace();
  const choices = useSpaceChoices();
  const currentChoices = useRef(choices);
  currentChoices.current = choices;
  const pageWork = usePageWork();
  const [choosingSpace, setChoosingSpace] = useState(false);
  const [share, setShare] = useState<Share>();
  const [busy, setBusy] = useState(false);
  const [copied, setCopied] = useState(false);
  const [notice, setNotice] = useState<string>();
  // The first action makes the link; the others reuse it.
  const withLink = async (use: (share: Share) => void | Promise<void>) => {
    if (busy) return;
    const currentPage = pageWork();
    setBusy(true);
    setNotice(undefined);
    try {
      const current =
        share ?? (await api.mutate<{ share: Share }>(source.path, {})).share;
      setShare(current);
      if (currentPage()) await use(current);
    } catch {
      setNotice(t("shareDialog.couldnTMakeLinkTry"));
    } finally {
      setBusy(false);
    }
  };
  const stop = async () => {
    setBusy(true);
    setNotice(undefined);
    try {
      // `204 No Content`: nothing to parse.
      await api.response(`/shares/${share!.id}`, { method: "DELETE" });
      setShare(undefined);
      setNotice(t("shareDialog.linkNoLongerWorks"));
    } catch {
      setNotice(t("shareDialog.couldnTStopSharingTry"));
    } finally {
      setBusy(false);
    }
  };
  const targets: {
    label: string;
    icon: ReactNode;
    url: (s: Share) => string;
  }[] = [
    {
      label: "X",
      icon: xMark,
      url: (s) =>
        `https://x.com/intent/post?url=${encodeURIComponent(s.url)}&text=${encodeURIComponent(s.title)}`,
    },
    {
      label: "LinkedIn",
      icon: linkedInMark,
      url: (s) =>
        `https://www.linkedin.com/sharing/share-offsite/?url=${encodeURIComponent(s.url)}`,
    },
    {
      label: "Reddit",
      icon: redditMark,
      url: (s) =>
        `https://www.reddit.com/submit?url=${encodeURIComponent(s.url)}&title=${encodeURIComponent(s.title)}`,
    },
  ];
  if (choosingSpace) return (
    <Dialog isOpen purpose="form" onOpenChange={(open) => { if (!open) onClose(); }}>
      <DialogHeader title={t("shareDialog.shareTo")} onOpenChange={(open) => { if (!open) onClose(); }} />
      <DialogBody gap={3}>
        <p className="muted">{t("shareDialog.chooseSpace")}</p>
        {choices.map((choice) => {
          return <Button key={choice.owner ?? "personal"} variant="row" width="100%" label={choice.title}
            aria-label={spaceRowLabel({ ...choice, boosted: undefined })} aria-current={choice.open || undefined}
            aria-description={choice.inviteRequired ? t("groupWork.inviteRequired") : undefined} isDisabled={choice.inviteRequired || busy}
            onClick={() => void withLink((link) => {
              const target = currentChoices.current.find((row) => sameOwner(row.owner, choice.owner));
              if (!target || target.inviteRequired) return;
              onClose();
              switchSpace(choice.owner, () => navigate("/", { state: { draft: link.url } }));
            })}>
            <HStack as="span" gap={3} vAlign="center" className="row-inner">
              <SpacePicture look={choice.look} />
              <VStack as="span" className="space-row-lines grow" gap={0}>
                <span className="space-row-text">{choice.title}</span>
                {choice.inviteRequired && <small className="muted space-row-text">{t("groupWork.inviteRequired")}</small>}
              </VStack>
              <SpaceMarkView mark={choice.mark} />
            </HStack>
          </Button>;
        })}
        {notice && <small role="status">{notice}</small>}
      </DialogBody>
    </Dialog>
  );
  return (
    <Dialog
      isOpen
      onOpenChange={(open) => !open && onClose()}
      purpose="info"
      width="calc(var(--spacing-10) * 16)"
    >
      <DialogHeader
        title={share?.title ?? t("shareDialog.title", { kind: source.noun })}
        onOpenChange={(open) => !open && onClose()}
      />
      <DialogBody gap={5}>
        <div className="share-preview">
          <Markdown text={replyLinksAsLabels(text)} reply />
        </div>
        <VStack gap={1}>
          <HStack gap={2} vAlign="center">
            <Globe className="share-globe" strokeWidth={1.75} />
            <strong>{t("shareDialog.publicLink", { kind: source.noun })}</strong>
          </HStack>
          <small className="muted">{t("shareDialog.anyoneWithLinkCanSee")}</small>
          {!!share?.omittedFiles && (
            <small className="status attention" role="status">
              {t("shareDialog.omittedFiles", { count: share.omittedFiles })}
            </small>
          )}
        </VStack>
        <HStack gap={6} hAlign="center" wrap="wrap" className="share-targets">
          {!!choices.length && <ShareTarget label={t("shareDialog.shareToImpo")} icon={<MessageCircle />}
            disabled={busy} onClick={() => setChoosingSpace(true)} />}
          <ShareTarget
            label={copied ? t("shareDialog.copied") : t("groupInvite.copyLink")}
            icon={<Link />}
            disabled={busy}
            onClick={() =>
              void withLink(async (s) => {
                await navigator.clipboard.writeText(s.url);
                setCopied(true);
                setTimeout(() => setCopied(false), 2000);
              })
            }
          />
          {targets.map((target) => (
            <ShareTarget
              key={target.label}
              label={target.label}
              icon={target.icon}
              disabled={busy}
              onClick={() => void withLink((s) => openExternal(target.url(s)))}
            />
          ))}
        </HStack>
        {(share || notice) && (
          <HStack gap={3} vAlign="center" hAlign="between" wrap="wrap">
            <small className="muted share-url" dir="ltr">
              {notice ?? share?.url}
            </small>
            {share && (
              <Button
                label={t("shareDialog.stopSharing")}
                variant="ghost"
                size="sm"
                isDisabled={busy}
                onClick={() => void stop()}
              />
            )}
          </HStack>
        )}
      </DialogBody>
    </Dialog>
  );
}

function ShareTarget({
  label,
  icon,
  disabled,
  onClick,
}: {
  label: string;
  icon: ReactNode;
  disabled: boolean;
  onClick(): void;
}) {
  return (
    <button
      type="button"
      className="share-target"
      disabled={disabled}
      onClick={onClick}
    >
      <span className="share-target-icon">{icon}</span>
      <span>{label}</span>
    </button>
  );
}
