import { meteredFetch, NetworkMeter, networkBytes, networkPath } from "../../contracts/network-meter";
import { debugMode, subscribeDebugMode } from "./debug-mode";

export const networkMeter = new NetworkMeter();

function transferSize(address: string, started: number) {
  const url = new URL(address, location.href).href;
  const entries = performance.getEntriesByName(url, "resource") as PerformanceResourceTiming[];
  let closest: PerformanceResourceTiming | undefined;
  for (const entry of entries) {
    if (entry.initiatorType !== "fetch" || entry.transferSize <= 0 || entry.startTime < started - 1) continue;
    if (!closest || entry.startTime < closest.startTime) closest = entry;
  }
  return closest?.transferSize;
}

export function debugFetch(input: string | URL, init: RequestInit = {}, fetcher: typeof fetch = fetch, path?: string) {
  return networkMeter.enabled
    ? meteredFetch(networkMeter, fetcher, input, init, { path, wireBytes: transferSize })
    : fetcher(input, init);
}

function meterSocket(socket: WebSocket) {
  const url = new URL(socket.url);
  if (url.host !== location.host || !url.pathname.startsWith("/api/v1/")) return;
  const call = networkMeter.begin("GET", networkPath(url.pathname));
  if (!call) return;
  const send = socket.send.bind(socket);
  const close = socket.close.bind(socket);
  let cancelled = false;
  socket.addEventListener("open", () => call.status(101), { once: true });
  socket.addEventListener("message", (event) => {
    if (networkMeter.enabled) call.received(networkBytes(event.data));
  });
  socket.addEventListener("close", () => call.finish(cancelled), { once: true });
  socket.send = (body) => {
    send(body);
    if (networkMeter.enabled) call.sent(networkBytes(body));
  };
  socket.close = (code, reason) => {
    cancelled ||= socket.readyState === WebSocket.CONNECTING || socket.readyState === WebSocket.OPEN;
    close(code, reason);
  };
}

function watchSockets() {
  const NativeSocket = window.WebSocket;
  if (!NativeSocket) return;
  const MeteredSocket = new Proxy(NativeSocket, {
    construct(target, args, newTarget) {
      const socket = Reflect.construct(target, args, newTarget) as WebSocket;
      meterSocket(socket);
      return socket;
    },
  });
  window.WebSocket = MeteredSocket;
  return () => { if (window.WebSocket === MeteredSocket) window.WebSocket = NativeSocket; };
}

export function startNetworkDebug() {
  let detach: (() => void) | undefined;
  let applied: boolean | undefined;
  const change = () => {
    const enabled = debugMode.enabled();
    if (enabled === applied) return;
    applied = enabled;
    networkMeter.enable(enabled);
    if (enabled) detach = watchSockets();
    else { detach?.(); detach = undefined; }
    void window.impoDesktop?.networkDebug?.(enabled).catch(() => {});
  };
  change();
  return subscribeDebugMode(change);
}
