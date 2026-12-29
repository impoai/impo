import { useLayoutEffect, type KeyboardEvent, type MouseEvent, type RefObject } from "react";

export function stepIndex(count: number, current: number, key: string): number | undefined {
  if (key !== "ArrowDown" && key !== "ArrowUp") return;
  if (current < 0 || current >= count) return;
  const next = current + (key === "ArrowDown" ? 1 : -1);
  return next < 0 || next >= count ? undefined : next;
}

let returning: { selector: string; key: string; until: number } | undefined;

export function moveInList(event: KeyboardEvent<HTMLElement>, rowSelector: string) {
  if (event.altKey || event.ctrlKey || event.metaKey || event.shiftKey || event.nativeEvent.isComposing) return;
  const rows = Array.from(event.currentTarget.querySelectorAll<HTMLElement>(rowSelector));
  const current = rows.findIndex((row) => row === event.target);
  if (current < 0) return;
  if (event.key === "Enter" || event.key === " ") {
    remember(rows[current], rowSelector);
    return;
  }
  const next = stepIndex(rows.length, current, event.key);
  if (event.key === "ArrowDown" || event.key === "ArrowUp") event.preventDefault();
  if (next !== undefined) rows[next].focus();
}

export function rememberRow(event: MouseEvent<HTMLElement>, rowSelector: string) {
  const row = event.target instanceof Element ? event.target.closest<HTMLElement>(rowSelector) : null;
  remember(row && event.currentTarget.contains(row) ? row : null, rowSelector);
}

function remember(row: HTMLElement | null, rowSelector: string) {
  const key = row?.dataset.rowKey;
  returning = key ? { selector: rowSelector, key, until: Date.now() + 2000 } : undefined;
}

export function useRowFocusReturn(list: RefObject<HTMLElement | null>, rowSelector: string) {
  useLayoutEffect(() => {
    const want = returning;
    if (!want || want.selector !== rowSelector) return;
    if (Date.now() > want.until) {
      returning = undefined;
      return;
    }
    const active = document.activeElement;
    if (active && active !== document.body) return;
    const rows = list.current?.querySelectorAll<HTMLElement>(rowSelector) ?? [];
    Array.from(rows).find((row) => row.dataset.rowKey === want.key)?.focus();
  });
}

export function scrollStep(key: string, viewportHeight: number): number | "start" | "end" | undefined {
  if (key === "ArrowDown") return 40;
  if (key === "ArrowUp") return -40;
  if (key === "PageDown") return Math.round(viewportHeight * 0.875);
  if (key === "PageUp") return -Math.round(viewportHeight * 0.875);
  if (key === "Home") return "start";
  if (key === "End") return "end";
  return undefined;
}

const OWN_KEYS = "input, textarea, select, [contenteditable]:not([contenteditable='false']), [role=slider], [role=spinbutton], [role=combobox], [role=listbox], [role=menu], [role=menubar], [role=tablist], [role=radiogroup], [role=grid], [role=tree]";

export function handlesArrowKeys(target: EventTarget | null): boolean {
  const closest = (target as Element | null)?.closest;
  return typeof closest === "function" && !!closest.call(target, OWN_KEYS);
}
