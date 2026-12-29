import { useState, type CSSProperties } from "react";
import { safeHTTPS } from "./api/client";
import type { Connector } from "./api/types";
import { connectorLogoColors } from "./palette";

export function connectorLogoIndex(toolkit: string) {
  let hash = 0x811c9dc5;
  for (const char of toolkit.toLowerCase()) hash = Math.imul(hash ^ char.codePointAt(0)!, 0x01000193);
  return (hash >>> 0) % connectorLogoColors.length;
}

export function ConnectorLogo({ app, compact = false }: {
  app: Pick<Connector, "toolkit" | "name" | "logoURL">;
  compact?: boolean;
}) {
  const url = safeHTTPS(app.logoURL);
  const [failed, setFailed] = useState<string>();
  const logo = url && failed !== url ? url : undefined;
  const style = {
    "--connector-logo-tint": connectorLogoColors[connectorLogoIndex(app.toolkit)],
    "--connector-logo-ink": "#fff",
  } as CSSProperties;
  const letter = Array.from(app.name.trim() || app.toolkit)[0]?.toUpperCase();
  return (
    <span className="connector-logo" data-compact={compact || undefined} data-logo={!!logo || undefined} style={style} aria-hidden="true">
      {logo ? <img key={logo} src={logo} alt="" decoding="async" loading="lazy" referrerPolicy="no-referrer"
        onError={() => setFailed(logo)} /> : letter}
    </span>
  );
}
