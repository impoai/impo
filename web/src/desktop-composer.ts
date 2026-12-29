export const desktopComposerQuery = "(min-width: 960px) and (hover: hover) and (pointer: fine)";

export type DesktopComposerControl = "cancel-microphone" | "mic" | "stop" | "send";

export function desktopComposerControls(state: {
  hasText: boolean;
  files: number;
  working: boolean;
  microphoneStarting: boolean;
  holding: boolean;
}): DesktopComposerControl[] {
  const controls: DesktopComposerControl[] = [];
  if (state.microphoneStarting && !state.holding) controls.push("cancel-microphone");
  else if (!state.hasText) controls.push("mic");
  if (state.hasText || state.files > 0) controls.push("send");
  else if (state.working) controls.push("stop");
  return controls;
}

const TEXT_ENTRY = "input, textarea, select, [contenteditable=''], [contenteditable='true'], [contenteditable='plaintext-only'], [role=textbox], [role=combobox], [role=searchbox]";

export function composerMayTakeFocus(state: {
  dialogOpen: boolean;
  active: Element | null;
  activeShown: boolean;
  composer: Element | null;
  body: Element | null;
  returning: boolean;
}): boolean {
  if (state.dialogOpen) return false;
  const { active } = state;
  if (!active || active === state.body || !state.activeShown || state.composer?.contains(active)) return true;
  return !state.returning && !active.closest(TEXT_ENTRY);
}

export function focusComposerField(field: HTMLTextAreaElement | null, composer: HTMLElement | null, dialogOpen: boolean, returning: boolean) {
  if (!field || field.disabled || field.getClientRects().length === 0) return false;
  const active = document.activeElement;
  if (!composerMayTakeFocus({
    dialogOpen, active, activeShown: !!active && active.getClientRects().length > 0, composer, body: document.body, returning,
  })) return false;
  field.focus({ preventScroll: true });
  if (!returning) field.setSelectionRange(field.value.length, field.value.length);
  return true;
}
