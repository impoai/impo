import {
  createContext,
  useContext,
  useEffect,
  useState,
  type MouseEvent,
  type ReactNode,
} from "react";
import { Tooltip } from "@astryxdesign/core/Tooltip";

/** Rebyte's frame (cctools ThreeColumnLayout): a fixed sidebar from 960px (Rebyte: 1280px), a drawer below it. */
export const wideLayoutQuery = "(min-width: 960px)";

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

/**
 * How a page's menu button reaches the sidebar: collapse or expand it on a wide window,
 * open the drawer on a narrower one. `null` on phones, where the button keeps its own route.
 */
export const SidebarControl = createContext<{
  label: string;
  toggle: () => void;
} | null>(null);
export const useSidebarControl = () => useContext(SidebarControl);

export const MenuCount = createContext(0);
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

/** Rebyte's SidebarNavItem: 36px row, 14px label, a 2px bar and a tint when selected. */
export function SidebarItem({
  href,
  label,
  icon,
  selected = false,
  collapsed,
  endContent,
  dot = false,
  count,
  ariaLabel,
  onClick,
  testId,
}: {
  href?: string;
  label: string;
  icon: ReactNode;
  selected?: boolean;
  collapsed: boolean;
  endContent?: ReactNode;
  /** Today's red dot that stays on the icon while the label is hidden (contracts/read-state.md, Unread marks). */
  dot?: boolean;
  /** A red count on the icon while collapsed: Main Chat's unread chat, or connections that need reconnecting; it wins over `dot`. */
  count?: string;
  ariaLabel?: string;
  onClick?: (event: MouseEvent<Element>) => void;
  testId?: string;
}) {
  const content = (
    <>
      <span className="sidebar-item-icon">
        {icon}
        {collapsed && count ? (
          <span className="sidebar-item-count" aria-hidden>{count}</span>
        ) : collapsed && dot ? (
          <span className="sidebar-item-dot" aria-hidden />
        ) : null}
      </span>
      {!collapsed && <span className="sidebar-item-label">{label}</span>}
      {!collapsed && endContent && (
        <span className="sidebar-item-end">{endContent}</span>
      )}
    </>
  );
  const shared = {
    className: "sidebar-item",
    "aria-label": ariaLabel ?? (collapsed ? label : undefined),
    "aria-current": selected ? ("page" as const) : undefined,
    "data-collapsed": collapsed || undefined,
    "data-testid": testId,
    onClick,
  };
  return (
    <SidebarTip collapsed={collapsed} label={label}>
      {href ? (
        <a href={href} {...shared}>
          {content}
        </a>
      ) : (
        <button type="button" {...shared}>
          {content}
        </button>
      )}
    </SidebarTip>
  );
}
