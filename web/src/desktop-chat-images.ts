export type DesktopChatImages = {
  copyChatImage(bytes: ArrayBuffer): Promise<void>;
  shareChatImage(input: { bytes: ArrayBuffer; name: string; mediaType: string }): Promise<void>;
};
