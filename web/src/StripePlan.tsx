import { useEffect, useRef, useState } from "react";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useLocation } from "react-router";
import { useSession, usePersonalAPI } from "./session";
import type { Plan } from "./api/types";
import { billingAction, stripeDestination, type WebBilling } from "./billing";
import { Button, ErrorNotice, HStack, Loading, Text, VStack } from "./ui";

export function StripePlan({ plan }: { plan?: Plan }) {
  const { account } = useSession();
  const api = usePersonalAPI();
  const cache = useQueryClient();
  const location = useLocation();
  const returned = new URLSearchParams(location.search).get("billing");
  const [waiting, setWaiting] = useState(returned === "success");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  const mounted = useRef(true);
  useEffect(() => {
    mounted.current = true;
    return () => {
      mounted.current = false;
    };
  }, [account]);
  const billing = useQuery({
    queryKey: ["/subscription/stripe", account],
    queryFn: ({ signal }) =>
      api.get<WebBilling>("/subscription/stripe", signal),
    retry: 1,
    refetchInterval: waiting ? 3000 : false,
  });
  const currentPlan = billing.data?.plan ?? plan;
  const action = billingAction(currentPlan, billing.data);
  useEffect(() => {
    if (billing.data?.plan) {
      void cache.invalidateQueries({ queryKey: ["/profile"] });
      void cache.invalidateQueries({ queryKey: ["personal-profile"] });
    }
  }, [billing.dataUpdatedAt, cache]);
  useEffect(() => {
    if (currentPlan?.tier === "pro") setWaiting(false);
  }, [currentPlan?.tier]);
  useEffect(() => {
    if (!waiting) return;
    const timer = setTimeout(() => setWaiting(false), 30_000);
    return () => clearTimeout(timer);
  }, [waiting]);

  async function openBilling(kind: "checkout" | "portal") {
    if (busy) return;
    setBusy(true);
    setError("");
    try {
      const result = await api.mutate<{ url: string }>(
        `/subscription/stripe/${kind}`,
        {},
      );
      if (!mounted.current || api.controller.signal.aborted) return;
      const destination = stripeDestination(result.url);
      if (window.impoDesktop) {
        await window.impoDesktop.openExternal(destination);
        setWaiting(true);
      } else window.location.assign(destination);
    } catch (value) {
      if (!mounted.current || api.controller.signal.aborted) return;
      setError(
        value instanceof Error
          ? value.message
          : "Could not open billing. Please try again.",
      );
      void billing.refetch();
    } finally {
      if (mounted.current) setBusy(false);
    }
  }

  return (
    <VStack gap={3}>
      {billing.isPending && <Loading label="Loading billing…" />}
      {billing.isError && (
        <ErrorNotice
          error={billing.error}
          retry={() => void billing.refetch()}
        />
      )}
      {error && <ErrorNotice error={new Error(error)} />}
      {returned === "canceled" && (
        <Text type="supporting">
          Checkout was canceled. Your plan has not changed.
        </Text>
      )}
      {returned === "success" && currentPlan?.tier !== "pro" && (
        <Text type="supporting">
          {waiting
            ? "Confirming your payment…"
            : "Your payment has not been confirmed yet. Refresh your plan in a moment."}
        </Text>
      )}
      {action === "checkout" && billing.data?.price && (
        <>
          <Text>
            {new Intl.NumberFormat("en-US", {
              style: "currency",
              currency: billing.data.price.currency,
            }).format(billing.data.price.amount / 100)}{" "}
            / month
          </Text>
          <Text type="supporting">
            Auto-renews monthly until canceled. Manage or cancel your
            subscription here at any time. Your Pro plan works on every device.
          </Text>
          <Button
            label="Subscribe to Impo Pro"
            variant="primary"
            isLoading={busy}
            onClick={() => void openBilling("checkout")}
          />
          <HStack gap={3}>
            <Button
              label="Terms"
              href="https://impo.ai/terms/"
              target="_blank"
              rel="noopener noreferrer"
              variant="ghost"
              size="sm"
            />
            <Button
              label="Privacy"
              href="https://impo.ai/privacy/"
              target="_blank"
              rel="noopener noreferrer"
              variant="ghost"
              size="sm"
            />
          </HStack>
        </>
      )}
      {action === "portal" && (
        <>
          {currentPlan?.tier !== "pro" && (
            <Text type="supporting">
              Your web subscription needs attention. Open billing to check your
              payment.
            </Text>
          )}
          <Button
            label="Manage subscription"
            isLoading={busy}
            onClick={() => void openBilling("portal")}
          />
        </>
      )}
      {action === "apple" && (
        <Button
          label="Manage in the App Store"
          href="https://apps.apple.com/account/subscriptions"
          target="_blank"
          rel="noopener noreferrer"
        />
      )}
      {action === "google" && (
        <Button
          label="Manage in Google Play"
          href="https://play.google.com/store/account/subscriptions?sku=ai.impo.pro.monthly&package=ai.impo.android"
          target="_blank"
          rel="noopener noreferrer"
        />
      )}
      {action === "unavailable" && !billing.isPending && !billing.isError && (
        <Text type="supporting">
          {currentPlan?.tier === "pro"
            ? "Your Pro plan is active. Web billing management is not available right now."
            : "Web billing is not available right now. You can subscribe in the Impo app for iPhone or Android."}
        </Text>
      )}
      {action === "checkout" && billing.data?.canManage && (
        <Button
          label="Billing history"
          variant="ghost"
          isLoading={busy}
          onClick={() => void openBilling("portal")}
        />
      )}
      {(returned || window.impoDesktop) && (
        <Button
          label="Refresh plan"
          variant="ghost"
          isLoading={billing.isFetching}
          onClick={() => void billing.refetch()}
        />
      )}
    </VStack>
  );
}
