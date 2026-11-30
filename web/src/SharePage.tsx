import { useEffect, useState } from "react";
import { Markdown } from "./content";
import { replyLinksAsLabels } from "./reply-parts";
import { Loading, VStack } from "./ui";
import { ImpoMark } from "./ImpoMark";
import { productName } from "../../contracts/product-name";

/** `/app/s/{id}`: one shared reply, Rewind or Today post, readable without an account (contracts/shares.md). */
export const sharedId = (path: string) =>
  /^\/app\/s\/([A-Za-z0-9_-]{22})\/?$/.exec(path)?.[1];

interface PublicShare {
  kind: "reply" | "rewind" | "post";
  title: string;
  text: string;
  files: { name: string; mimeType: string; url: string }[];
  createdAt: string;
}
const kindLabel = { reply: "Reply", rewind: "Rewind", post: "Moments" } as const;

export function SharePage({ id }: { id: string }) {
  const [reply, setReply] = useState<PublicShare | null>();
  useEffect(() => {
    const robots = document.createElement("meta");
    robots.name = "robots";
    robots.content = "noindex";
    document.head.append(robots);
    const controller = new AbortController();
    fetch(`/api/v1/shared/${id}`, { signal: controller.signal })
      .then((response) => (response.ok ? response.json() : null))
      .then((value: PublicShare | null) => {
        setReply(value);
        if (value) document.title = `${value.title} · ${productName()}`;
      })
      .catch(() => !controller.signal.aborted && setReply(null));
    return () => {
      controller.abort();
      robots.remove();
    };
  }, [id]);
  return (
    <main className="shared-reply">
      <a className="brand shared-reply-brand" href="/">
        <ImpoMark />
        Impo
      </a>
      {reply === undefined ? (
        <Loading label="Opening…" />
      ) : reply === null ? (
        <p className="muted">This link isn't shared anymore.</p>
      ) : (
        <VStack as="article" gap={5}>
          <VStack gap={1}>
            <h1 className="shared-reply-title">{reply.title}</h1>
            <small className="muted">
              {kindLabel[reply.kind]} · Shared{" "}
              {new Date(reply.createdAt).toLocaleDateString(undefined, {
                dateStyle: "medium",
              })}
            </small>
          </VStack>
          <Markdown text={replyLinksAsLabels(reply.text)} reply />
          {reply.files.length > 0 && (
            <VStack gap={3} className="shared-files">
              {reply.files.map((file) =>
                file.mimeType.startsWith("image/") ? (
                  <img
                    key={file.url}
                    src={file.url}
                    alt={file.name}
                    className="shared-image"
                  />
                ) : (
                  <a
                    key={file.url}
                    href={file.url}
                    download={file.name}
                    className="shared-file"
                  >
                    {file.name}
                  </a>
                ),
              )}
            </VStack>
          )}
        </VStack>
      )}
      <footer className="shared-reply-footer">
        <a href="/">Made with Impo</a>
        {" · "}
        {/* Anyone can report a public page (Terms of Service, Using Impo). */}
        <a href={`mailto:info@impo.ai?subject=${encodeURIComponent("Report a shared Impo page")}&body=${encodeURIComponent(window.location.href)}`}>
          Report
        </a>
      </footer>
    </main>
  );
}
