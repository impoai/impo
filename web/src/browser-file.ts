export function showBrowserFile(blob: Blob, mediaType: string, pendingViewer: Window | undefined, error: string) {
  if (pendingViewer?.closed) return;
  const url = URL.createObjectURL(blob.slice(0, blob.size, mediaType));
  try {
    const viewer = pendingViewer ?? window.open(url, `impo-file-viewer-${crypto.randomUUID()}`);
    if (!viewer) throw new Error(error);
    viewer.opener = null;
    if (pendingViewer) viewer.location.replace(url);
    const check = window.setInterval(() => {
      if (!viewer.closed) return;
      window.clearInterval(check);
      URL.revokeObjectURL(url);
    }, 1000);
  } catch (failure) {
    URL.revokeObjectURL(url);
    throw failure;
  }
}
