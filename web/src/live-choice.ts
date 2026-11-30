import type { Gadget } from "./api/types";

// What the composer's Live tile does with the gadgets the account has (docs/composer.md).
export type LiveChoice =
  | { kind: "start"; gadget: Gadget }
  | { kind: "pick"; gadgets: Gadget[] }
  | { kind: "notice"; text: string };

export function liveChoice(gadgets: readonly Gadget[]): LiveChoice {
  if (!gadgets.length) return { kind: "notice", text: "Pair a gadget to go Live with it." };
  const online = gadgets.filter((gadget) => gadget.online);
  if (!online.length) return { kind: "notice", text: "None of your gadgets is online." };
  if (online.length === 1) return { kind: "start", gadget: online[0] };
  return { kind: "pick", gadgets: online };
}

/** Gadget Live opens on the gadget's page; a gadget already in Live joins that Live there. */
export const livePath = (gadget: Gadget) => `/gadgets/${encodeURIComponent(gadget.pairingId)}?view=live`;
