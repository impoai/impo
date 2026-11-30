import { Avatar } from "@astryxdesign/core/Avatar";
import type { Profile } from "./api/types";
import { avatarURL, personalAgentName } from "./personal-agent";

export function PersonalAgentAvatar({
  profile,
  size = "md",
}: {
  profile?: Pick<Profile, "assistantName" | "avatarIndex">;
  size?: "sm" | "md" | 32 | 40;
}) {
  const image = avatarURL(profile?.avatarIndex ?? 3);
  return (
    <Avatar
      src={image}
      name={personalAgentName()}
      alt={`${personalAgentName()} avatar`}
      size={size}
      shape="rounded"
      tooltip={false}
      className="personal-agent-avatar"
    />
  );
}
