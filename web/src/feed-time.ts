import type { Brief } from "./api/types";

/** Publication is completion, falling back to creation for older posts. */
export function briefPublishedAt(
  brief: Pick<Brief, "completedAt" | "createdAt">,
): string | undefined {
  return [brief.completedAt, brief.createdAt].find(
    (value): value is string => !!value && Number.isFinite(Date.parse(value)),
  );
}
