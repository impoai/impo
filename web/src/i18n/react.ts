import { useSyncExternalStore } from "react";
import { languageState, subscribeLanguage } from "./runtime";

export const useInterfaceLanguage = () =>
  useSyncExternalStore(subscribeLanguage, languageState, languageState);
