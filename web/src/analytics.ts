import { createUsageAnalytics } from "./analytics-core.mjs";

export const usageAnalytics = createUsageAnalytics(
  window,
  import.meta.env.PROD && window.location.hostname === "impo.ai",
);
