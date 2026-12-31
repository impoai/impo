import { t } from "./i18n/runtime";
import {
  createContext,
  isValidElement,
  memo,
  useContext,
  useMemo,
  useEffect,
  useRef,
  useState,
  type ReactNode,
} from "react";
import ReactMarkdown, { type Components, type Options } from "react-markdown";
import { Link } from "@astryxdesign/core/Link";
import remarkGfm from "remark-gfm";
import remarkMath from "remark-math";
import rehypeKatex from "rehype-katex";
import { rehypeLinkNotice } from "./in-app-links";
import {
  ArrowUpRight,
  Copy,
  Check,
  CircleAlert,
} from "lucide-react";
import { useQuery } from "@tanstack/react-query";
import { useNavigate } from "react-router";
import {
  Button,
  VStack,
  HStack,
  Dialog,
  DialogHeader,
  ErrorNotice,
  Loading,
} from "./ui";
import { SessionContext, useSession } from "./session";
import {
  record,
  type Message,
  type DeliveredFile,
  type Product,
  type ProductSelection,
} from "./api/types";
import { safeHTTPS } from "./api/client";
import { showInDriveURL } from "./api/drive";
import { parseDriveLink, type DriveLink } from "./drive-link";
import { normalizeMath } from "./markdown";
import { isReplyLink, markdownURL, remarkReplyParts } from "./reply-parts";
import { chatFileCardPart, deliveredMedia, uniqueFileParts } from "./delivered-images";
import { DeliveredImageGallery } from "./DeliveredImageGallery";
import { ChatFileCard } from "./ChatFileCard";
import { Widget, WidgetContext, type WidgetHost } from "./Widget";
import { FamilyReplyCard } from "./FamilyReplyCards";
import { parseRewindLink, rewindLinkPath, type RewindLink } from "./rewind-link";
import { primeRewindAudio } from "./rewind-player";
import { replyCardPieces } from "./reply-cards";
import { ReplyMapCard } from "./ReplyMapCard";
import { StickerReply } from "./Stickers";
import { MessagePhoneLink } from "./MessageText";
import { isPhoneHref, remarkReplyPhoneLinks } from "./reply-phone-links";
import { remarkReplyAddresses } from "./reply-addresses";

function CodeBlock({ children }: { children?: ReactNode }) {
  const code = isValidElement<{ children?: string; className?: string }>(
    children,
  )
    ? children.props
    : undefined;
  const text = typeof code?.children === "string" ? code.children : "";
  const language = code?.className?.match(/language-([^\s]+)/)?.[1];
  // A widget the server compiled from the answer (contracts/reply-parts.md, Widgets).
  if (language === "impo-widget") return <Widget json={text.trim()} />;
  return (
    <VStack className="code-block" gap={0}>
      <HStack className="code-heading" hAlign="between" vAlign="center" gap={3}>
        <small>{language || t("content.code")}</small>
        <CopyText text={text} label={t("content.copyCode")} compact />
      </HStack>
      <pre tabIndex={0} aria-label={language ? t("content.languageCode", { language }) : t("content.code")}>
        {children}
      </pre>
    </VStack>
  );
}

/** Sends a reply link's label; absent where reply links are inactive. */
const ReplyLinkAction = createContext<{ send: (label: string) => void; disabled: boolean } | undefined>(
  undefined,
);

export const DriveLinkAction = createContext<((link: DriveLink, keyboard: boolean) => void) | undefined>(undefined);

function FileReplyLink({ address, children }: { address: string; children?: ReactNode }) {
  const open = useContext(DriveLinkAction);
  const link = parseDriveLink(address);
  if (!open || !link) return <>{children}</>;
  return <Link type="inherit" hasUnderline data-drive-link={address}
    onClick={(event) => open(link, event.detail === 0)}>{children}</Link>;
}

