import { getDocument, GlobalWorkerOptions } from "pdfjs-dist";
import workerURL from "pdfjs-dist/build/pdf.worker.min.mjs?url";

GlobalWorkerOptions.workerSrc = workerURL;

export async function pdfStill(blob: Blob): Promise<Blob | undefined> {
  const loading = getDocument({ data: await blob.arrayBuffer(), useWorkerFetch: false });
  try {
    const page = await (await loading.promise).getPage(1);
    const size = page.getViewport({ scale: 1 });
    const viewport = page.getViewport({ scale: 1000 / Math.max(size.width, size.height) });
    const canvas = document.createElement("canvas");
    canvas.width = Math.ceil(viewport.width);
    canvas.height = Math.ceil(viewport.height);
    await page.render({ canvas, viewport }).promise;
    return await new Promise((resolve) => canvas.toBlob((value) => resolve(value ?? undefined), "image/jpeg", 0.8));
  } finally {
    void loading.destroy().catch(() => undefined);
  }
}
