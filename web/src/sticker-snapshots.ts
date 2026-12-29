const LIMIT = 300;
const snapshots = new Map<string, Element>();
let copies = 0;

export function keepStickerSnapshot(id: string, container: Element) {
  const drawing = container.querySelector("svg");
  if (!drawing) return;
  snapshots.delete(id);
  snapshots.set(id, drawing.cloneNode(true) as Element);
  if (snapshots.size > LIMIT) snapshots.delete(snapshots.keys().next().value!);
}

export const hasStickerSnapshot = (id: string) => snapshots.has(id);

export function drawStickerSnapshot(id: string, container: Element) {
  const kept = snapshots.get(id);
  if (!kept) return false;
  const copy = kept.cloneNode(true) as Element;
  renameIds(copy, `s${++copies}`);
  container.replaceChildren(copy);
  return true;
}

export function forgetStickerSnapshots() {
  snapshots.clear();
}

function renameIds(root: Element, suffix: string) {
  const names = new Map<string, string>();
  for (const element of root.querySelectorAll("[id]")) {
    const next = `${element.id}-${suffix}`;
    names.set(element.id, next);
    element.id = next;
  }
  if (!names.size) return;
  for (const element of [root, ...root.querySelectorAll("*")]) {
    for (const attribute of Array.from(element.attributes)) {
      if (!attribute.value.includes("#")) continue;
      const renamed = attribute.value.replace(/#([^\s)"',;]+)/g, (whole, name: string) => {
        const next = names.get(name);
        return next ? `#${next}` : whole;
      });
      if (renamed !== attribute.value) attribute.value = renamed;
    }
  }
}
