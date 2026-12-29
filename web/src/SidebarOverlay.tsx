import { t } from "./i18n/runtime";
import {
  useEffect,
  useRef,
  useState,
  type MouseEvent,
  type PointerEvent,
  type ReactNode,
  type SyntheticEvent,
} from "react";
import { X } from "lucide-react";
import {
  LayerDepthProvider,
  useLayerDismissal,
} from "@astryxdesign/core/Layer";
import { Button } from "./ui";
import {
  goesBack,
  settlesOpen,
  swipeDecision,
  type SidebarPage,
  type SidebarSwipe,
} from "./sidebar-model";

const closingTime = 180;

let swallowing: (() => void) | undefined;

export function swallowNextClick() {
  swallowing?.();
  const swallow = (event: Event) => {
    event.preventDefault();
    event.stopPropagation();
    stop();
  };
  const stop = () => {
    clearTimeout(timer);
    window.removeEventListener("click", swallow, true);
    if (swallowing === stop) swallowing = undefined;
  };
  const timer = setTimeout(stop, 400);
  window.addEventListener("click", swallow, true);
  swallowing = stop;
}

export function useSidebarEdgeSwipe(
  enabled: boolean,
  open: boolean,
  onOpen: () => void,
) {
  const latest = useRef({ open, onOpen });
  latest.current = { open, onOpen };
  useEffect(() => {
    if (!enabled) return;
    let touch: { id: number; x: number; y: number; taken: boolean } | undefined;
    const begin = (event: TouchEvent) => {
      const first = event.touches.length === 1 ? event.touches[0] : undefined;
      const inLayer =
        event.target instanceof Element &&
        !!event.target.closest('dialog,[role="dialog"]');
      touch =
        first && !inLayer && !latest.current.open && swipeDecision("fromEdge", first.clientX, 0, 0) !== "leave"
          ? { id: first.identifier, x: first.clientX, y: first.clientY, taken: false }
          : undefined;
    };
    const follow = (event: TouchEvent) => {
      const start = touch;
      const point = start && Array.from(event.changedTouches).find((item) => item.identifier === start.id);
      if (!start || !point) return;
      if (start.taken) {
        if (event.cancelable) event.preventDefault();
        return;
      }
      const decision = swipeDecision("fromEdge", start.x, point.clientX - start.x, point.clientY - start.y);
      if (decision === "wait") return;
      if (decision === "leave") {
        touch = undefined;
        return;
      }
      start.taken = true;
      if (event.cancelable) event.preventDefault();
      swallowNextClick();
      latest.current.onOpen();
    };
    const end = (event: TouchEvent) => {
      const start = touch;
      if (!start || !Array.from(event.changedTouches).some((item) => item.identifier === start.id)) return;
      touch = undefined;
      if (start.taken) swallowNextClick();
    };
    document.addEventListener("touchstart", begin, { passive: true });
    document.addEventListener("touchmove", follow, { passive: false });
    document.addEventListener("touchend", end);
    document.addEventListener("touchcancel", end);
    return () => {
      document.removeEventListener("touchstart", begin);
      document.removeEventListener("touchmove", follow);
      document.removeEventListener("touchend", end);
      document.removeEventListener("touchcancel", end);
    };
  }, [enabled]);
}

