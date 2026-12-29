import { interfaceLanguage, t } from "./i18n/runtime";
import { chineseInterface } from "./i18n/languages";
import type { Profile } from "./api/types";

export type Model = { id: string; name: string; maker: string };
export type ModelCatalog = { power: Model[]; catalog: Model[]; admin?: boolean };

export const makerNames: Record<string, string> = {
  anthropic: "Anthropic",
  openai: "OpenAI",
  google: "Google",
  xai: "xAI",
  deepseek: "DeepSeek",
  zhipu: "Zhipu",
  alibaba: "Alibaba",
  moonshot: "Moonshot",
  rebyte: "Rebyte",
};

export function selectedPowerModel(
  profile: Pick<Profile, "model">,
  models: ModelCatalog,
): string | undefined {
  if (chineseInterface(interfaceLanguage())) return undefined;
  return profile.model ?? models.power[0]?.id;
}

export function modelSummary(
  profile?: Pick<Profile, "mode" | "model">,
  models?: ModelCatalog,
): string {
  if (profile?.mode !== "Power") return t("modelSettings.balanced");
  if (chineseInterface(interfaceLanguage())) return t("common.pro");
  if (!models) return t("modelSettings.power");
  const id = selectedPowerModel(profile, models);
  const model =
    models.power.find((choice) => choice.id === id) ??
    (models.admin ? models.catalog.find((choice) => choice.id === id) : undefined);
  return model ? t("models.powerName", { name: model.name }) : t("modelSettings.power");
}

export function modelChoicePatch(
  id: string,
  models: ModelCatalog,
  adminChoice = false,
): { model: string | null; mode?: "Power" } {
  if (
    chineseInterface(interfaceLanguage()) ||
    !(adminChoice ? (models.admin ? models.catalog : []) : models.power).some((choice) => choice.id === id)
  )
    throw new Error(
      t("models.thisModelNoLongerAvailable"),
    );
  return adminChoice
    ? { mode: "Power", model: id }
    : { model: id === models.power[0]?.id ? null : id };
}

export function modelFooter(group: boolean, editsAgent: boolean): string {
  return t(!editsAgent ? "models.onlyOwnerCanChange" : group ? "models.onlyForGroup" : "models.onlyForPersonal");
}
