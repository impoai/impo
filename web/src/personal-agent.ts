import { IMPO_AGENT_NAME } from "../../contracts/main-chat-mentions";

export const avatars = [
  "moss",
  "mist",
  "tide",
  "impo",
  "stone",
  "dusk",
] as const;

export function avatarURL(index = 3) {
  if (!Number.isInteger(index)) return undefined;
  const avatar = avatars[index];
  // Index 6 is a device-local photo; the profile API does not transfer its bytes.
  if (!avatar) return undefined;
  return `/app/assets/avatar-${avatar}.png`;
}

export const personalAgentName = () => IMPO_AGENT_NAME;
export const personalAgentReference = personalAgentName;
