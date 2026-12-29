type SlashKey = Pick<KeyboardEvent, "key" | "keyCode" | "isComposing" | "defaultPrevented" | "repeat" | "metaKey" | "ctrlKey" | "altKey" | "preventDefault">;

export function handleComposerSlash(
  event: SlashKey,
  readAccess: () => { available: boolean; focusTaken: boolean; dialogOpen: boolean },
  focus: () => boolean,
): boolean {
  if (event.key !== "/" || event.defaultPrevented || event.isComposing || event.keyCode === 229 ||
      event.repeat || event.metaKey || event.ctrlKey || event.altKey) return false;
  const { available, focusTaken, dialogOpen } = readAccess();
  if (!available || focusTaken || dialogOpen || !focus()) return false;
  event.preventDefault();
  return true;
}
