import { Avatar } from "@astryxdesign/core/Avatar";
import type { Profile } from "./api/types";
import { avatarURL, personalAgentName } from "./personal-agent";

export function PersonalAgentAvatar({
  profile,
  size = "md",
}: {
  profile?: Profile;
  size?: "sm" | "md";
}) {
  const image = avatarURL(profile?.avatarIndex);
  return (
    <Avatar
      src={image}
      name={profile?.assistantName?.trim() || undefined}
      alt={`${personalAgentName(profile)} avatar`}
      size={size}
      tooltip={false}
      className="personal-agent-avatar"
    />
  );
}
