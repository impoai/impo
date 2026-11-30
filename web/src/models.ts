import type { Profile } from "./api/types";

export type Model = { id: string; name: string; maker: string };
export type ModelCatalog = { power: Model[]; catalog: Model[] };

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
  return profile.model ?? models.power[0]?.id;
}

export function modelSummary(
  profile?: Pick<Profile, "mode" | "model">,
  models?: ModelCatalog,
): string {
  if (profile?.mode !== "Power") return "Balanced";
  if (!models) return "Power";
  const id = selectedPowerModel(profile, models);
  const model =
    models.catalog.find((choice) => choice.id === id) ??
    models.power.find((choice) => choice.id === id);
  return model ? `Power · ${model.name}` : "Power";
}

/** Only the server catalog supplies selectable IDs. Debug choices also turn on Power atomically. */
export function modelChoicePatch(
  id: string,
  models: ModelCatalog,
  debug = false,
): { model: string | null; mode?: "Power" } {
  if (
    !(debug ? models.catalog : models.power).some((choice) => choice.id === id)
  )
    throw new Error(
      "This model is no longer available. Refresh the model list.",
    );
  return debug
    ? { mode: "Power", model: id }
    : { model: id === models.power[0]?.id ? null : id };
}

export function modelFooter(family?: string): string {
  return `Applies to the next reply and Moments post ${family ? `for everyone in ${family}` : "on all your devices"}. Work already running keeps its model.`;
}
