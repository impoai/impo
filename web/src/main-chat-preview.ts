import type { Profile } from './api/types';

export function mainChatPreview(profile?: Pick<Profile, 'familyChat'>) {
  return profile?.familyChat ?? (import.meta.env?.DEV === true && import.meta.env.VITE_IMPO_CHAT_PREVIEW === '1');
}
