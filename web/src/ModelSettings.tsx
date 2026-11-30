import { useEffect, useRef, useState } from "react";
import { useQueryClient } from "@tanstack/react-query";
import { RadioList, RadioListItem } from "@astryxdesign/core/RadioList";
import { Token } from "@astryxdesign/core/Token";
import { ApiError } from "./api/client";
import { useApiQuery, useProfile, useSession, saveProfile } from "./session";
import { useDebugMode } from "./debug-mode";
import { useActiveFamilyName, useFamily } from "./FamilyContext";
import {
  modelChoicePatch,
  modelFooter,
  selectedPowerModel,
  makerNames,
  type Model,
  type ModelCatalog,
} from "./models";
import {
  Dialog,
  DialogHeader,
  DialogBody,
  ErrorNotice,
  HStack,
  Loading,
  VStack,
} from "./ui";
import { StripePlan } from "./StripePlan";

const bundledMakers = new Set([
  "anthropic",
  "openai",
  "google",
  "xai",
  "deepseek",
  "zhipu",
  "alibaba",
  "moonshot",
  "rebyte",
]);
function MakerMark({ maker }: { maker: string }) {
  return bundledMakers.has(maker) ? (
    <HStack
      as="span"
      aria-hidden
      className="model-maker"
      style={{ maskImage: `url(/app/assets/model-makers/${maker}.svg)` }}
    />
  ) : (
    <HStack as="span" aria-hidden className="model-maker-dot" />
  );
}

/** The catalog is server-owned; a selection moves only after PATCH /profile succeeds. */
export function ModelSettings({ active = true }: { active?: boolean }) {
  const { api } = useSession();
  const cache = useQueryClient();
  const profile = useProfile();
  const models = useApiQuery<ModelCatalog>("/models", active);
  const debug = useDebugMode();
  const family = useActiveFamilyName();
  const familyOwner = useFamily().data?.family?.role === "owner";
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>();
  const [paywall, setPaywall] = useState(false);
  const errorRegion = useRef<HTMLDivElement>(null);
  const mounted = useRef(true);
  const scope = useRef(api.scope);
  scope.current = api.scope;
  useEffect(() => {
    mounted.current = true;
    return () => {
      mounted.current = false;
    };
  }, []);
  useEffect(() => {
    if (active) void profile.refetch();
  }, [active, api]);
  useEffect(() => {
    if (active && error)
      errorRegion.current?.scrollIntoView({
        block: "center",
        behavior: "instant",
      });
  }, [active, error]);
  const keep = () =>
    mounted.current &&
    scope.current === api.scope &&
    !api.controller.signal.aborted;
  async function update(patch: {
    mode?: "Balanced" | "Power";
    model?: string | null;
  }) {
    if (busy) return;
    if (
      profile.data?.plan?.tier !== "pro" &&
      (patch.mode === "Power" || patch.model != null)
    ) {
      setPaywall(true);
      return;
    }
    setBusy(true);
    setError(undefined);
    try {
      await saveProfile(api, cache, patch, keep);
    } catch (cause) {
      if (!keep()) return;
      if (cause instanceof ApiError && cause.code === "subscription_required") {
        setPaywall(true);
        void profile.refetch();
      } else setError(cause);
    } finally {
      if (keep()) setBusy(false);
    }
  }
  if (profile.isPending || models.isPending)
    return <Loading label="Loading models…" />;
  if (!profile.data || !models.data)
    return (
      <ErrorNotice
        error={
          profile.error ?? models.error ?? new Error("Couldn't load models.")
        }
        retry={() => {
          void profile.refetch();
          void models.refetch();
        }}
      />
    );
  const current = selectedPowerModel(profile.data, models.data);
  const choices = (items: Model[], all = false) => (
    <RadioList
      className="model-options"
      label={all ? "All models (Debug)" : "Power model"}
      value={current ?? ""}
      onChange={(id) => void update(modelChoicePatch(id, models.data!, all))}
      isDisabled={busy}
      width="100%"
    >
      {items.map((model, index) => (
        <RadioListItem
          key={model.id}
          value={model.id}
          label={model.name}
          description={`${makerNames[model.maker] ?? model.maker}${!all && index === 0 ? " · Default" : ""}`}
          startContent={<MakerMark maker={model.maker} />}
        />
      ))}
    </RadioList>
  );
  return (
    <VStack gap={6}>
      <VStack className="surface" gap={3}>
        <RadioList
          className="model-options"
          label="Mode"
          value={profile.data.mode}
          onChange={(mode) =>
            void update({ mode: mode as "Balanced" | "Power" })
          }
          isDisabled={busy}
          width="100%"
        >
          <RadioListItem
            value="Balanced"
            label="Balanced"
            description="Fast and economical for everyday tasks."
          />
          <RadioListItem
            value="Power"
            label="Power"
            description="More capable for reasoning and detailed work."
            endContent={<Token label="Pro" size="sm" />}
          />
        </RadioList>
      </VStack>
      {profile.data.mode === "Power" && (
        <VStack className="surface" gap={3}>
          {choices(models.data.power)}
        </VStack>
      )}
      {busy && (
        <p className="muted settings-help" role="status">
          Saving model…
        </p>
      )}
      {!!error && (
        <VStack ref={errorRegion} gap={0}>
          <ErrorNotice error={error} />
        </VStack>
      )}
      <p className="muted settings-help">{modelFooter(family)}</p>
      {debug && (
        <VStack className="surface" gap={3}>
          {choices(models.data.catalog, true)}
        </VStack>
      )}
      {paywall && (
        <Dialog isOpen width={480} onOpenChange={setPaywall}>
          <DialogHeader title="Impo Pro" onOpenChange={setPaywall} />
          <DialogBody>
            {family && !familyOwner ? (
              <p>
                Power in {family} requires the group owner's Impo Pro plan. Ask
                the group owner to manage the plan.
              </p>
            ) : (
              <>
                <p>Power mode is part of Impo Pro.</p>
                <StripePlan plan={profile.data.plan} />
              </>
            )}
          </DialogBody>
        </Dialog>
      )}
    </VStack>
  );
}
