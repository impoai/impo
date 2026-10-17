import type { ComponentProps } from "react";
import { Link, useLocation } from "react-router";

/** Astryx link adapter: open settings over the current page and preserve its state. */
export function SettingsLink({
  href = "/app/settings",
  ...props
}: ComponentProps<"a">) {
  const location = useLocation();
  return (
    <Link
      {...props}
      to={href.replace(/^\/app(?=\/)/, "")}
      state={{ settingsBackground: location }}
    />
  );
}
