/** Only the Family Home can request a Home return; other entry points use Gadgets. */
export function gadgetPage(pairingId: string, fromHome = false) {
  return {
    pathname: `/gadgets/${encodeURIComponent(pairingId)}`,
    state: { gadgetReturnTo: fromHome ? "/location" : "/gadgets" },
  };
}

export function gadgetBackTarget(state: unknown): "/location" | "/gadgets" {
  return state !== null &&
    typeof state === "object" &&
    "gadgetReturnTo" in state &&
    state.gadgetReturnTo === "/location"
    ? "/location"
    : "/gadgets";
}
