import { t } from "./i18n/runtime";

export function avatarURL(appearance: "light" | "dark" = "light") {
  return appearance === "dark" ? "/app/assets/avatar-impo-dark.png" : "/app/assets/avatar-impo.png";
}

export const personalAgentName = () => t("app.agentName");
export const personalAgentReference = personalAgentName;
