import { t } from "./i18n/runtime";
import { Avatar } from "@astryxdesign/core/Avatar";
import { avatarURL, personalAgentName } from "./personal-agent";
import { useAppearance } from "./appearance";

export function PersonalAgentAvatar({ size = "md" }: { size?: "sm" | "md" | 32 | 40 | 48 | 72 }) {
  const { resolved } = useAppearance();
  return (
    <Avatar
      src={avatarURL(resolved)}
      name={personalAgentName()}
      alt={t("personalAgentAvatar.valueAvatar", { value: personalAgentName() })}
      size={size}
      shape="rounded"
      tooltip={false}
      className="personal-agent-avatar"
    />
  );
}
