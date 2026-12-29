import { groupPermissions } from "./group-permissions";
import { useOpenGroupRole } from "./FamilyContext";
import { t } from "./i18n/runtime";
import { chineseInterface } from "./i18n/languages";
import { useInterfaceLanguage } from "./i18n/react";
import { useEffect, useRef, useState } from "react";
import { useQueryClient } from "@tanstack/react-query";
import { Zap } from "lucide-react";
import { RadioList, RadioListItem } from "@astryxdesign/core/RadioList";
import { Token } from "@astryxdesign/core/Token";
import { ApiError } from "./api/client";
import { useModelCatalog, useProfile, useSession, saveProfile } from "./session";
import {
  modelChoicePatch,
  modelFooter,
  selectedPowerModel,
  makerNames,
  type Model,
  type ModelCatalog,
} from "./models";
import {
  Button,
  Dialog,
  DialogHeader,
  DialogBody,
  ErrorNotice,
  HStack,
  Loading,
  VStack,
} from "./ui";
import { StripePlan } from "./StripePlan";
import { useDebugMode } from "./debug-mode";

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
export function ModelSettings({ openBoost }: { openBoost: () => void }) {
  const { api } = useSession();
  const cache = useQueryClient();
  const owner = api.owner;
  const profile = useProfile();
  const { language } = useInterfaceLanguage();
  const automatic = chineseInterface(language);
  const models = useModelCatalog();
  const { editsAgent } = groupPermissions(owner, useOpenGroupRole());
  const debug = useDebugMode();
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
    void profile.refetch();
  }, [api]);
  useEffect(() => {
    if (error)
      errorRegion.current?.scrollIntoView({
        block: "center",
        behavior: "instant",
      });
  }, [error]);
  const keep = () =>
    mounted.current &&
    scope.current === api.scope &&
    !api.controller.signal.aborted;
  async function update(patch: {
    mode?: "Balanced" | "Power";
    model?: string | null;
  }) {
    if (busy || !editsAgent) return;
    if (
      profile.data?.plan?.tier !== "pro" &&
      (patch.mode === "Power" || patch.model != null)
    ) {
      if (owner) openBoost();
      else setPaywall(true);
      return;
    }
    setBusy(true);
    setError(undefined);
    try {
      await saveProfile(api, cache, patch, keep, api.controller.signal);
    } catch (cause) {
      if (!keep()) return;
      if (cause instanceof ApiError && cause.code === "boost_required") {
        void profile.refetch();
        openBoost();
      } else if (cause instanceof ApiError && cause.code === "subscription_required") {
        setPaywall(true);
        void profile.refetch();
      } else setError(cause);
    } finally {
      if (keep()) setBusy(false);
    }
  }
  if (profile.isPending)
    return <Loading label={t("modelSettings.loadingModels")} />;
  if (!profile.data)
    return (
      <ErrorNotice
        error={
          profile.error ?? new Error(t("modelSettings.couldnTLoadModels"))
        }
        retry={() => {
          void profile.refetch();
          if (!automatic) void models.refetch();
        }}
      />
    );
  const current = models.data ? selectedPowerModel(profile.data, models.data) : undefined;
  const choices = (catalog: ModelCatalog, items: Model[], all = false) => (
    <RadioList
      className="model-options"
      label={all ? t("modelSettings.allModels") : t("modelSettings.powerModel")}
      value={current ?? ""}
      onChange={(id) => void update(modelChoicePatch(id, catalog, all))}
      isDisabled={!editsAgent || busy || (all && !!owner)}
      width="100%"
    >
      {items.map((model, index) => (
        <RadioListItem
          key={model.id}
          value={model.id}
          label={model.name}
          description={`${makerNames[model.maker] ?? model.maker}${all ? t("modelSettings.visibleAdmins") : index === 0 ? t("modelSettings.default") : ""}`}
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
          label={t("modelSettings.mode")}
          value={profile.data.mode}
          onChange={(mode) =>
            void update({ mode: mode as "Balanced" | "Power" })
          }
          isDisabled={!editsAgent || busy}
          width="100%"
        >
          <RadioListItem
            value="Balanced"
            label={t("modelSettings.balanced")}
            description={t("modelSettings.fastUsesLittleAllowance")}
          />
          <RadioListItem
            value="Power"
            label={t(automatic ? "common.pro" : "modelSettings.power")}
            description={t("modelSettings.smarterUsesMoreAllowance")}
            endContent={automatic ? undefined : <Token label={t("common.pro")} size="sm" />}
          />
        </RadioList>
      </VStack>
      {owner && profile.data.plan?.tier !== "pro" && (
        <HStack>
          <Button label={t("boost.powerNeedsBoost")} icon={<Zap />} variant="ghost" onClick={openBoost} data-testid="model.boost" />
        </HStack>
      )}
      {!automatic && models.error && <ErrorNotice error={models.error} retry={() => void models.refetch()} />}
      {!automatic && profile.data.mode === "Power" && models.data && (
        <VStack className="surface" gap={3}>
          {choices(models.data, models.data.power)}
        </VStack>
      )}
      {busy && (
        <p className="muted settings-help" role="status">
          {t("modelSettings.savingModel")}
        </p>
      )}
      {!!error && (
        <VStack ref={errorRegion} gap={0}>
          <ErrorNotice error={error} />
        </VStack>
      )}
      <p className="muted settings-help">{modelFooter(!!owner, editsAgent)}</p>
      {!automatic && debug && models.data?.admin && models.data.catalog.length > 0 && (
        <VStack className="surface" gap={3}>
          {choices(models.data, models.data.catalog, true)}
          {owner && <p className="muted settings-help">{t("modelSettings.switchPersonalSelectAdministratorModel")}</p>}
        </VStack>
      )}
      {paywall && (
        <Dialog isOpen width={480} onOpenChange={setPaywall}>
          <DialogHeader title={t("settings.impoPro")} onOpenChange={setPaywall} />
          <DialogBody>
            <p>{t("modelSettings.powerModePartImpoPro")}</p>
            <StripePlan plan={profile.data.plan} />
          </DialogBody>
        </Dialog>
      )}
    </VStack>
  );
}
