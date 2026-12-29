import en from "./en.json";
import type { InterfaceLanguage } from "./languages";

export type MessageId = keyof typeof en;
export type Catalog = Record<MessageId, string>;

export const english = en;

export async function loadCatalog(language: InterfaceLanguage): Promise<Catalog> {
  switch (language) {
    case "zh-CN":
      return (await import("./zh-CN.json")).default;
    case "zh-TW":
      return (await import("./zh-TW.json")).default;
    case "ja-JP":
      return (await import("./ja.json")).default;
    case "ko-KR":
      return (await import("./ko.json")).default;
    case "es-ES":
      return (await import("./es.json")).default;
    default:
      return english;
  }
}
