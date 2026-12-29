import {
  createContext,
  useContext,
  useEffect,
  useState,
  type ReactNode,
} from "react";
import { Tooltip } from "@astryxdesign/core/Tooltip";
import type { ControlMark } from "./read-state-logic";

export const wideLayoutQuery = "(min-width: 960px)";
export const phoneLayoutQuery = "(max-width: 767px)";

export function useMediaQuery(query: string) {
  const [matches, setMatches] = useState(
    () => typeof matchMedia === "function" && matchMedia(query).matches,
  );
  useEffect(() => {
    if (typeof matchMedia !== "function") return;
    const list = matchMedia(query);
    const change = () => setMatches(list.matches);
    change();
    list.addEventListener("change", change);
    return () => list.removeEventListener("change", change);
  }, [query]);
  return matches;
}

const collapsedKey = "impo.sidebar.collapsed";
export function storedSidebarCollapsed() {
  try {
    return localStorage.getItem(collapsedKey) === "true";
  } catch {
    return false;
  }
}
export function storeSidebarCollapsed(value: boolean) {
  try {
    localStorage.setItem(collapsedKey, String(value));
  } catch {
    // A per-viewer convenience: the sidebar opens expanded next time.
  }
}

export const SidebarControl = createContext<{
  label: string;
  toggle: () => void;
  pageButton: boolean;
  columns?: boolean;
  noMenu?: boolean;
} | null>(null);
export const useSidebarControl = () => useContext(SidebarControl);

export const MenuCount = createContext<ControlMark>("none");
export const useMenuCount = () => useContext(MenuCount);

/** A label beside an icon-only control, shown only while the sidebar is collapsed. */
export function SidebarTip({
  collapsed,
  label,
  children,
}: {
  collapsed: boolean;
  label: string;
  children: ReactNode;
}) {
  if (!collapsed) return <>{children}</>;
  return (
    <Tooltip content={label} placement="end" delay={150}>
      {children}
    </Tooltip>
  );
}