function ReplyChips({ labels }: { labels: string[] }) {
  const action = useContext(ReplyLinkAction);
  if (!action) return null;
  return (
    <HStack className="reply-chips" gap={2} wrap="wrap">
      {labels.map((label, index) => (
        <Button
          key={index}
          label={label}
          variant="secondary"
          size="sm"
          isDisabled={action.disabled}
          onClick={() => action.send(label)}
        />
      ))}
    </HStack>
  );
}

function ReplyLink({
  label,
  children,
}: {
  label: string;
  children?: ReactNode;
}) {
  const action = useContext(ReplyLinkAction);
  return action ? (
    <button type="button" className="reply-link" disabled={action.disabled} onClick={() => action.send(label)}>
      {children}
    </button>
  ) : (
    <>{children}</>
  );
}

function RewindMoment({ link, children }: { link: RewindLink; children?: ReactNode }) {
  const navigate = useNavigate();
  const session = useContext(SessionContext);
  if (!session || session.api.owner) return <>{children}</>;
  const path = rewindLinkPath(link);
  return (
    <a
      className="rewind-link"
      href={`/app${path}`}
      onClick={(event) => {
        if (event.button || event.metaKey || event.ctrlKey || event.shiftKey || event.altKey) return;
        event.preventDefault();
        primeRewindAudio();
        navigate(path);
      }}
    >
      {children}
    </a>
  );
}

const chipLabels = (value: unknown) =>
  typeof value === "string" ? (JSON.parse(value) as string[]) : undefined;

/** A trail or Family photo link alone on its line, marked by remarkReplyParts; undefined for any other node. */
const familyCard = (properties: Record<string, unknown> | undefined) => {
  const address = properties?.dataFamilyLink, label = properties?.dataFamilyLabel;
  return typeof address === "string" && typeof label === "string"
    ? <FamilyReplyCard address={address} label={label} />
    : undefined;
};

const markdownComponents: Components = {
  pre: ({ children }) => <CodeBlock>{children}</CodeBlock>,
  // contracts/reply-parts.md, Trail links and Family photo links: the card in the line's place.
  p: ({ node, ...props }) => familyCard(node?.properties) ?? <p {...props} />,
  li: ({ node, ...props }) => {
    const card = familyCard(node?.properties);
    return card ? <li className="family-card-item">{card}</li> : <li {...props} />;
  },
  table: ({ children }) => (
    <VStack
      className="table-scroll"
      role="region"
      aria-label={t("content.table")}
      tabIndex={0}
    >
      <table>{children}</table>
    </VStack>
  ),
  // remarkReplyParts marks copy blocks, reply links and the trailing chip list.
  blockquote: ({ node, children }) => {
    const text = node?.properties.dataCopyText;
    return typeof text === "string" ? (
      <blockquote className="copy-block">
        {children}
        <CopyText text={text} label={t("messageActionSurface.copy")} compact />
      </blockquote>
    ) : (
      <blockquote>{children}</blockquote>
    );
  },
  ul: ({ node, ...props }) => {
    const labels = chipLabels(node?.properties.dataReplyChips);
    return labels ? <ReplyChips labels={labels} /> : <ul {...props} />;
  },
  ol: ({ node, ...props }) => {
    const labels = chipLabels(node?.properties.dataReplyChips);
    return labels ? <ReplyChips labels={labels} /> : <ol {...props} />;
  },
  a: ({ node, href, children }) => {
    if (node?.properties.dataMessagePhone === "true" && isPhoneHref(href) && typeof children === "string")
      return <MessagePhoneLink href={href}>{children}</MessagePhoneLink>;
    const label = node?.properties.dataReplyLabel;
    if (isReplyLink(href) && typeof label === "string")
      return <ReplyLink label={label}>{children}</ReplyLink>;
    if (href && node?.properties.dataDriveLink === "true")
      return <FileReplyLink address={href}>{children}</FileReplyLink>;
    const moment = parseRewindLink(href);
    if (moment) return <RewindMoment link={moment}>{children}</RewindMoment>;
    return safeHTTPS(href) ? (
      <a href={safeHTTPS(href)} target="_blank" rel="noopener noreferrer">
        {children}
      </a>
    ) : (
      <>{children}</>
    );
  },
  img: ({ alt }) => <em>{alt || t("momentsMedia.image")}</em>,
};

