import { t } from "./i18n/runtime";
import type { GadgetLocation } from "./api/types";

/** Visual approximation only, never a measured GPS accuracy. */
export const gadgetMapRadius = 25_000;
export function gadgetLocationLabel(location: GadgetLocation | null | undefined): string | undefined {
  return location?.source === "ip" && location.city.trim() && /^[A-Z]{2}$/.test(location.country)
    ? t("gadgetLocation.nearCityCountry", { city: location.city, country: location.country }) : undefined;
}
export function gadgetMapLocation(location: GadgetLocation | null | undefined): GadgetLocation | undefined {
  return gadgetLocationLabel(location) && Number.isFinite(location!.latitude) && Math.abs(location!.latitude) <= 90
    && Number.isFinite(location!.longitude) && Math.abs(location!.longitude) <= 180 ? location! : undefined;
}
