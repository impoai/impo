// Pure parts of the composer camera (docs/composer.md), testable without a browser.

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
        title: "Camera access is off",
        description: desktop
          ? "In System Settings → Privacy & Security → Camera, allow Impo. If macOS asks, quit and reopen Impo. You can still attach photos from Photos or Files."
          : "Allow the camera for this site in your browser’s site-permission controls. You can still attach photos from Photos or Files.",
        retry: false,
      };
    case "NotFoundError":
    case "OverconstrainedError":
      return {
        title: "No camera found",
        description: "Connect a camera, or attach a photo from Photos or Files instead.",
        retry: true,
      };
    case "NotReadableError":
    case "AbortError":
      return {
        title: "The camera is busy",
        description: "Another app may be using the camera. Close it, then try again.",
        retry: true,
      };
    default:
      return {
        title: "The camera couldn’t start",
        description: "Try again, or attach a photo from Photos or Files instead.",
        retry: true,
      };
  }
}

/** `Photo 2026-10-25 14.03.07.jpg`, in local time. */
export function photoFileName(date: Date): string {
  const two = (value: number) => String(value).padStart(2, "0");
  return `Photo ${date.getFullYear()}-${two(date.getMonth() + 1)}-${two(date.getDate())} ${two(date.getHours())}.${two(date.getMinutes())}.${two(date.getSeconds())}.jpg`;
}
