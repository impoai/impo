import type { ReactNode } from "react";
import { VStack } from "@astryxdesign/core/Layout";
import { t } from "./i18n/runtime";

export function ComposerNotices({ children, status, summonHint = false }: { children?: ReactNode; status?: ReactNode; summonHint?: boolean }) {
  return (
    <>
      <VStack className="composer-inline-notices" gap={2}>{children}</VStack>
      {(status || summonHint) && <div className="composer-overlays">
        {status}
        {summonHint && <p className="group-ask-hint" role="status">{t("groupRules.askActive")}</p>}
      </div>}
    </>
  );
}
