import { t } from "./i18n/runtime";
import { useInterfaceLanguage } from "./i18n/react";
import { chineseInterface } from "./i18n/languages";
import { createContext, useContext, useMemo } from "react";
import { useQuery, useQueryClient, type QueryClient } from "@tanstack/react-query";
import { ImpoClient, personalClient } from "./api/client";
import type { GadgetInvite, GadgetMember, Profile } from "./api/types";
import { keepUnreadGadgets, type GadgetList } from "./gadget-list";
import type { ModelCatalog } from "./models";
export interface Session {
  api: ImpoClient;
  account: string;
  email: string;
  /** The primary phone number, empty when the account has none. */
  phone: string;
  /** The sign-in provider's first name, empty for phone sign-ups; suggests the user's name. */
  firstName: string;
  signInName?: string;
  /** Opens the add-phone flow; absent where there is no real sign-in. */
  addPhone?: () => void;
  signOut: () => Promise<void>;
  manageAccount: () => void;
  fixture: boolean;
  restoring?: boolean;
}
export const SessionContext = createContext<Session | null>(null);
export const AccountRequestsContext = createContext<{ api: ImpoClient; cache: QueryClient } | undefined>(undefined);

export function useAccountRequests() {
  const account = useContext(AccountRequestsContext);
  const { api } = useSession();
  const cache = useQueryClient();
  return account ?? { api, cache };
}

export const AccountPhotoContext = createContext<{ url?: string; save: (jpeg: Blob) => Promise<void>; remove: () => Promise<void> } | null>(null);
export function useSession() {
  const session = useContext(SessionContext);
  if (!session) throw new Error(t("session.sessionUnavailable"));
  return session;
}
export function useApiQuery<T>(path: string, enabled = true) {
  const { api } = useSession();
  return useQuery({
    queryKey: [path],
    queryFn: ({ signal }) => api.get<T>(path, signal),
    enabled,
  });
}
export function useModelCatalog(enabled = true) {
  const { api } = useSession();
  const { language } = useInterfaceLanguage();
  return useQuery({
    queryKey: ["/models", language],
    queryFn: ({ signal }) => api.get<ModelCatalog>("/models", signal),
    enabled: enabled && !chineseInterface(language),
  });
}
export function useProfile(client?: ImpoClient, cache?: QueryClient) {
  const { api } = useSession();
  return useQuery({
    queryKey: ["/profile"],
    queryFn: ({ signal }) => (client ?? api).get<Profile>("/profile", signal),
    staleTime: Infinity,
    refetchOnWindowFocus: "always",
  }, cache);
}
/** Identity preferences always use Personal, including while a Family is open. */
export function usePersonalAPI() {
  const { api } = useSession();
  const personal = useMemo(() => personalClient(api), [api]);
  return personal;
}
export function usePersonalProfile(enabled = true, personalCache?: QueryClient) {
  const { api } = useSession();
  const personal = usePersonalAPI();
  return useQuery({
    queryKey: api.owner && !personalCache ? ["personal-profile"] : ["/profile"],
    queryFn: ({ signal }) => personal.get<Profile>("/profile", signal),
    enabled,
  }, personalCache);
}
export async function savePersonalProfile(
  api: ImpoClient,
  cache: QueryClient,
  patch: Record<string, unknown>,
) {
  await cache.cancelQueries({ queryKey: ["personal-profile"] });
  const saved = await api.mutate<Profile>("/profile", patch, "PATCH");
  if (api.controller.signal.aborted) return saved;
  await cache.cancelQueries({ queryKey: ["personal-profile"] });
  if (api.controller.signal.aborted) return saved;
  cache.setQueryData(["personal-profile"], saved);
  await cache.invalidateQueries({ queryKey: ["/profile"] });
  return saved;
}
/**
 * Sends a profile change and stores the answer. A profile read that started before the write
 * would land later and bring the old profile back, so reads in flight are cancelled before and after.
 */
export async function saveProfile(
  api: ImpoClient,
  cache: QueryClient,
  patch: Record<string, unknown>,
  /** False when the answer no longer belongs in this cache, such as after sign-out. */
  keep: () => boolean = () => !api.controller.signal.aborted,
  signal?: AbortSignal,
) {
  await cache.cancelQueries({ queryKey: ["/profile"] });
  const saved = await api.mutate<Profile>("/profile", patch, "PATCH", signal);
  if (!keep()) return saved;
  await cache.cancelQueries({ queryKey: ["/profile"] });
  if (keep()) cache.setQueryData(["/profile"], saved);
  return saved;
}
function useGadgetList(enabled: boolean) {
  const { api } = useSession();
  return useQuery({
    queryKey: ["/gadgets"],
    queryFn: async ({ signal, client, queryKey }) =>
      keepUnreadGadgets(await api.get<GadgetList>("/gadgets", signal), client.getQueryData<GadgetList>(queryKey)),
    enabled,
  });
}
export function useGadgetRefresh() {
  useGadgetList(true);
}
export function useGadgets() {
  return useGadgetList(false);
}
/** Invites to use other people's gadgets (contracts/gadget-sharing.md); `gadgets` notices refresh them. */
export function useGadgetInvites(enabled = true) {
  const { api } = useSession();
  return useQuery({
    queryKey: ["/gadgets/invites"],
    queryFn: ({ signal }) =>
      api.get<{ invites: GadgetInvite[] }>("/gadgets/invites", signal),
    enabled,
  });
}
/** The people an owner shares a gadget with, and the invites still pending. */
export function useGadgetMembers(pairingId: string, enabled = true) {
  const { api } = useSession();
  return useQuery({
    queryKey: ["gadget-members", pairingId],
    queryFn: ({ signal }) =>
      api.get<{ members: GadgetMember[] }>(
        `/gadgets/pairings/${encodeURIComponent(pairingId)}/members`,
        signal,
      ),
    enabled,
  });
}
