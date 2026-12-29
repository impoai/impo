import { useId, type ComponentProps, type MouseEvent, type ReactNode } from "react";
import { Button } from "@astryxdesign/core/Button";
import { SidebarTip } from "./AppSidebar";
import { useGadgets } from "./session";
import { gadgetsHint } from "./sidebar-model";

export const plainClick = (event: MouseEvent<Element>) =>
  event.button === 0 &&
  !event.metaKey &&
  !event.ctrlKey &&
  !event.shiftKey &&
  !event.altKey;

export function SidebarPageRow({
  href,
  label,
  name,
  icon,
  hint,
  selected = false,
  end,
  trailing,
  onClick,
  testId,
}: {
  href?: string;
  label: string;
  name?: string;
  icon: ReactNode;
  hint?: string;
  selected?: boolean;
  end?: ReactNode;
  trailing?: ReactNode;
  onClick?: (event: MouseEvent<Element>) => void;
  testId?: string;
}) {
  const hintId = useId();
  const row = (
    <Button
      label={name ?? label}
      variant="sidebar-page"
      className="sidebar-row"
      href={href}
      aria-current={selected ? "page" : undefined}
      aria-describedby={hint ? hintId : undefined}
      data-testid={testId}
      onClick={onClick}
    >
      <span className="sidebar-page-inner">
        <span className="sidebar-page-icon">{icon}</span>
        <span className="sidebar-page-text">
          <span className="sidebar-page-title">{label}</span>
          {hint && (
            <span id={hintId} className="sidebar-page-hint">
              {hint}
            </span>
          )}
        </span>
        {end && <span className="sidebar-page-end">{end}</span>}
      </span>
    </Button>
  );
  if (!trailing) return row;
  return (
    <div className="sidebar-page-line">
      {row}
      {trailing}
    </div>
  );
}

export function SidebarGadgetsRow(
  props: Omit<ComponentProps<typeof SidebarPageRow>, "hint">,
) {
  return (
    <SidebarPageRow
      {...props}
      hint={gadgetsHint(useGadgets().data?.gadgets)}
    />
  );
}

export function SidebarIcon({
  href,
  label,
  name,
  icon,
  selected = false,
  pressed,
  count,
  dot = false,
  onClick,
  testId,
}: {
  href?: string;
  label: string;
  name?: string;
  icon: ReactNode;
  selected?: boolean;
  pressed?: boolean;
  count?: string;
  dot?: boolean;
  onClick?: (event: MouseEvent<Element>) => void;
  testId?: string;
}) {
  return (
    <SidebarTip collapsed label={label}>
      <span className="button-mark">
        <Button
          label={name ?? label}
          icon={icon}
          isIconOnly
          variant="toolbar"
          href={href}
          aria-current={selected ? "page" : undefined}
          aria-pressed={pressed}
          data-testid={testId}
          onClick={onClick}
        />
        {count ? (
          <span className="sidebar-item-count" aria-hidden>
            {count}
          </span>
        ) : dot ? (
          <span className="sidebar-item-dot" aria-hidden />
        ) : null}
      </span>
    </SidebarTip>
  );
}
