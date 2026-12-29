export function ImpoMark({
  animated = false,
  compact = false,
}: {
  animated?: boolean;
  compact?: boolean;
}) {
  return (
    <span
      className={`impo-mark ${animated ? "impo-mark-loading" : ""} ${compact ? "impo-mark-compact" : ""}`}
      aria-hidden="true"
    >
      <span className="impo-mark-body" />
      <span className="impo-mark-dot" />
    </span>
  );
}
