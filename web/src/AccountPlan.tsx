import { useCallback, useEffect, useState } from "react";
import { useNavigate } from "react-router";
import type { Plan } from "./api/types";
import { useBoostRefresh } from "./Boost";
import { boostReturn, boostReturnGroup } from "./boost-return";
import { sameOwner } from "./family";
import { useActiveOwner, useContexts } from "./FamilyContext";
import { useSession } from "./session";
import { StripePlan } from "./StripePlan";
import { spaceSettingsRoute } from "./wide-navigation";

export function AccountPlan({ plan }: { plan?: Plan }) {
  const { account } = useSession();
  const { owner, switchTo } = useActiveOwner();
  const navigate = useNavigate();
  const refresh = useBoostRefresh();
  const [pro, setPro] = useState(false);
  const contexts = useContexts(!!boostReturn.waiting()).data?.contexts;
  useEffect(() => {
    if (!pro || !contexts || !boostReturn.waiting()) return;
    const group = boostReturnGroup(boostReturn.waiting(), { account, contexts, now: Date.now() });
    boostReturn.forget();
    if (!group) return;
    refresh(group);
    if (!sameOwner(owner, group)) switchTo(group);
    navigate(spaceSettingsRoute("boost"), { replace: true });
  }, [pro, contexts, account, owner, refresh, switchTo, navigate]);
  useEffect(() => () => boostReturn.forget(), []);
  const onPro = useCallback(() => setPro(true), []);
  return <StripePlan plan={plan} showDetails onPro={onPro} />;
}
