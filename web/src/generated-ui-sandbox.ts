import { widgetActivityRelay, widgetActivityScript, widgetPausedStyle } from "./generated-widget-activity";
const escapeAttribute = (value: string) =>
  value
    .replaceAll("&", "&amp;")
    .replaceAll('"', "&quot;")
    .replaceAll("<", "&lt;")
    .replaceAll(">", "&gt;");
export const gamePermissions =
  "camera 'none'; microphone 'none'; geolocation 'none'; clipboard-read 'none'; clipboard-write 'none'; payment 'none'; fullscreen 'none'; usb 'none'; serial 'none'; bluetooth 'none'";
/** The trusted outer document restricts navigation of the opaque inner game frame. */
export function gameDocument(html: string, theme: "light" | "dark") {
  const policy =
    "default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; img-src data:; font-src data:; frame-src about:; connect-src 'none'; base-uri 'none'; form-action 'none'; worker-src 'none'; media-src 'none'";
  const head = `<!doctype html><html><head><meta charset="utf-8"><meta name="referrer" content="no-referrer"><meta http-equiv="Content-Security-Policy" content="${policy}"><meta name="viewport" content="width=device-width,initial-scale=1">`;
  const game = `${head}<style>html{color-scheme:${theme}}body{margin:0;font:1rem/1.5 system-ui}button,input{font:inherit;min-height:2.75rem}canvas,svg,img{max-width:100%}*{box-sizing:border-box}${widgetPausedStyle}</style><script>${widgetActivityScript}</script></head><body>${html}</body></html>`;
  // The outer frame contains no generated markup or code except an escaped srcdoc value.
  // Neither frame has allow-same-origin, navigation, popup, form or download privileges.
  return `${head}<style>html,body,iframe{margin:0;width:100%;height:100%;border:0;display:block}</style><script>${widgetActivityRelay}</script></head><body><iframe title="Interactive game" sandbox="allow-scripts" allow="${gamePermissions}" referrerpolicy="no-referrer" srcdoc="${escapeAttribute(game)}"></iframe></body></html>`;
}
