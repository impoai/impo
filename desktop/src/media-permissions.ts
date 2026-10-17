export interface RendererPermissionInput {
  permission: string;
  owned: boolean;
  mainFrameURL: string;
  requestingURL?: string;
  isMainFrame?: boolean;
  requestingOrigin?: string;
  securityOrigin?: string;
  embeddingOrigin?: string;
  mediaTypes?: readonly string[];
}

function parseURL(value: string | undefined): URL | undefined {
  if (!value) return undefined;
  try {
    const url = new URL(value);
    if (!['https:', 'http:'].includes(url.protocol) || url.username || url.password) return undefined;
    return url;
  } catch { return undefined; }
}

/** Authorize the bundled main document, independently of the OS microphone grant. */
export function rendererPermissionAllowed(input: RendererPermissionInput, applicationOrigin: string): boolean {
  if (!input.owned || input.isMainFrame !== true) return false;
  const origin = parseURL(applicationOrigin)?.origin;
  if (!origin) return false;
  const trustedDocument = (value: string | undefined): boolean => {
    const url = parseURL(value);
    return !!url && url.origin === origin && (url.pathname === '/app' || url.pathname.startsWith('/app/'));
  };
  if (!trustedDocument(input.mainFrameURL) || !trustedDocument(input.requestingURL)) return false;
  for (const suppliedOrigin of [input.requestingOrigin, input.securityOrigin, input.embeddingOrigin]) {
    if (suppliedOrigin !== undefined && parseURL(suppliedOrigin)?.origin !== origin) return false;
  }
  if (input.permission === 'clipboard-sanitized-write') return true;
  // Electron uses one audio entry for microphone requests/checks. Unknown media
  // details must not accidentally authorize a camera or a display-capture request.
  return input.permission === 'media' && input.mediaTypes?.length === 1 && input.mediaTypes[0] === 'audio';
}
