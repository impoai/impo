import { useQueries, useQueryClient, type QueryClient } from "@tanstack/react-query";
import type { ImpoClient } from "./api/client";
import { useInterfaceLanguage } from "./i18n/react";
import { hostVersion } from "./mini-game-host";
import { useSession } from "./session";
import { resolveToymix, type ToymixCard } from "./toymix-answer";
import type { ToymixLink } from "./toymix-shares";

interface Kept { card?: ToymixCard; fresh: number; until: number }

export const cardsPerMessage = 6;
const retrySeconds = 30;
const kept = 200;
const root = "toymix-card";

async function read(api: ImpoClient, id: string, previous: Kept | undefined, signal: AbortSignal): Promise<Kept> {
  try {
    const { card, fresh, keep } = await resolveToymix(api, id, signal);
    return { card, fresh, until: Date.now() + keep * 1000 };
  } catch (error) {
    if (signal.aborted || api.controller.signal.aborted) throw error;
    return previous && previous.until > Date.now() ? { ...previous, fresh: retrySeconds } : { fresh: retrySeconds, until: 0 };
  }
}

function trim(cache: QueryClient) {
  const queries = cache.getQueryCache().findAll({ queryKey: [root] });
  const idle = queries.filter((query) => !query.isActive()).sort((a, b) => a.state.dataUpdatedAt - b.state.dataUpdatedAt);
  for (const query of idle.slice(0, Math.max(0, queries.length - kept))) cache.getQueryCache().remove(query);
}

export function useToymixCards(games: string[]) {
  const { api } = useSession();
  const cache = useQueryClient();
  const { language } = useInterfaceLanguage();
  const ids = [...new Set(games)].slice(0, cardsPerMessage);
  const results = useQueries({
    queries: ids.map((id) => {
      const queryKey = [root, api.account, id, language, hostVersion];
      return {
        queryKey,
        queryFn: async ({ signal }: { signal: AbortSignal }) => {
          const answer = await read(api, id, cache.getQueryData<Kept>(queryKey), signal);
          trim(cache);
          return answer;
        },
        staleTime: (query: { state: { data?: Kept } }) => (query.state.data?.fresh ?? 0) * 1000,
        refetchInterval: (query: { state: { data?: Kept } }) =>
          query.state.data?.card ? Math.max(retrySeconds, query.state.data.fresh) * 1000 : false as const,
        gcTime: 60 * 60_000, retry: false, refetchOnWindowFocus: true, refetchOnReconnect: true,
      };
    }),
  });
  return new Map(ids.flatMap((id, index) => {
    const card = results[index].data?.card;
    return card ? [[id, card] as const] : [];
  }));
}

export function forgetToymixCard(cache: QueryClient, game: string) {
  cache.setQueriesData<Kept>({ predicate: ({ queryKey }) => queryKey[0] === root && queryKey[2] === game },
    (value) => value && { fresh: retrySeconds, until: 0 });
}

export const toymixPage = (link: ToymixLink, card?: ToymixCard) => link.scored ? link.url : card?.url ?? link.url;
export const playsHere = (link: ToymixLink, card?: ToymixCard) => !!card?.here && !link.scored;

export function openToymix(url: string) {
  window.open(url, "_blank", "noopener,noreferrer");
}
