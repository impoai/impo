import { useEffect, useRef } from "react";
import { goesBack, swipeDecision, swipeEdge } from "./sidebar-model";

const held = '.chat-composer-dock,input,textarea,select,video,audio,iframe,canvas,[contenteditable="true"],[role="slider"],dialog,[role="dialog"],[role="menu"]';
const settling = 180;

export function swipeBackStrength(travel: number, width: number): number {
  if (width <= 0) return 0;
  const moved = travel / width;
  return moved < 0 ? Math.max(0, 0.5 + moved / 0.06) : Math.min(1, 0.5 + moved);
}

function scrollsSideways(target: Element, page: Element): boolean {
  for (let element: Element | null = target; element && element !== page; element = element.parentElement) {
    if (element.scrollWidth <= element.clientWidth + 1) continue;
    const { overflowX } = getComputedStyle(element);
    if (overflowX === "auto" || overflowX === "scroll") return true;
  }
  return false;
}

function setStrength(blur: HTMLElement, strength: number) {
  blur.style.setProperty("--swipe-back", strength.toFixed(3));
}

function showBlur(): HTMLElement {
  const blur = document.createElement("div");
  blur.className = "swipe-back-blur";
  blur.setAttribute("aria-hidden", "true");
  blur.append(document.createElement("i"), document.createElement("i"));
  setStrength(blur, 0.5);
  document.body.append(blur);
  return blur;
}

function clearBlur(blur: HTMLElement) {
  setStrength(blur, 0);
  setTimeout(() => blur.remove(), settling);
}

export function useSwipeBackFromChat(enabled: boolean, goBack: () => void) {
  const latest = useRef(goBack);
  latest.current = goBack;
  useEffect(() => {
    if (!enabled) return;
    let swipe: {
      pointer: number;
      target: Element;
      page: Element;
      x: number;
      y: number;
      time: number;
      from: number;
      lastX: number;
      lastTime: number;
      velocity: number;
      blur?: HTMLElement;
    } | undefined;
    let leaving: HTMLElement | undefined;
    const drop = () => {
      if (swipe?.blur) clearBlur(swipe.blur);
      swipe = undefined;
    };
    const down = (event: PointerEvent) => {
      if (swipe || leaving) return drop();
      if (event.pointerType !== "touch" || !event.isPrimary || event.clientX < swipeEdge) return;
      const target = event.target instanceof Element ? event.target : undefined;
      const page = target?.closest('.chat-page[data-conversation="main"]');
      if (!target || !page || target.closest(held)) return;
      swipe = {
        pointer: event.pointerId, target, page, x: event.clientX, y: event.clientY, time: event.timeStamp,
        from: event.clientX, lastX: event.clientX, lastTime: event.timeStamp, velocity: 0,
      };
    };
    const move = (event: PointerEvent) => {
      if (swipe?.pointer !== event.pointerId) return;
      if (!swipe.blur) {
        const decision = swipeDecision("rightward", swipe.x, event.clientX - swipe.x, event.clientY - swipe.y);
        if (decision === "wait") return;
        if (decision === "leave" || event.timeStamp - swipe.time > 500 ||
          window.getSelection()?.isCollapsed === false || scrollsSideways(swipe.target, swipe.page)) {
          swipe = undefined;
          return;
        }
        swipe.from = event.clientX;
        swipe.blur = showBlur();
      }
      const elapsed = event.timeStamp - swipe.lastTime;
      if (elapsed > 0) swipe.velocity = ((event.clientX - swipe.lastX) / elapsed) * 1000;
      swipe.lastX = event.clientX;
      swipe.lastTime = event.timeStamp;
      setStrength(swipe.blur, swipeBackStrength(event.clientX - swipe.from, window.innerWidth));
    };
    const up = (event: PointerEvent) => {
      if (swipe?.pointer !== event.pointerId) return;
      const { blur, x, velocity, lastTime } = swipe;
      const still = event.timeStamp - lastTime > 100;
      if (!blur || !goesBack(event.clientX - x, still ? 0 : velocity)) return drop();
      swipe = undefined;
      leaving = blur;
      setStrength(blur, 1);
      setTimeout(() => {
        if (leaving !== blur) return;
        leaving = undefined;
        clearBlur(blur);
      }, 600);
      latest.current();
    };
    const cancel = (event: PointerEvent) => {
      if (swipe?.pointer === event.pointerId) drop();
    };
    document.addEventListener("pointerdown", down, { passive: true });
    document.addEventListener("pointermove", move, { passive: true });
    document.addEventListener("pointerup", up);
    document.addEventListener("pointercancel", cancel);
    return () => {
      document.removeEventListener("pointerdown", down);
      document.removeEventListener("pointermove", move);
      document.removeEventListener("pointerup", up);
      document.removeEventListener("pointercancel", cancel);
      drop();
      if (leaving) clearBlur(leaving);
      leaving = undefined;
    };
  }, [enabled]);
}
