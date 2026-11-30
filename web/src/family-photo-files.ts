import { useContext, useEffect, useState } from "react";
import type { ImpoClient } from "./api/client";
import { SessionContext } from "./session";
import type { FamilyPhotoImage } from "./family-places";

// A Family photo's thumbnail, read with the viewer's own access (`GET /files/{fileId}` in the Family) and kept in
// memory while the page runs, per account and owner: nothing is stored on disk (iOS FamilyThumbnail).

const LIMIT = 600;
const urls = new Map<string, Promise<string>>();

/** The thumbnail's bytes as an object URL; a failed read is forgotten, so the next view tries again. */
export function thumbnailURL(api: ImpoClient, image: FamilyPhotoImage): Promise<string> {
  const key = `${api.scope}|${image.fileId}`;
  let found = urls.get(key);
  if (found) {
    // Most recently used last, so the oldest is the one let go.
    urls.delete(key);
    urls.set(key, found);
    return found;
  }
  found = api
    .response(`/files/${encodeURIComponent(image.fileId)}`)
    .then((response) => response.blob())
    .then((blob) => URL.createObjectURL(blob));
  found.catch(() => urls.delete(key));
  urls.set(key, found);
  while (urls.size > LIMIT) {
    const [oldest, url] = urls.entries().next().value!;
    urls.delete(oldest);
    void url.then(URL.revokeObjectURL, () => {});
  }
  return found;
}

/** Signing out or leaving the Family: its thumbnails go from memory. */
export function forgetThumbnails(scope?: string) {
  for (const [key, url] of urls)
    if (!scope || key.startsWith(`${scope}|`)) {
      urls.delete(key);
      void url.then(URL.revokeObjectURL, () => {});
    }
}

/** The thumbnail to draw: its URL once read, `failed` when it could not be read. */
export function useThumbnail(image: FamilyPhotoImage): { src?: string; failed: boolean } {
  const api = useContext(SessionContext)?.api;
  const [state, setState] = useState<{ fileId: string; src?: string; failed: boolean }>();
  useEffect(() => {
    if (!api) return setState({ fileId: image.fileId, failed: true });
    let current = true;
    thumbnailURL(api, image).then(
      (src) => current && setState({ fileId: image.fileId, src, failed: false }),
      () => current && setState({ fileId: image.fileId, failed: true }),
    );
    return () => {
      current = false;
    };
    // The file is what matters; the size fields of the same file never change.
  }, [api, image.fileId]);
  return state?.fileId === image.fileId ? state : { failed: false };
}
