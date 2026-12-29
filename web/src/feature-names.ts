import { t } from "./i18n/runtime";
/** User-visible feature names shared by Personal and Family surfaces (contracts/feature-names.md). */
export const featureNames = { get photoRecap() { return t("featureNames.photoRecap"); }, get moments() { return t("featureNames.moments"); } } as const;
