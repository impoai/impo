import { debugFetch } from "../network-debug";
import { acceptLanguage } from "../i18n/runtime";

export async function fetchPublicMedia(
  url: string,
  signal?: AbortSignal,
  fetcher: typeof fetch = fetch,
): Promise<Blob> {
  const resolved = new URL(url, location.origin);
  if (resolved.origin !== location.origin || !resolved.pathname.startsWith("/api/v1/") || resolved.username || resolved.password)
    throw new Error("Invalid media endpoint");
  const response = await debugFetch(resolved, {
    headers: acceptLanguage(),
    credentials: "omit",
    redirect: "error",
    signal,
  }, fetcher);
  if (!response.ok) {
    await response.body?.cancel();
    throw new Error(String(response.status));
  }
  return response.blob();
}
