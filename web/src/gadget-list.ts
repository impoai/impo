import type { Gadget } from "./api/types";

export interface GadgetList {
  gadgets: (Gadget & { unread?: boolean })[];
  incomplete?: boolean;
}

export function keepUnreadGadgets(next: GadgetList, shown: GadgetList | undefined): GadgetList {
  if (!next.incomplete || !shown) return next;
  const read = new Set(next.gadgets.map((gadget) => gadget.pairingId));
  const unread = shown.gadgets.filter((gadget) => !read.has(gadget.pairingId))
    .map((gadget) => ({ ...gadget, unread: true }));
  return { ...next, gadgets: [...next.gadgets, ...unread] };
}
