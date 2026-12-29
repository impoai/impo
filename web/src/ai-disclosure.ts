import type { MessageId } from "./i18n/catalog";
import { chineseInterface, type InterfaceLanguage } from "./i18n/languages";
import { t } from "./i18n/runtime";

type Recipient = readonly [name: MessageId, role: MessageId];

const agentServices = [
  ["aIConsent.rebyte", "aIConsent.runsImpoSAgentPasses"],
  ["aIConsent.deepSeek", "aIConsent.balancedWork"],
  ["aIConsent.metaMuse", "aIConsent.metaVideo"],
] as const satisfies readonly Recipient[];

const byteDanceServices = [
  ["aIConsent.bytedanceSeedream", "aIConsent.makesImagesFreePlanThrough"],
  ["aIConsent.bytedanceDoubao", "aIConsent.turnsVoiceIntoTextWhen"],
] as const satisfies readonly Recipient[];

const chineseRecipients = [
  ...agentServices,
  ...byteDanceServices,
  ["aIConsent.google", "aIConsent.googleServices"],
  ["aIConsent.openAi", "aIConsent.openAiProServices"],
  ["aIConsent.anthropic", "aIConsent.anthropicServices"],
] as const satisfies readonly Recipient[];

const englishRecipients = [
  ...agentServices,
  ["aIConsent.anthropicClaude", "aIConsent.claudePowerMode"],
  ["aIConsent.otherModels", "aIConsent.onlyWhenImpoProOwner"],
  ...byteDanceServices,
  ["aIConsent.googleGemini", "aIConsent.googleServices"],
  ["aIConsent.openAi", "aIConsent.openAiServices"],
] as const satisfies readonly Recipient[];

export function disclosureRecipients(language: InterfaceLanguage): readonly Recipient[] {
  return chineseInterface(language) ? chineseRecipients : englishRecipients;
}

export const aiDisclosure = {
  get title() { return t("aIConsent.allowAiProcessing"); },
  get intro() { return t("aIConsent.impoAiAgentAnswerYou"); },
  get sent() { return [
    t("aIConsent.yourMessagesVoiceMessagesPhotos"),
    t("aIConsent.rewindRecordingsTheirTranscriptsPlaces"),
    t("aIConsent.yourLocationWhenQuestionDepends"),
    t("aIConsent.dataYouAskAboutFrom"),
    t("aIConsent.momentsAboutEveryFourHours"),
    t("aIConsent.yourProfileNameLanguagesCity"),
    t("aIConsent.ifYouTurnPhotoRecap"),
    t("aIConsent.groupYourSharedLocationTrail"),
  ]; },
  get closing() { return t("aIConsent.impoSharesYourDataWith"); },
  privacyURL: "https://impo.ai/privacy/#ai",
};
