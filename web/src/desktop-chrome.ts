import { useEffect, useRef } from "react";
import type { DesktopConfirm } from "../../contracts/desktop";
import { useMediaQuery, wideLayoutQuery } from "./AppSidebar";

export const macDesktop = typeof window !== "undefined" && window.impoDesktop?.platform === "darwin";

export function useDesktopLayout() {
  const wide = useMediaQuery(wideLayoutQuery);
  return macDesktop || wide;
}

export function startDesktopChrome() {
  const bridge = window.impoDesktop;
  if (!macDesktop || !bridge) return;
  const root = document.documentElement;
  root.dataset.desktop = "mac";
  let told = false;
  const show = (fullScreen: boolean) => root.toggleAttribute("data-full-screen", fullScreen);
  bridge.onFullScreen?.((fullScreen) => {
    told = true;
    show(fullScreen);
  });
  void bridge.fullScreen?.().then((fullScreen) => { if (!told) show(fullScreen); }).catch(() => {});
}

const dialogText = (value: string, maximum = 4000) => value.trim().slice(0, maximum);

export async function nativeConfirm({ title, detail, confirm }: DesktopConfirm) {
  const ask = window.impoDesktop?.confirm;
  if (!ask) return false;
  return ask({ title: dialogText(title, 500), confirm: dialogText(confirm, 100), ...(detail?.trim() ? { detail: dialogText(detail) } : {}) });
}

export async function nativeAlert(title: string, error: unknown) {
  const detail = error instanceof Error ? error.message : String(error ?? "");
  await window.impoDesktop?.alert?.({ title: dialogText(title, 500), ...(detail.trim() ? { detail: dialogText(detail) } : {}) }).catch(() => {});
}

export function useNativeConfirm(open: boolean, text: DesktopConfirm, action: () => unknown, close: () => void) {
  const latest = useRef({ text, action, close });
  latest.current = { text, action, close };
  useEffect(() => {
    if (!open || !macDesktop) return;
    let current = true;
    void (async () => {
      const { text: asked } = latest.current;
      try {
        if (await nativeConfirm(asked)) await latest.current.action();
      } catch (error) {
        await nativeAlert(asked.title, error);
      }
      if (current) latest.current.close();
    })();
    return () => { current = false; };
  }, [open]);
}
