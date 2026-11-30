import {
  createContext,
  isValidElement,
  memo,
  useContext,
  useEffect,
  useRef,
  useState,
  type ReactNode,
} from "react";
import ReactMarkdown, { type Components, type Options } from "react-markdown";
import remarkGfm from "remark-gfm";
import remarkMath from "remark-math";
import rehypeKatex from "rehype-katex";
import {
  Download,
  ArrowUpRight,
  Copy,
  Check,
  CircleAlert,
  FileText,
} from "lucide-react";
import { useQuery } from "@tanstack/react-query";
import {
  Button,
  VStack,
  HStack,
  Dialog,
  DialogHeader,
  ErrorNotice,
  Loading,
} from "./ui";
import { useSession } from "./session";
import {
  record,
  type Message,
  type DeliveredFile,
  type Product,
  type ProductSelection,
} from "./api/types";
import { safeHTTPS } from "./api/client";
import { normalizeMath } from "./markdown";
import { isReplyLink, markdownURL, remarkReplyParts } from "./reply-parts";
import { deliveredImages, isDeliveredImage } from "./delivered-images";
import { DeliveredImageGallery } from "./DeliveredImageGallery";
import { Widget, WidgetContext, type WidgetHost } from "./Widget";
import { FamilyReplyCard } from "./FamilyReplyCards";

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
        <small>{language || "Code"}</small>
        <CopyText text={text} label="Copy code" compact />
      </HStack>
      <pre tabIndex={0} aria-label={language ? `${language} code` : "Code"}>
        {children}
      </pre>
    </VStack>
  );
}

/** Sends a reply link's label; absent where reply links are inactive. */
const ReplyLinkAction = createContext<((label: string) => void) | undefined>(
  undefined,
);

function ReplyChips({ labels }: { labels: string[] }) {
  const send = useContext(ReplyLinkAction);
  if (!send) return null;
  return (
    <HStack className="reply-chips" gap={2} wrap="wrap">
      {labels.map((label, index) => (
        <Button
          key={index}
          label={label}
          variant="secondary"
          size="sm"
          isDisabled={!send}
          onClick={() => send?.(label)}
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
  const send = useContext(ReplyLinkAction);
  return send ? (
    <button type="button" className="reply-link" onClick={() => send(label)}>
      {children}
    </button>
  ) : (
    <>{children}</>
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
      aria-label="Table"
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
        <CopyText text={text} label="Copy" compact />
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
    const label = node?.properties.dataReplyLabel;
    if (isReplyLink(href) && typeof label === "string")
      return <ReplyLink label={label}>{children}</ReplyLink>;
    return safeHTTPS(href) ? (
      <a href={safeHTTPS(href)} target="_blank" rel="noopener noreferrer">
        {children}
      </a>
    ) : (
      <>{children}</>
    );
  },
  img: ({ alt }) => <em>{alt || "Image"}</em>,
};

const remarkPlugins = [remarkGfm, remarkMath];
const replyRemarkPlugins = [remarkGfm, remarkMath, remarkReplyParts];
const rehypePlugins: Options["rehypePlugins"] = [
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
  onReplyLink,
  widgets,
}: {
  text: string;
  reply?: boolean;
  onReplyLink?: (label: string) => void;
  widgets?: WidgetHost;
}) {
  return (
    <VStack className="markdown" gap={0}>
      <ReplyLinkAction.Provider value={onReplyLink}>
        <WidgetContext.Provider value={widgets}>
          <ReactMarkdown
            remarkPlugins={reply ? replyRemarkPlugins : remarkPlugins}
            rehypePlugins={rehypePlugins}
            urlTransform={markdownURL}
            components={markdownComponents}
          >
            {normalizeMath(text)}
          </ReactMarkdown>
        </WidgetContext.Provider>
      </ReplyLinkAction.Provider>
    </VStack>
  );
});
export function CopyText({
  text,
  label = "Copy",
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
      ? "Copied"
      : feedback === "error"
        ? "Try copying again"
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
          ? "Copied to clipboard."
          : feedback === "error"
            ? "Couldn't copy. Select the text and copy it."
            : ""}
      </small>
    </HStack>
  );
}
const fileSize = (bytes: number) =>
  bytes < 1024
    ? `${bytes} B`
    : bytes < 1024 * 1024
      ? `${Math.round(bytes / 1024)} KB`
      : `${(bytes / 1024 / 1024).toFixed(1)} MB`;
function FileLink({ file }: { file: DeliveredFile }) {
  const { api } = useSession();
  const [error, setError] = useState<unknown>();
  return (
    <VStack className="surface file-card" gap={4}>
      <FileText className="file-card-icon" strokeWidth={1.65} />
      <VStack gap={1}>
        <h3>{file.name}</h3>
        <small>
          {[file.mediaType, fileSize(file.sizeBytes)]
            .filter(Boolean)
            .join(" · ")}
        </small>
      </VStack>
      <HStack gap={2} wrap="wrap">
        <Button
          label={`Download ${file.name}`}
          variant="secondary"
          icon={<Download />}
          clickAction={async () => {
            setError(undefined);
            try {
              const blob = await (
                await api.response(`/files/${encodeURIComponent(file.fileId)}`)
              ).blob();
              if (api.controller.signal.aborted) return;
              const url = URL.createObjectURL(blob);
              const a = document.createElement("a");
              a.href = url;
              a.download = file.name;
              a.click();
              setTimeout(() => URL.revokeObjectURL(url), 60000);
            } catch (e) {
              setError(e);
            }
          }}
        >
          Download
        </Button>
      </HStack>
      {!!error && <ErrorNotice error={error} />}
    </VStack>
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
      loading="lazy"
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
    return <Loading label="Finding the latest product details…" />;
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
              <p>{p.price?.formatted || "See store for price"}</p>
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
          title="Product details"
          onOpenChange={(v) => !v && setSelected(null)}
        />
        {product && (
          <>
            <VStack padding={4} gap={4} className="product-detail">
              <ProductImage product={product} />
              <p className="eyebrow">{product.merchant}</p>
              <h2>{product.title}</h2>
              <h3>{product.price?.formatted || "See store for price"}</h3>
              {product.available === false && <p>Currently unavailable</p>}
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
                  label={`Visit ${product.merchant || "store"}`}
                  variant="primary"
                  href={safeHTTPS(product.url)}
                  target="_blank"
                  rel="noopener noreferrer"
                  icon={<ArrowUpRight />}
                />
              )}
              <small>
                Final price, availability and purchase options are shown by the
                store.
              </small>
            </VStack>
          </>
        )}
      </Dialog>
    </>
  );
}
export function MessageParts({ message, alignEnd = false }: { message: Pick<Message, "id" | "parts">; alignEnd?: boolean }) {
  const images = deliveredImages(message);
  return (
    <VStack className="message-parts" gap={3} hAlign={alignEnd ? "end" : undefined}>
      <DeliveredImageGallery files={images} />
      {message.parts?.map((part, index) => {
        const data = record(part.data);
        if (
          part.type === "data-instant-file" &&
          data?.schemaVersion === 1 &&
          typeof data.fileId === "string" &&
          typeof data.name === "string"
        )
          return typeof data.mediaType === "string" &&
            isDeliveredImage(data as unknown as DeliveredFile) ? null : (
            <FileLink
              key={`file:${data.fileId}`}
              file={data as unknown as DeliveredFile}
            />
          );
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
                label="Open link"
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
                label={`Directions to ${parameters.destination}`}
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
