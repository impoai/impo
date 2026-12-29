import { Zap } from "lucide-react";
import type { CSSProperties, ReactNode } from "react";
import { t } from "./i18n/runtime";

export const boostBadgeLabel = (boosted: boolean) => t(boosted ? "boost.boosted" : "boost.notBoosted");

export const boostedName = (name: string) => t("boost.pictureLabel", { name });

export function BoostBadge({ boosted, labeled = false, text, decorative = false }: {
  boosted: boolean | undefined;
  labeled?: boolean;
  text?: string;
  decorative?: boolean;
}) {
  if (boosted === undefined || (!labeled && !boosted)) return null;
  const label = text ?? boostBadgeLabel(boosted);
  const icon = <Zap className="boost-badge-icon" aria-hidden="true" fill={boosted ? "currentColor" : "none"} />;
  if (labeled)
    return <span className="boost-badge" data-boosted={boosted || undefined} data-testid="group.boost.badge">
      {icon}<span>{label}</span>
    </span>;
  return <span className="boost-badge" data-boosted data-testid="group.boost.badge"
    {...(decorative ? { "aria-hidden": true } : { role: "img", "aria-label": label })}>{icon}</span>;
}

export type BoostPictureShape = "rounded" | "circle" | "capsule";

export function BoostedPicture({ boosted, size, shape, pop = false, children }: {
  boosted: boolean | undefined;
  size: number;
  shape: BoostPictureShape;
  pop?: boolean;
  children: ReactNode;
}) {
  return (
    <span className="boost-picture" data-boosted={boosted || undefined} data-shape={shape} data-pop={pop || undefined}
      style={{ "--boost-size": `${size}px` } as CSSProperties}>
      {children}
      {boosted && (
        <span className="boost-picture-badge" aria-hidden="true" data-testid="group.boost.picture">
          <Zap fill="currentColor" strokeWidth={1.5} />
        </span>
      )}
    </span>
  );
}

export function BoosterMark() {
  return <span className="boost-badge booster-mark" data-boosted role="img" aria-label={t("boost.booster")}
    data-testid="group.member.booster">
    <Zap className="boost-badge-icon" aria-hidden="true" fill="currentColor" />
  </span>;
}
