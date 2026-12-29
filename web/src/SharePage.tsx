import { debugFetch } from "./network-debug";
import { t } from "./i18n/runtime";
import { acceptLanguage } from "./i18n/runtime";
import { lazy, Suspense, useEffect, useRef, useState } from "react";
import { Download, Play } from "lucide-react";
import { Spinner } from "@astryxdesign/core/Spinner";
import { Markdown } from "./content";
import { replyLinksAsLabels } from "./reply-parts";
import { showBrowserFile } from "./browser-file";
import { useNearScreen } from "./near-screen";
import { limiter } from "./shared-work";
import { Button, Dialog, DialogBody, DialogFooter, DialogHeader, ErrorNotice, HStack, Loading, VStack } from "./ui";
import { FileTypeTile } from "./FileTypeTile";
import { ImpoMark } from "./ImpoMark";
import { fetchPublicMedia } from "./api/public-media";
import { hasPage, playableBlob } from "./file-stills";
import { isVideoFile } from "./video-rules";
import { useBlobURL } from "./DeliveredImageGallery";
import { useInterfaceLanguage } from "./i18n/react";

const DrivePdf = lazy(() => import("./DrivePdf"));
const limited = limiter(2);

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
const kindLabel = { get reply() { return t("messageActionSurface.reply"); }, get rewind() { return t("app.rewind"); }, get post() { return t("featureNames.moments"); } } as const;

export function SharePage({ id }: { id: string }) {
  const { language } = useInterfaceLanguage();
  const [reply, setReply] = useState<PublicShare | null>();
  useEffect(() => {
    const robots = document.createElement("meta");
    robots.name = "robots";
    robots.content = "noindex";
    document.head.append(robots);
    const controller = new AbortController();
    debugFetch(`/api/v1/shared/${id}`, { headers: acceptLanguage(), credentials: "omit", signal: controller.signal })
      .then((response) => (response.ok ? response.json() : null))
      .then((value: PublicShare | null) => {
        setReply(value);
      })
      .catch(() => !controller.signal.aborted && setReply(null));
    return () => {
      controller.abort();
      robots.remove();
    };
  }, [id, language]);
  useEffect(() => {
    if (reply) document.title = t("app.pageTitle", { page: reply.title, product: t("app.name") });
  }, [reply, language]);
  return (
    <main className="shared-reply">
      <a className="brand shared-reply-brand" href="/">
        <ImpoMark />
        {t("app.name")}
      </a>
      {reply === undefined ? (
        <Loading label={t("sharePage.opening")} />
      ) : reply === null ? (
        <p className="muted">{t("sharePage.thisLinkIsnTShared")}</p>
      ) : (
        <VStack as="article" gap={5}>
          <VStack gap={1}>
            <h1 className="shared-reply-title">{reply.title}</h1>
            <small className="muted">
              {t("sharePage.detail", { kind: kindLabel[reply.kind], date: new Date(reply.createdAt) })}
            </small>
          </VStack>
          <Markdown text={replyLinksAsLabels(reply.text)} reply />
          {reply.files.length > 0 && (
            <VStack gap={3} className="shared-files">
              {reply.files.map((file) => <SharedFile key={file.url} file={file} />)}
            </VStack>
          )}
        </VStack>
      )}
      <footer className="shared-reply-footer">
        <a href="/">{t("sharePage.madeWithImpo")}</a>
        {" · "}
        {/* Anyone can report a public page (Terms of Service, Using Impo). */}
        <a href={`mailto:info@impo.ai?subject=${encodeURIComponent(t("sharePage.reportSharedImpoPage"))}&body=${encodeURIComponent(window.location.href)}`}>
          {t("sharePage.report")}
        </a>
      </footer>
    </main>
  );
}


