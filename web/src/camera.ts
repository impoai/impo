// Pure parts of the composer camera (docs/composer.md), testable without a browser.
import { t } from "./i18n/runtime";

export interface CameraProblem {
  title: string;
  description: string;
  /** Trying again can help: the camera was busy or stopped, not refused or missing. */
  retry: boolean;
}

/** What went wrong opening the camera, in the person's terms. */
export function cameraProblem(error: unknown, desktop: boolean): CameraProblem {
  const name = error instanceof Error || (typeof error === "object" && error && "name" in error)
    ? String((error as { name?: unknown }).name)
    : "";
  switch (name) {
    case "NotAllowedError":
    case "SecurityError":
      return {
        title: t("camera.cameraAccessOff"),
        description: desktop
          ? t("camera.systemSettingsPrivacySecurityCamera")
          : t("camera.allowCameraThisSiteYour"),
        retry: false,
      };
    case "NotFoundError":
    case "OverconstrainedError":
      return {
        title: t("camera.noCameraFound"),
        description: t("camera.connectCameraOrAttachPhoto"),
        retry: true,
      };
    case "NotReadableError":
    case "AbortError":
      return {
        title: t("camera.cameraBusy"),
        description: t("camera.anotherAppMayBeUsing"),
        retry: true,
      };
    default:
      return {
        title: t("camera.cameraCouldnTStart"),
        description: t("camera.tryAgainOrAttachPhoto"),
        retry: true,
      };
  }
}

/** `Photo 2026-10-25 14.03.07.jpg`, in local time. */
export function photoFileName(date: Date): string {
  const two = (value: number) => String(value).padStart(2, "0");
  return t("camera.photoFileName", { date: `${date.getFullYear()}-${two(date.getMonth() + 1)}-${two(date.getDate())}`, time: `${two(date.getHours())}.${two(date.getMinutes())}.${two(date.getSeconds())}` });
}
