import { createContext, useContext, useLayoutEffect, useMemo, useRef, useState, type ReactNode } from "react";
import { createPortal } from "react-dom";

type ColumnHome = {
  node: HTMLElement;
  claim: () => void;
  restore: () => void;
};

const Home = createContext<ColumnHome | undefined>(undefined);

export function AccountColumn({ column, children }: { column: ReactNode; children: ReactNode }) {
  const [node] = useState(() => {
    const element = document.createElement("div");
    element.className = "account-column";
    return element;
  });
  const [claimed, setClaimed] = useState(false);
  const offsets = useRef(new Map<Element, { top: number; left: number }>());
  useLayoutEffect(() => {
    const keep = (event: Event) => {
      if (event.target instanceof Element && node.contains(event.target))
        offsets.current.set(event.target, { top: event.target.scrollTop, left: event.target.scrollLeft });
    };
    node.addEventListener("scroll", keep, { capture: true, passive: true });
    return () => node.removeEventListener("scroll", keep, { capture: true });
  }, [node]);
  const home = useMemo<ColumnHome>(() => ({
    node,
    claim: () => setClaimed(true),
    restore: () => {
      for (const [element, { top, left }] of offsets.current) {
        if (!node.contains(element)) offsets.current.delete(element);
        else if (element.scrollTop !== top || element.scrollLeft !== left) element.scrollTo({ top, left });
      }
    },
  }), [node]);
  return (
    <Home.Provider value={home}>
      {children}
      {claimed && createPortal(column, node)}
    </Home.Provider>
  );
}

export function AccountColumnSlot() {
  const home = useContext(Home);
  const place = useRef<HTMLDivElement>(null);
  useLayoutEffect(() => home?.claim(), [home]);
  useLayoutEffect(() => {
    const target = place.current;
    if (!home || !target) return;
    target.appendChild(home.node);
    home.restore();
    return () => {
      if (home.node.parentNode === target) target.removeChild(home.node);
    };
  }, [home]);
  return <div ref={place} className="account-column-slot" />;
}