function SharedFile({ file }: { file: PublicShare["files"][number] }) {
  const element = useRef<HTMLDivElement>(null);
  const near = useNearScreen(element, 200);
  const lifetime = useRef<AbortController>(undefined);
  const request = useRef<Promise<Blob>>(undefined);
  const previewing = useRef<AbortSignal>(undefined);
  const [blob, setBlob] = useState<Blob>();
  const [still, setStill] = useState<Blob>();
  const [failed, setFailed] = useState(false);
  const [undecodable, setUndecodable] = useState(false);
  const [playWanted, setPlayWanted] = useState(false);
  const [viewing, setViewing] = useState(false);
  const described = { name: file.name, mediaType: file.mimeType };
  const image = file.mimeType.startsWith("image/");
  const video = isVideoFile(described);
  const pdf = !video && hasPage(described);
  const shown = image || ((video || pdf) && near);
  const src = useBlobURL(blob);
  const picture = useBlobURL(still);

  function load() {
    const signal = lifetime.current?.signal;
    const started = request.current ??= fetchPublicMedia(file.url, signal).then((value) => {
      const media = video ? playableBlob(value, file) : value;
      if (!signal?.aborted) setBlob(media);
      return media;
    });
    void started.catch(() => { if (request.current === started) request.current = undefined; });
    return started;
  }

  function fail() {
    setFailed(true);
    setPlayWanted(false);
  }

  async function preview() {
    const signal = lifetime.current?.signal;
    if (!signal || previewing.current === signal) return;
    previewing.current = signal;
    try {
      await limited(signal, async () => {
        const media = await load();
        const value = await (video
          ? import("./video-send").then(({ videoStill }) => videoStill(media))
          : import("./pdf-page").then(({ pdfStill }) => pdfStill(media))
        ).catch(() => undefined);
        if (!signal.aborted) setStill(value);
      });
    } catch {
      if (!signal.aborted) fail();
    } finally {
      if (previewing.current === signal) previewing.current = undefined;
    }
  }

  useEffect(() => {
    const controller = new AbortController();
    lifetime.current = controller;
    return () => {
      controller.abort();
      request.current = undefined;
    };
  }, [file.url]);
  useEffect(() => {
    const signal = lifetime.current?.signal;
    if (!shown || !signal) return;
    if (image) void load().catch(() => { if (!signal.aborted) fail(); });
    else void preview();
  }, [file.url, shown]);

  async function withFile(use: (media: Blob) => void) {
    const signal = lifetime.current?.signal;
    setFailed(false);
    try {
      const media = await load();
      if (signal?.aborted) return;
      if ((video || pdf) && !still) void preview();
      use(media);
    } catch {
      if (!signal?.aborted) fail();
    }
  }
  const download = () => withFile((media) => {
    const url = URL.createObjectURL(media);
    const link = document.createElement("a");
    link.href = url;
    link.download = file.name;
    link.click();
    setTimeout(() => URL.revokeObjectURL(url), 1000);
  });
  function play() {
    setPlayWanted(true);
    void withFile(() => undefined);
  }
  const playing = video && !!src && !undecodable;
  return (
    <VStack ref={element} gap={2} hAlign="start">
      {image && src ? <img src={src} alt={file.name} className="shared-image" /> : null}
      {playing && <video src={`${src}#t=0.001`} poster={picture} className="shared-image" controls playsInline autoPlay={playWanted} preload="auto"
        aria-label={file.name} onError={() => setUndecodable(true)} />}
      {video && !playing && !undecodable && <VStack className="file-card">
        <Button label={t("video.videoName", { name: file.name })} variant="secondary" width="100%" style={{ height: "auto", textAlign: "start" }}
          aria-busy={playWanted} onClick={play}>
          <VStack as="span" className="file-card-body">
            <VStack as="span" className="file-card-page" hAlign="center" vAlign="center">
              {playWanted ? <Spinner aria-label={t("video.loading")} /> : <Play size={36} aria-hidden="true" />}
            </VStack>
            <HStack as="span" gap={3} vAlign="center" className="file-card-content">
              <FileTypeTile name={file.name} mediaType={file.mimeType} />
              <VStack as="span" className="file-card-text"><strong className="file-card-name">{file.name}</strong></VStack>
              {near && !failed && !playWanted && <Spinner size="sm" aria-label={t("video.loading")} />}
            </HStack>
          </VStack>
        </Button>
      </VStack>}
      {video && undecodable && <>
        <HStack gap={3} vAlign="center">
          <FileTypeTile name={file.name} mediaType={file.mimeType} />
          <strong className="file-card-name">{file.name}</strong>
        </HStack>
        <ErrorNotice error={t("video.couldNotPlay")} />
      </>}
      {!video && (!image || failed) && <VStack className="file-card">
        <Button label={file.name} variant="secondary" width="100%" style={{ height: "auto", textAlign: "start" }}
          clickAction={() => pdf ? withFile(() => setViewing(true)) : download()}>
          <VStack as="span" className="file-card-body">
            {picture && <VStack as="span" className="file-card-page" aria-hidden="true"><img src={picture} alt="" /></VStack>}
            <HStack as="span" gap={3} vAlign="center" className="file-card-content">
              <FileTypeTile name={file.name} mediaType={file.mimeType} />
              <VStack as="span" className="file-card-text"><strong className="file-card-name">{file.name}</strong></VStack>
            </HStack>
          </VStack>
        </Button>
      </VStack>}
      {(video || pdf) && <Button label={t("content.download")} aria-label={t("content.downloadName", { name: file.name })}
        icon={<Download />} variant="ghost" clickAction={download} />}
      {failed && <ErrorNotice error={t(video ? "video.downloadFailed" : "sharePage.downloadUnavailable")} />}
      {viewing && blob && <SharedPdf blob={blob} name={file.name} download={download} close={() => setViewing(false)} />}
    </VStack>
  );
}

function SharedPdf({ blob, name, download, close }: { blob: Blob; name: string; download: () => Promise<void>; close: () => void }) {
  const [failed, setFailed] = useState(false);
  function openWindow() {
    setFailed(false);
    try { showBrowserFile(blob, "application/pdf", undefined, t("drive.previewFailed")); }
    catch { setFailed(true); }
  }
  return <Dialog isOpen onOpenChange={(open) => !open && close()} width="min(52rem, calc(100vw - var(--spacing-6)))">
    <DialogHeader title={name} onOpenChange={(open) => !open && close()} />
    <DialogBody className="drive-document">
      <Suspense fallback={<Loading />}><DrivePdf blob={blob} name={name} /></Suspense>
      {failed && <ErrorNotice error={t("drive.previewFailed")} />}
    </DialogBody>
    <DialogFooter wrap="wrap">
      <Button label={t("drive.openNewWindow")} variant="secondary" onClick={openWindow} />
      <Button label={t("content.download")} icon={<Download />} variant="secondary" clickAction={download} />
      <Button label={t("drive.done")} variant="ghost" onClick={close} />
    </DialogFooter>
  </Dialog>;
}
