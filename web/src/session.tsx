import { createContext, useContext, useMemo } from "react";
import { useQuery, type QueryClient } from "@tanstack/react-query";
import { ImpoClient, personalClient } from "./api/client";
import type { Gadget, GadgetInvite, GadgetMember, Profile } from "./api/types";
export interface Session {
  api: ImpoClient;
  account: string;
  email: string;
  /** The primary phone number, empty when the account has none. */
  phone: string;
  /** The sign-in provider's first name, empty for phone sign-ups; suggests the user's name. */
  firstName: string;
  /** Opens the add-phone flow; absent where there is no real sign-in. */
  addPhone?: () => void;
  signOut: () => Promise<void>;
  manageAccount: () => void;
  fixture: boolean;
}
export const SessionContext = createContext<Session | null>(null);
export function useSession() {
  const session = useContext(SessionContext);
  if (!session) throw new Error("Session unavailable");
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
export function useProfile() {
  const { api } = useSession();
  return useQuery({
    queryKey: ["/profile"],
    queryFn: ({ signal }) => api.get<Profile>("/profile", signal),
  });
}
/** Identity preferences always use Personal, including while a Family is open. */
export function usePersonalAPI() {
  const { api } = useSession();
  const personal = useMemo(() => personalClient(api), [api]);
  return personal;
}
export function usePersonalProfile() {
  const { api } = useSession();
  const personal = usePersonalAPI();
  return useQuery({
    queryKey: api.owner ? ["personal-profile"] : ["/profile"],
    queryFn: ({ signal }) => personal.get<Profile>("/profile", signal),
  });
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
) {
  await cache.cancelQueries({ queryKey: ["/profile"] });
  const saved = await api.mutate<Profile>("/profile", patch, "PATCH");
  if (!keep()) return saved;
  await cache.cancelQueries({ queryKey: ["/profile"] });
  if (keep()) cache.setQueryData(["/profile"], saved);
  return saved;
}
export function useGadgets(enabled = true) {
  const { api } = useSession();
  return useQuery({
    queryKey: ["/gadgets"],
    queryFn: ({ signal }) => api.get<{ gadgets: Gadget[] }>("/gadgets", signal),
    enabled,
  });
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
