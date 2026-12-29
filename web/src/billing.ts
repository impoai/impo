import { t } from "./i18n/runtime";
import type { Plan } from "./api/types";

export interface WebBilling {
  available: boolean;
  canManage: boolean;
  hasSubscription?: boolean;
  price?: { amount: number; currency: string; interval: "month" };
  plan?: Plan;
}

export function billingAction(
  plan: Plan | undefined,
  billing: WebBilling | undefined,
) {
  if (plan?.tier === "pro" && plan.store === "apple") return "apple";
  if (plan?.tier === "pro" && plan.store === "google") return "google";
  if (plan?.tier === "pro" || billing?.hasSubscription)
    return billing?.available && billing.canManage ? "portal" : "unavailable";
  return billing?.available ? "checkout" : "unavailable";
}

const planStores = ["apple", "google", "stripe"] as const;

export function planOtherStores(plan: Plan | undefined) {
  if (plan?.tier !== "pro" || plan.duplicate !== true) return undefined;
  const named: readonly string[] = Array.isArray(plan.duplicateStores)
    ? plan.duplicateStores
    : [];
  return planStores.filter((store) => named.includes(store));
}

export type ManageAction = "apple" | "google" | "portal";

export function otherManageActions(
  plan: Plan | undefined,
  billing: WebBilling | undefined,
): ManageAction[] {
  const shown = billingAction(plan, billing);
  const actions: ManageAction[] = [];
  for (const store of planOtherStores(plan) ?? []) {
    const action: ManageAction = store === "stripe" ? "portal" : store;
    if (action === "portal" && !(billing?.available && billing.canManage))
      continue;
    if (action !== shown) actions.push(action);
  }
  return actions;
}

/** Billing URLs are server-issued and may leave the desktop renderer only through its bridge. */
export function stripeDestination(value: string) {
  const url = new URL(value);
  if (
    url.protocol !== "https:" ||
    url.username ||
    url.password ||
    url.port ||
    !["checkout.stripe.com", "billing.stripe.com"].includes(url.hostname)
  )
    throw new Error(t("billing.billingLinkInvalidPleaseTry"));
  return url.href;
}