export function SidebarOverlay({
  open,
  page,
  onClose,
  onBack,
  children,
}: {
  open: boolean;
  page: SidebarPage;
  onClose: () => void;
  onBack: () => void;
  children: ReactNode;
}) {
  const dialog = useRef<HTMLDialogElement>(null);
  const touch = useRef<{
    pointer: number;
    x: number;
    y: number;
    swipe?: SidebarSwipe | "leave";
    lastX: number;
    lastTime: number;
    velocity: number;
  } | null>(null);
  const [shown, setShown] = useState(open);
  if (open && !shown) setShown(true);
  const { shouldDismissOnCloseRequest } = useLayerDismissal({
    isActive: open,
    onDismiss: onClose,
    getContainer: () => dialog.current,
  });
  useEffect(() => {
    const element = dialog.current;
    if (!element) return;
    if (open) {
      element.removeAttribute("data-closing");
      if (!element.open) element.showModal?.();
      return;
    }
    if (!element.open) return setShown(false);
    element.setAttribute("data-closing", "");
    const still =
      typeof matchMedia === "function" &&
      matchMedia("(prefers-reduced-motion: reduce)").matches;
    const timer = setTimeout(
      () => {
        element.removeAttribute("data-closing");
        element.close();
        setShown(false);
      },
      still ? 0 : closingTime,
    );
    return () => clearTimeout(timer);
  }, [open]);
  useEffect(() => {
    const element = dialog.current;
    return () => {
      if (element?.open) element.close();
    };
  }, []);
  const release = () => {
    touch.current = null;
    dialog.current?.removeAttribute("data-dragging");
    dialog.current?.style.removeProperty("--sidebar-drag");
  };
  const cancel = (event: SyntheticEvent<HTMLDialogElement>) => {
    event.preventDefault();
    if (shouldDismissOnCloseRequest()) onClose();
  };
  const outside = (event: MouseEvent<HTMLDialogElement>) => {
    if (event.target === event.currentTarget) onClose();
  };
  const down = (event: PointerEvent<HTMLDialogElement>) => {
    if (event.pointerType === "mouse" || touch.current) return;
    touch.current = {
      pointer: event.pointerId,
      x: event.clientX,
      y: event.clientY,
      lastX: event.clientX,
      lastTime: event.timeStamp,
      velocity: 0,
    };
  };
  const move = (event: PointerEvent<HTMLDialogElement>) => {
    const start = touch.current;
    if (start?.pointer !== event.pointerId || start.swipe === "leave") return;
    const dx = event.clientX - start.x;
    if (!start.swipe) {
      const left = event.currentTarget.getBoundingClientRect().left;
      const swipes: SidebarSwipe[] =
        page === "more" ? ["fromEdge", "leftward"] : ["leftward"];
      const decisions = swipes.map((swipe) =>
        swipeDecision(swipe, start.x - left, dx, event.clientY - start.y),
      );
      const taken = swipes.find((_, index) => decisions[index] === "take");
      if (!taken) {
        if (decisions.every((decision) => decision === "leave"))
          start.swipe = "leave";
        return;
      }
      start.swipe = taken;
    }
    const elapsed = event.timeStamp - start.lastTime;
    if (elapsed > 0)
      start.velocity = ((event.clientX - start.lastX) / elapsed) * 1000;
    start.lastX = event.clientX;
    start.lastTime = event.timeStamp;
    if (start.swipe !== "leftward") return;
    event.currentTarget.setAttribute("data-dragging", "");
    event.currentTarget.style.setProperty(
      "--sidebar-drag",
      `${Math.min(0, dx)}px`,
    );
  };
  const up = (event: PointerEvent<HTMLDialogElement>) => {
    const start = touch.current;
    if (start?.pointer !== event.pointerId) return;
    const dx = event.clientX - start.x;
    const closes =
      start.swipe === "leftward" &&
      !settlesOpen(event.currentTarget.clientWidth, dx, start.velocity);
    const back = start.swipe === "fromEdge" && goesBack(dx, start.velocity);
    if (start.swipe === "leftward" || start.swipe === "fromEdge")
      swallowNextClick();
    if (closes) event.currentTarget.setAttribute("data-closing", "");
    release();
    if (closes) onClose();
    else if (back) onBack();
  };
  return (
    <dialog
      ref={dialog}
      className="sidebar-overlay"
      aria-label={t("sidebarOverlay.sidebar")}
      data-testid="sidebar-overlay"
      onCancel={cancel}
      onClose={onClose}
      onClick={outside}
      onPointerDown={down}
      onPointerMove={move}
      onPointerUp={up}
      onPointerCancel={release}
    >
      <LayerDepthProvider>
        {shown && children}
        <Button
          label={t("sidebarOverlay.closeSidebar")}
          icon={<X />}
          isIconOnly
          variant="ghost"
          className="sidebar-close"
          data-testid="sidebar-close"
          onClick={onClose}
        />
      </LayerDepthProvider>
    </dialog>
  );
}
