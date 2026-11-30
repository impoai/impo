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
    throw new Error("The billing link is invalid. Please try again.");
  return url.href;
}
