import { Lock } from "lucide-react";
import { t } from "./i18n/runtime";
import { HStack } from "./ui";

export function GroupWorkNotice() {
  return <HStack gap={2} vAlign="center" hAlign="center" role="status" data-testid="group-invite-required">
    <Lock size={16} aria-hidden="true" />
    <small>{t("groupWork.inviteRequired")}</small>
  </HStack>;
}
