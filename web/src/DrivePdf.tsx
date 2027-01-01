import { useEffect, useRef, useState } from "react";
import { getDocument, GlobalWorkerOptions, PDFDataRangeTransport, type PDFDocumentProxy, type RenderTask } from "pdfjs-dist";
import workerURL from "pdfjs-dist/build/pdf.worker.min.mjs?url";
import { t } from "./i18n/runtime";
import { ErrorNotice, Loading, VStack } from "./ui";

GlobalWorkerOptions.workerSrc = workerURL;

export default function DrivePdf({ blob, name }: { blob: Blob; name: string }) {
  const [loaded, setLoaded] = useState<{ blob: Blob; pdf: PDFDocumentProxy; aspectRatio: number }>();
  const [failure, setFailure] = useState(false);
  useEffect(() => {
    setFailure(false);
    let disposed = false;
    let loading: ReturnType<typeof getDocument> | undefined;
    void (async () => {
      try {
        if (blob.size > 10 * 1024 * 1024) {
          const range = new PDFDataRangeTransport(blob.size, null, true);
          range.requestDataRange = (begin, end) => {
            void blob.slice(begin, end).arrayBuffer().then((bytes) => {
              if (!disposed) range.onDataRange(begin, new Uint8Array(bytes));
            }).catch(() => {
              if (disposed) return;
              setFailure(true);
              void loading?.destroy().catch(() => undefined);
            });
          };
          loading = getDocument({ range, rangeChunkSize: 256 * 1024, disableStream: true, disableAutoFetch: true, useWorkerFetch: false });
        } else {
          const data = await blob.arrayBuffer();
          if (disposed) return;
          loading = getDocument({ data, useWorkerFetch: false });
        }
        const pdf = await loading.promise;
        const first = await pdf.getPage(1);
        const { width, height } = first.getViewport({ scale: 1 });
        if (!disposed) setLoaded({ blob, pdf, aspectRatio: width / height });
      } catch {
        if (!disposed) setFailure(true);
      }
    })();
    return () => {
      disposed = true;
      void loading?.destroy().catch(() => undefined);
    };
  }, [blob]);

  if (failure) return <ErrorNotice error={t("drive.previewFailed")} />;
  if (loaded?.blob !== blob) return <Loading />;
  return <VStack gap={3} aria-label={name}>
    {Array.from({ length: loaded.pdf.numPages }, (_, i) =>
      <DrivePdfPage key={i} pdf={loaded.pdf} pageNumber={i + 1} aspectRatio={loaded.aspectRatio} />)}
  </VStack>;
}

function DrivePdfPage({ pdf, pageNumber, aspectRatio }: { pdf: PDFDocumentProxy; pageNumber: number; aspectRatio: number }) {
  const box = useRef<HTMLDivElement>(null);
  const canvas = useRef<HTMLCanvasElement>(null);
  const [near, setNear] = useState(typeof IntersectionObserver === "undefined");
  const [ratio, setRatio] = useState(aspectRatio);
  const [failed, setFailed] = useState(false);
  const [text, setText] = useState("");
  useEffect(() => {
    if (!box.current || typeof IntersectionObserver === "undefined") return;
    const observer = new IntersectionObserver(([entry]) => setNear(entry.isIntersecting), { rootMargin: "400px" });
    observer.observe(box.current);
    return () => observer.disconnect();
  }, []);
  useEffect(() => {
    const target = canvas.current;
    if (!near || !target || failed) return;
    let disposed = false;
    let render: RenderTask | undefined;
    void (async () => {
      try {
        const page = await pdf.getPage(pageNumber);
        if (disposed) return;
        const size = page.getViewport({ scale: 1 });
        const scale = Math.min(2, 1640 / Math.max(size.width, size.height));
        const viewport = page.getViewport({ scale });
        setRatio(size.width / size.height);
        target.width = Math.ceil(viewport.width);
        target.height = Math.ceil(viewport.height);
        render = page.render({ canvas: target, viewport });
        await render.promise;
        const content = await page.getTextContent().catch(() => undefined);
        if (content && !disposed) {
          setText(content.items.flatMap((item) => "str" in item ? [item.str] : []).join(" "));
        }
      } catch {
        if (!disposed) setFailed(true);
      }
    })();
    return () => { disposed = true; render?.cancel(); };
  }, [near, failed, pdf, pageNumber]);
  return <VStack ref={box} className="drive-pdf-sheet" role="group"
    aria-label={t("drive.pageNumber", { page: pageNumber, total: pdf.numPages })} style={{ aspectRatio: ratio }}>
    {failed ? <ErrorNotice error={t("drive.previewFailed")} /> :
      near && <canvas ref={canvas} className="drive-pdf-page" aria-hidden="true" />}
    {text && <p className="visually-hidden">{text}</p>}
  </VStack>;
}