const remarkPlugins = [remarkGfm, remarkMath, remarkReplyAddresses];
const replyRemarkPlugins = [...remarkPlugins, remarkReplyParts];
const phoneRemarkPlugins = [...remarkPlugins, remarkReplyPhoneLinks];
const replyPhoneRemarkPlugins = [...replyRemarkPlugins, remarkReplyPhoneLinks];
const markdownLink = (url: string) => isPhoneHref(url) ? url : markdownURL(url);
const rehypePlugins: Options["rehypePlugins"] = [
  rehypeLinkNotice,
  [rehypeKatex, { strict: false, trust: false }],
];

/**
 * Renders Markdown. `reply` turns on an assistant reply's parts
 * (contracts/reply-parts.md); `onReplyLink` makes its reply links live;
 * `widgets` lets the reply's widgets submit.
 */
export const Markdown = memo(function Markdown({
  text,
  reply = false,
  mapMessageID,
  linkPhones = reply,
  onReplyLink,
  replyLinksDisabled = false,
  widgets,
}: {
  text: string;
  reply?: boolean;
  mapMessageID?: string;
  linkPhones?: boolean;
  onReplyLink?: (label: string) => void;
  replyLinksDisabled?: boolean;
  widgets?: WidgetHost;
}) {
  const pieces = useMemo(() => reply ? replyCardPieces(text) : [{ kind: "text" as const, text }], [reply, text]);
  const replyLink = useMemo(() => onReplyLink && { send: onReplyLink, disabled: replyLinksDisabled }, [onReplyLink, replyLinksDisabled]);
  return (
    <VStack className="markdown" gap={0}>
      <ReplyLinkAction.Provider value={replyLink}>
        <WidgetContext.Provider value={widgets}>
          {pieces.map((piece, index) =>
            piece.kind === "map" ? (
              <ReplyMapCard key={JSON.stringify([mapMessageID, ...piece.places])} messageID={mapMessageID} places={piece.places} />
            ) : piece.kind === "sticker" ? (
              <div key={`sticker-${index}`} className="reply-sticker" data-testid="reply-sticker">
                <StickerReply id={piece.id} label={piece.label} />
              </div>
            ) : (
              <ReactMarkdown
                key={`text-${index}`}
                remarkPlugins={reply ? (linkPhones ? replyPhoneRemarkPlugins : replyRemarkPlugins) : linkPhones ? phoneRemarkPlugins : remarkPlugins}
                rehypePlugins={rehypePlugins}
                urlTransform={markdownLink}
                components={markdownComponents}
              >
                {normalizeMath(piece.text)}
              </ReactMarkdown>
            ),
          )}
        </WidgetContext.Provider>
      </ReplyLinkAction.Provider>
    </VStack>
  );
});
export function CopyText({
  text,
  label = t("messageActionSurface.copy"),
  compact = false,
}: {
  text: string;
  label?: string;
  compact?: boolean;
}) {
  const [feedback, setFeedback] = useState<"idle" | "copied" | "error">("idle");
  const attempt = useRef(0);
  useEffect(() => {
    setFeedback("idle");
    return () => {
      attempt.current++;
    };
  }, [text]);
  useEffect(() => {
    if (feedback !== "copied") return;
    const timer = setTimeout(() => setFeedback("idle"), 2000);
    return () => clearTimeout(timer);
  }, [feedback]);
  const description =
    feedback === "copied"
      ? t("shareDialog.copied")
      : feedback === "error"
        ? t("content.tryCopyingAgain")
        : label;
  return (
    <HStack
      className="copy-action"
      gap={2}
      vAlign="center"
      data-copy-state={feedback}
    >
      <Button
        className="copy-button"
        label={description}
        tooltip={description}
        isIconOnly={compact}
        isDisabled={!text.trim()}
        data-feedback={feedback}
        variant="ghost"
        size="sm"
        icon={
          feedback === "copied" ? (
            <Check />
          ) : feedback === "error" ? (
            <CircleAlert />
          ) : (
            <Copy />
          )
        }
        onClick={async () => {
          const current = ++attempt.current;
          setFeedback("idle");
          try {
            await navigator.clipboard.writeText(text);
            if (current === attempt.current) setFeedback("copied");
          } catch {
            if (current === attempt.current) setFeedback("error");
          }
        }}
      />
      <small
        role="status"
        className={feedback === "error" ? "copy-error" : "visually-hidden"}
      >
        {feedback === "copied"
          ? t("content.copiedClipboard")
          : feedback === "error"
            ? t("content.couldnTCopySelectText")
            : ""}
      </small>
    </HStack>
  );
}
function ProductImage({ product }: { product: Product }) {
  const [failedURL, setFailedURL] = useState<string>();
  const url = safeHTTPS(product.imageURL);
  if (!url || new URL(url).hostname !== "cdn.shopify.com" || failedURL === url)
    return <p className="product-placeholder">{product.merchant}</p>;
  return (
    <img
      src={url}
      alt={product.title}
      decoding="async"
      onError={() => setFailedURL(url)}
    />
  );
}
function Products({
  messageId,
  selection,
}: {
  messageId: string;
  selection: ProductSelection;
}) {
  const { api } = useSession();
  const [selected, setSelected] = useState<Product | null>(null);
  const query = useQuery({
    queryKey: ["products", messageId, selection.selectionId],
    queryFn: ({ signal }) =>
      api.get<{ products: Product[] }>(
        `/messages/${encodeURIComponent(messageId)}/products?selectionId=${encodeURIComponent(selection.selectionId)}`,
        signal,
      ),
    staleTime: 60000,
  });
  const detail = useQuery({
    queryKey: ["product", messageId, selection.selectionId, selected?.id],
    enabled: !!selected,
    queryFn: ({ signal }) =>
      api.get<{ products: Product[] }>(
        `/messages/${encodeURIComponent(messageId)}/products?selectionId=${encodeURIComponent(selection.selectionId)}&productId=${encodeURIComponent(selected!.id)}`,
        signal,
      ),
    staleTime: 0,
  });
  const product =
    detail.data?.products.find((p) => p.id === selected?.id) || selected;
  if (query.isPending)
    return <Loading label={t("content.findingLatestProductDetails")} />;
  if (query.error)
    return (
      <ErrorNotice error={query.error} retry={() => void query.refetch()} />
    );
  return (
    <>
      <HStack className="products" gap={3}>
        {query.data?.products.map((p) => (
          <Button
            label={p.title}
            variant="ghost"
            className="product"
            key={p.id}
            onClick={() => setSelected(p)}
          >
            <VStack gap={2}>
              <ProductImage product={p} />
              <small>{p.merchant}</small>
              <strong>{p.title}</strong>
              <p>{p.price?.formatted || t("content.seeStorePrice")}</p>
            </VStack>
          </Button>
        ))}
      </HStack>
      <Dialog
        isOpen={!!selected}
        onOpenChange={(v) => !v && setSelected(null)}
        width={600}
        maxHeight="90dvh"
      >
        <DialogHeader
          title={t("content.productDetails")}
          onOpenChange={(v) => !v && setSelected(null)}
        />
        {product && (
          <>
            <VStack padding={4} gap={4} className="product-detail">
              <ProductImage product={product} />
              <p className="eyebrow">{product.merchant}</p>
              <h2>{product.title}</h2>
              <h3>{product.price?.formatted || t("content.seeStorePrice")}</h3>
              {product.available === false && <p>{t("content.currentlyUnavailable")}</p>}
              {detail.error && (
                <ErrorNotice
                  error={detail.error}
                  retry={() => void detail.refetch()}
                />
              )}
              <p className="product-description">{product.description}</p>
              {product.options?.map((o) => (
                <p key={o.name}>
                  <b>{o.name}</b> · {o.values.join(", ")}
                </p>
              ))}
            </VStack>
            <VStack className="product-footer" padding={4} gap={2}>
              {safeHTTPS(product.url) && (
                <Button
                  label={t("content.visitValue", { value: product.merchant || t("content.store") })}
                  variant="primary"
                  href={safeHTTPS(product.url)}
                  target="_blank"
                  rel="noopener noreferrer"
                  icon={<ArrowUpRight />}
                />
              )}
              <small>
                {t("content.finalPriceAvailabilityPurchaseOptions")}
              </small>
            </VStack>
          </>
        )}
      </Dialog>
    </>
  );
}
export function MessageParts({ message, alignEnd = false, onOpenImage }: {
  message: Pick<Message, "id" | "parts">;
  alignEnd?: boolean;
  onOpenImage?: (file: DeliveredFile) => void;
}) {
  const navigate = useNavigate();
  const parts = uniqueFileParts(message.parts ?? []);
  const images = deliveredMedia({ parts });
  return (
    <VStack className="message-parts" gap={3} hAlign={alignEnd ? "end" : undefined}>
      <DeliveredImageGallery files={images} onOpen={onOpenImage} scanCodes={!!onOpenImage} onShowInFiles={(fileId) => navigate(showInDriveURL(fileId))} />
      {parts.map((part, index) => {
        if (part.type === "data-instant-file") {
          const file = chatFileCardPart(part);
          return file ? <ChatFileCard key={`file:${file.fileId}`} file={file} /> : null;
        }
        const data = record(part.data);
        if (
          part.type === "data-impo-products" &&
          data?.schemaVersion === 1 &&
          typeof data.selectionId === "string"
        )
          return (
            <Products
              key={`products:${data.selectionId}`}
              messageId={message.id}
              selection={data as unknown as ProductSelection}
            />
          );
        // Steps and device requests are summarized in one activity line
        // while the reply runs (see replyActivity) and never stack up here.
        if (
          part.type === "data-instant-step" ||
          part.type === "data-instant-device-request"
        )
          return null;
        const output = record(part.output);
        const parameters = record(output?.parameters);
        if (
          part.type === "dynamic-tool" &&
          part.state === "output-available" &&
          output?.kind === "client_action" &&
          output.schemaVersion === 1 &&
          output.capability === part.toolName &&
          output.execution === "device" &&
          output.interaction === "tap" &&
          output.status === "ready" &&
          parameters
        ) {
          if (
            part.toolName === "impo_open_link" &&
            Object.keys(parameters).length === 1 &&
            safeHTTPS(parameters.url)
          )
            return (
              <Button
                key={index}
                label={t("content.openLink")}
                href={safeHTTPS(parameters.url)}
                target="_blank"
                rel="noopener noreferrer"
                icon={<ArrowUpRight />}
              />
            );
          if (
            part.toolName === "impo_navigate" &&
            Object.keys(parameters).length === 2 &&
            typeof parameters.destination === "string" &&
            parameters.destination.length <= 300 &&
            !/[\x00-\x1f]/.test(parameters.destination) &&
            ["driving", "walking", "transit"].includes(String(parameters.mode))
          )
            return (
              <Button
                key={index}
                label={t("content.directionsDestination", { destination: parameters.destination })}
                href={`https://maps.apple.com/?daddr=${encodeURIComponent(parameters.destination)}&dirflg=${({ driving: "d", walking: "w", transit: "r" } as Record<string, string>)[String(parameters.mode)]}`}
                target="_blank"
                rel="noopener noreferrer"
              />
            );
        }
        return null;
      })}
    </VStack>
  );
}
