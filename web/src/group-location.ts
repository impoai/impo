import { t } from "./i18n/runtime";
export function groupLocationLine(sharing: boolean) {
  return t(sharing ? "groupRules.locationOn" : "groupRules.locationOff");
}

export function browserPosition(geolocation: Pick<Geolocation, "getCurrentPosition"> | undefined) {
  return new Promise<GeolocationPosition>((resolve, reject) => {
    if (!geolocation) {
      reject(new Error(t("groupLocation.locationUnavailableThisBrowser")));
      return;
    }
    geolocation.getCurrentPosition(resolve, (error) => {
      reject(new Error(error.code === 1
        ? t("groupLocation.allowLocationImpoYourBrowser")
        : t("groupLocation.couldnTFindYourLocation")));
    }, { timeout: 15_000, maximumAge: 0 });
  });
}

export async function changeGroupLocation(
  on: boolean,
  save: (sharing: boolean) => Promise<boolean>,
  locate?: () => Promise<GeolocationPosition>,
) {
  const position = on && locate ? await locate() : undefined;
  const sharing = await save(on);
  return { sharing, position: sharing ? position : undefined };
}
