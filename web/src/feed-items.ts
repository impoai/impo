/** App item state on Today (contracts/brief.md, PATCH .../state): only moves to a higher revision. */
import type { Brief, FeedCard } from "./api/types";

export interface ItemState {
  completed: boolean;
  revision: number;
}

export const itemKey = (briefId: string, itemId: string) =>
  `${briefId}/${itemId}`;

const stateOf = (item: FeedCard): ItemState => ({
  completed: item.completed ?? false,
  revision: item.revision ?? 0,
});

/**
 * One item's state from what this device knows and what arrived: the higher revision wins, an
 * equal one takes the arrival. A toggle this device has not finished sending shows its value.
 */
export function mergeItem(
  known: ItemState | undefined,
  next: ItemState,
  wanted?: boolean,
): ItemState {
  const state = known && known.revision > next.revision ? known : next;
  return wanted === undefined ? state : { ...state, completed: wanted };
}

/** The briefs with each app item mapped; unchanged briefs keep their identity. */
function mapItems(
  briefs: Brief[],
  update: (briefId: string, item: FeedCard & { id: string }) => ItemState,
): Brief[] {
  return briefs.map((brief) => {
    if (!brief.content) return brief;
    let changed = false;
    const cards = brief.content.cards.map((card) => {
      if (!card.intent || !card.id) return card;
      const state = update(brief.id, card as FeedCard & { id: string });
      const now = stateOf(card);
      if (state.completed === now.completed && state.revision === now.revision)
        return card;
      changed = true;
      return { ...card, ...state };
    });
    return changed ? { ...brief, content: { ...brief.content, cards } } : brief;
  });
}

/** Every app item's state, by `itemKey`; a post listed twice (two dates) keeps its higher revision. */
export function itemStates(briefs: Brief[]) {
  const states = new Map<string, ItemState>();
  for (const brief of briefs)
    for (const card of brief.content?.cards ?? []) {
      if (!card.intent || !card.id) continue;
      const key = itemKey(brief.id, card.id);
      states.set(key, mergeItem(states.get(key), stateOf(card)));
    }
  return states;
}

/**
 * Fresh briefs over the known ones: a read that started before this device's write landed
 * carries a lower revision, so the known item stays; toggles still being sent keep their value.
 */
export function forwardItems(
  known: Brief[],
  next: Brief[],
  wanted: ReadonlyMap<string, boolean> = new Map(),
): Brief[] {
  const states = itemStates(known);
  return mapItems(next, (briefId, item) => {
    const key = itemKey(briefId, item.id);
    return mergeItem(states.get(key), stateOf(item), wanted.get(key));
  });
}

/** One item set to a state that arrived (a PATCH answer) or that the user chose (`revision` undefined). */
export function withItem(
  briefs: Brief[],
  briefId: string,
  itemId: string,
  next: { completed: boolean; revision?: number },
  wanted?: boolean,
): Brief[] {
  return mapItems(briefs, (id, item) => {
    const known = stateOf(item);
    if (id !== briefId || item.id !== itemId) return known;
    return mergeItem(
      known,
      { completed: next.completed, revision: next.revision ?? known.revision },
      wanted,
    );
  });
}

/** A card starred or unstarred everywhere it shows (contracts/brief.md, Discuss and Star); stars are per card. */
export function withStar(
  briefs: Brief[],
  cardId: string,
  starred: boolean,
): Brief[] {
  return briefs.map((brief) => {
    if (!brief.content?.cards.some((card) => card.id === cardId)) return brief;
    const cards = brief.content.cards.map((card) =>
      card.id === cardId ? { ...card, starred } : card,
    );
    return { ...brief, content: { ...brief.content, cards } };
  });
}
