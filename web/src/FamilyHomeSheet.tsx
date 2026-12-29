import { t } from "./i18n/runtime";
import { useRef, type ReactNode, type Ref } from "react";
import { VStack } from "@astryxdesign/core/Layout";
import { useNavigate } from "react-router";
import { gadgetPage } from "./gadget-navigation";

const tapDistance = 8;
type Press = {
  pointerId: number;
  x: number;
  y: number;
  row: HTMLElement;
  dragged: boolean;
};

/** The Home list keeps taps distinct from scrolling, even if the browser loses the subsequent click. */
export function FamilyHomeSheet({ children, listRef }: { children: ReactNode; listRef?: Ref<HTMLElement> }) {
  const navigate = useNavigate();
  const press = useRef<Press | null>(null);
  const suppressClick = useRef(false);
  const moved = (value: Press, x: number, y: number) =>
    Math.hypot(x - value.x, y - value.y) > tapDistance;
  return (
    <VStack
      ref={listRef}
      className="family-location-list"
      gap={1}
      aria-label={t("app.home")}
      onPointerDownCapture={(event) => {
        if (press.current && press.current.pointerId !== event.pointerId) {
          press.current = null;
          suppressClick.current = true;
          return;
        }
        suppressClick.current = false;
        if (event.button !== 0 || event.isPrimary === false) return;
        const row =
          event.target instanceof Element
            ? event.target.closest<HTMLElement>("[data-family-gadget]")
            : null;
        if (!row || !event.currentTarget.contains(row)) return;
        press.current = {
          pointerId: event.pointerId,
          x: event.clientX,
          y: event.clientY,
          row,
          dragged: false,
        };
        // Keep the release with the original row if focus or the sheet moves beneath the pointer.
        row.setPointerCapture?.(event.pointerId);
      }}
      onPointerMoveCapture={(event) => {
        const current = press.current;
        if (
          current?.pointerId === event.pointerId &&
          moved(current, event.clientX, event.clientY)
        )
          current.dragged = true;
      }}
      onPointerCancelCapture={(event) => {
        if (press.current?.pointerId === event.pointerId) {
          press.current = null;
          suppressClick.current = true;
        }
      }}
      onLostPointerCapture={(event) => {
        if (press.current?.pointerId === event.pointerId) {
          press.current = null;
          suppressClick.current = true;
        }
      }}
      onPointerUpCapture={(event) => {
        const current = press.current;
        if (!current || current.pointerId !== event.pointerId) return;
        press.current = null;
        suppressClick.current = true;
        if (
          current.dragged ||
          moved(current, event.clientX, event.clientY) ||
          !current.row.isConnected
        )
          return;
        const id = current.row.dataset.familyGadget;
        if (!id) return;
        const page = gadgetPage(id, true);
        navigate(page.pathname, { state: page.state });
      }}
      onClickCapture={(event) => {
        // A native click following pointer-up must not navigate twice. Keyboard/AT clicks have detail 0.
        if (suppressClick.current && event.detail > 0) {
          suppressClick.current = false;
          event.preventDefault();
          event.stopPropagation();
        }
      }}
    >
      {children}
    </VStack>
  );
}
