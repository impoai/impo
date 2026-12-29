import { useLayoutEffect, useState, type RefObject } from "react";

export type ScreenBox = { top: number; bottom: number; width: number; height: number };

export function nearScreen(box: ScreenBox, viewportHeight: number, margin: number) {
  return box.width > 0 && box.height > 0 && box.bottom > -margin && box.top < viewportHeight + margin;
}

type Watch = { element: Element; margin: number; near: () => void };

const watches = new Map<Element, Watch>();
const observers = new Map<number, IntersectionObserver>();
const passiveCapture = { capture: true, passive: true } as const;

export const onScreen = (element: Element, margin = 0) =>
  nearScreen(element.getBoundingClientRect(), window.innerHeight, margin);

const isNear = ({ element, margin }: Watch) => onScreen(element, margin);

function stop(watch: Watch) {
  if (watches.get(watch.element) !== watch) return;
  watches.delete(watch.element);
  observers.get(watch.margin)?.unobserve(watch.element);
  if (watches.size) return;
  document.removeEventListener("scroll", recheck, passiveCapture);
  document.removeEventListener("visibilitychange", recheck);
  window.removeEventListener("resize", recheck);
  window.removeEventListener("focus", recheck);
}

function reached(watch: Watch) {
  stop(watch);
  watch.near();
}

function recheck() {
  for (const watch of [...watches.values()]) if (isNear(watch)) reached(watch);
}

function observerFor(margin: number) {
  if (typeof IntersectionObserver === "undefined") return undefined;
  let observer = observers.get(margin);
  if (!observer) {
    observer = new IntersectionObserver((entries) => {
      for (const entry of entries) {
        const watch = watches.get(entry.target);
        if (watch && entry.isIntersecting) reached(watch);
      }
    }, { rootMargin: `${margin}px` });
    observers.set(margin, observer);
  }
  return observer;
}

export function watchNearScreen(element: Element, margin: number, near: () => void): () => void {
  const watch: Watch = { element, margin, near };
  if (isNear(watch)) {
    near();
    return () => {};
  }
  const previous = watches.get(element);
  if (previous) stop(previous);
  if (!watches.size) {
    document.addEventListener("scroll", recheck, passiveCapture);
    document.addEventListener("visibilitychange", recheck);
    window.addEventListener("resize", recheck);
    window.addEventListener("focus", recheck);
  }
  watches.set(element, watch);
  observerFor(margin)?.observe(element);
  return () => stop(watch);
}

export function useNearScreen(element: RefObject<Element | null>, margin: number, enabled = true) {
  const [near, setNear] = useState(false);
  useLayoutEffect(() => {
    const node = element.current;
    if (near || !enabled || !node) return;
    return watchNearScreen(node, margin, () => setNear(true));
  }, [element, margin, enabled, near]);
  return near;
}
