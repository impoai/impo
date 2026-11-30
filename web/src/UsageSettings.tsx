import { useEffect } from "react";
import { useQuery } from "@tanstack/react-query";
import { ProgressBar } from "@astryxdesign/core/ProgressBar";
import { ErrorNotice, Loading, VStack } from "./ui";
import { useSession } from "./session";
import { extensions } from "./extensions";
import type { Usage } from "./api/types";
import { usageFooter, usageResets, usageSpent } from "./settings-logic";

const unavailable = new Error("Usage is unavailable right now.");

export function useUsage(refetchOnMount: boolean | "always" = true) {
  const { api } = useSession();
  return useQuery({
    queryKey: ["/usage"],
    queryFn: ({ signal }) => api.get<Usage>("/usage", signal),
    refetchOnMount,
  });
}

export function UsageSettings({ pro }: { pro: boolean }) {
  const usage = useUsage("always");
  const { refetch } = usage;
  useEffect(() => {
    const back = () => {
      if (document.visibilityState === "visible") void refetch();
    };
    document.addEventListener("visibilitychange", back);
    return () => document.removeEventListener("visibilitychange", back);
  }, [refetch]);
  if (usage.isPending) return <Loading />;
  if (!usage.data)
    return (
      <ErrorNotice error={unavailable} retry={() => void usage.refetch()} />
    );
  const { percent, resetsAt, scope, breakdown } = usage.data;
  const spent = usageSpent(percent, scope === "group");
  return (
    <VStack gap={3}>
      <VStack className="settings-group" gap={3}>
        <ProgressBar
          label={scope === "group" ? "Group owner's usage" : "This week"}
          value={percent}
          max={100}
          hasValueLabel
          formatValueLabel={(value) => `${value}% used`}
          variant={spent ? "error" : "accent"}
        />
        <small className="muted">{usageResets(resetsAt)}</small>
        {spent && <small>{spent}</small>}
        {breakdown && (
          <VStack gap={1}>
            <small className="muted">Personal · {breakdown.personalPercent}% of allowance</small>
            <small className="muted">Groups you own · {breakdown.groupsPercent}% of allowance</small>
          </VStack>
        )}
        {extensions.usageActions.map((UsageAction, i) => (
          <UsageAction key={i} />
        ))}
      </VStack>
      <small className="settings-help">{usageFooter(pro, scope === "group")}</small>
    </VStack>
  );
}
