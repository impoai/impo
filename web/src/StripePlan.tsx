import { t, interfaceLanguage } from "./i18n/runtime";
import { useEffect, useRef, useState } from "react";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useLocation } from "react-router";
import { Zap } from "lucide-react";
import { useSession, usePersonalAPI } from "./session";
import type { Plan } from "./api/types";
import { boostReturn, keepBoostReturn } from "./boost-return";
import { billingAction, otherManageActions, stripeDestination, type WebBilling } from "./billing";
import { planBillingProvider, planDuplicateNotice, planSummary } from "./settings-logic";
import { Button, ErrorNotice, HStack, Loading, Text, VStack } from "./ui";

export function StripePlan({ plan, showDetails = false, boostGroup, onPro }: {
  plan?: Plan;
  showDetails?: boolean;
  boostGroup?: string;
  onPro?: () => void;
}) {
  const { account } = useSession();
  const api = usePersonalAPI();
  const cache = useQueryClient();
  const location = useLocation();
  const returned = new URLSearchParams(location.search).get("billing");
  const [waiting, setWaiting] = useState(returned === "success");
  const [outside, setOutside] = useState(false);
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
  const summary = currentPlan && showDetails ? planSummary(currentPlan) : undefined;
  const provider = currentPlan && showDetails ? planBillingProvider(currentPlan) : undefined;
  const action = billingAction(currentPlan, billing.data);
  const duplicate = showDetails ? planDuplicateNotice(currentPlan) : undefined;
  const others = showDetails ? otherManageActions(currentPlan, billing.data) : [];
  useEffect(() => {
    if (billing.data?.plan) {
      void cache.invalidateQueries({ queryKey: ["/profile"] });
      void cache.invalidateQueries({ queryKey: ["personal-profile"] });
    }
  }, [billing.dataUpdatedAt, cache]);
  useEffect(() => {
    if (currentPlan?.tier !== "pro") return;
    setWaiting(false);
    setOutside(false);
  }, [currentPlan?.tier]);
  const confirmed = returned === "success" && billing.isSuccess && currentPlan?.tier === "pro";
  useEffect(() => {
    if (confirmed) onPro?.();
  }, [confirmed, onPro]);
  const readBilling = billing.refetch;
  useEffect(() => {
    if (!outside) return;
    const back = () => {
      setWaiting(true);
      void readBilling();
    };
    window.addEventListener("focus", back);
    return () => window.removeEventListener("focus", back);
  }, [outside, readBilling]);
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
        setOutside(true);
        setWaiting(true);
      } else {
        boostReturn.forget();
        if (kind === "checkout" && boostGroup) keepBoostReturn({ account, group: boostGroup, at: Date.now() });
        window.location.assign(destination);
      }
    } catch (value) {
      if (!mounted.current || api.controller.signal.aborted) return;
      setError(
        value instanceof Error
          ? value.message
          : t("stripePlan.couldNotOpenBillingPlease"),
      );
      void billing.refetch();
    } finally {
      if (mounted.current) setBusy(false);
    }
  }

  return (
    <VStack gap={3}>
      {showDetails && currentPlan && (
        <VStack gap={2} data-testid="settings-plan">
          <h3>{currentPlan.tier === "pro" ? t("settings.impoPro") : t("settings.free")}</h3>
          {summary && <p>{summary}</p>}
          {provider && <p className="muted">{provider}</p>}
        </VStack>
      )}
      {currentPlan?.tier === "free" && (
        <HStack gap={3} vAlign="start" data-testid="plan-boost-benefit">
          <Zap className="row-icon" strokeWidth={1.5} aria-hidden="true" />
          <VStack gap={1}>
            <Text>{t("boost.benefitTitle")}</Text>
            <Text type="supporting">{t("boost.benefitBody")}</Text>
          </VStack>
        </HStack>
      )}
      {duplicate && (
        <p className="notice error" role="alert" data-testid="plan-duplicate">
          {duplicate}
        </p>
      )}
      {billing.isPending && <Loading label={t("stripePlan.loadingBilling")} />}
      {billing.isError && (
        <ErrorNotice
          error={billing.error}
          retry={() => void billing.refetch()}
        />
      )}
      {error && <ErrorNotice error={new Error(error)} />}
      {returned === "canceled" && (
        <Text type="supporting">
          {t("stripePlan.checkoutWasCanceledYourPlan")}
        </Text>
      )}
      {returned === "success" && currentPlan?.tier !== "pro" && (
        <Text type="supporting">
          {waiting
            ? t("stripePlan.confirmingYourPayment")
            : t("stripePlan.yourPaymentHasNotBeen")}
        </Text>
      )}
      {action === "checkout" && billing.data?.price && (
        <>
          <Text>
            {new Intl.NumberFormat(interfaceLanguage(), {
              style: "currency",
              currency: billing.data.price.currency,
            }).format(billing.data.price.amount / 100)}{" "}
            {t("stripePlan.month")}
          </Text>
          <Text type="supporting">
            {t("stripePlan.autoRenewsMonthlyUntilCanceled")}
          </Text>
          <Button
            label={t("stripePlan.subscribeImpoPro")}
            variant="primary"
            isLoading={busy}
            onClick={() => void openBilling("checkout")}
          />
          <HStack gap={3}>
            <Button
              label={t("stripePlan.terms")}
              href="https://impo.ai/terms/"
              target="_blank"
              rel="noopener noreferrer"
              variant="ghost"
              size="sm"
            />
            <Button
              label={t("stripePlan.privacy")}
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
              {t("stripePlan.yourWebSubscriptionNeedsAttention")}
            </Text>
          )}
          <Button
            label={t("stripePlan.manageSubscription")}
            isLoading={busy}
            onClick={() => void openBilling("portal")}
          />
        </>
      )}
      {action === "unavailable" && !billing.isPending && !billing.isError && (
        <Text type="supporting">
          {currentPlan?.tier === "pro"
            ? t("stripePlan.yourProPlanActiveWeb")
            : t("stripePlan.webBillingNotAvailableRight")}
        </Text>
      )}
      <VStack className="action-group">
        {(action === "apple" || others.includes("apple")) && (
          <Button
            label={t("stripePlan.manageAppStore")}
            href="https://apps.apple.com/account/subscriptions"
            target="_blank"
            rel="noopener noreferrer"
          />
        )}
        {(action === "google" || others.includes("google")) && (
          <Button
            label={t("stripePlan.manageGooglePlay")}
            href="https://play.google.com/store/account/subscriptions?sku=ai.impo.pro.monthly&package=ai.impo.android"
            target="_blank"
            rel="noopener noreferrer"
          />
        )}
        {others.includes("portal") && (
          <Button
            label={t("stripePlan.manageImpo")}
            isLoading={busy}
            onClick={() => void openBilling("portal")}
          />
        )}
        {action === "checkout" && billing.data?.canManage && (
          <Button
            label={t("stripePlan.billingHistory")}
            variant="ghost"
            isLoading={busy}
            onClick={() => void openBilling("portal")}
          />
        )}
        {(returned || window.impoDesktop) && (
          <Button
            label={t("stripePlan.refreshPlan")}
            variant="ghost"
            isLoading={billing.isFetching}
            onClick={() => void billing.refetch()}
          />
        )}
      </VStack>
    </VStack>
  );
}
