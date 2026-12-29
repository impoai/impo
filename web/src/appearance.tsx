import { materialColors } from "./palette";
import {
  createContext,
  useContext,
  useEffect,
  useState,
  type ReactNode,
} from "react";

export type Appearance = "system" | "light" | "dark";
const storageKey = "impo:appearance";
export function appearanceValue(value: unknown): Appearance {
  return value === "light" || value === "dark" ? value : "system";
}
function savedAppearance(): Appearance {
  try {
    return appearanceValue(localStorage.getItem(storageKey));
  } catch {
    return "system";
  }
}
const AppearanceContext = createContext<{
  appearance: Appearance;
  resolved: "light" | "dark";
  setAppearance: (value: Appearance) => void;
}>({ appearance: "system", resolved: "light", setAppearance: () => {} });

export function AppearanceProvider({ children }: { children: ReactNode }) {
  const [appearance, setValue] = useState(savedAppearance);
  const [systemDark, setSystemDark] = useState(
    () => matchMedia("(prefers-color-scheme: dark)").matches,
  );
  const resolved =
    appearance === "system" ? (systemDark ? "dark" : "light") : appearance;
  useEffect(() => {
    const query = matchMedia("(prefers-color-scheme: dark)");
    const update = () => setSystemDark(query.matches);
    const storage = (event: StorageEvent) => {
      if (event.key === storageKey || event.key === null)
        setValue(savedAppearance());
    };
    query.addEventListener("change", update);
    window.addEventListener("storage", storage);
    update();
    return () => {
      query.removeEventListener("change", update);
      window.removeEventListener("storage", storage);
    };
  }, []);
  useEffect(() => {
    document.documentElement.style.colorScheme =
      appearance === "system" ? "light dark" : appearance;
    document
      .querySelector('meta[name="theme-color"]')
      ?.setAttribute("content", materialColors.canvas[resolved === "dark" ? 1 : 0]);
  }, [appearance, resolved]);
  useEffect(() => {
    const desktop = (window as { impoDesktop?: { setAppearance?: (value: Appearance) => Promise<unknown> } }).impoDesktop;
    void desktop?.setAppearance?.(appearance).catch(() => {});
  }, [appearance]);
  function setAppearance(value: Appearance) {
    setValue(value);
    try {
      localStorage.setItem(storageKey, value);
    } catch {
      /* Keep the choice usable when browser storage is unavailable. */
    }
  }
  return (
    <AppearanceContext value={{ appearance, resolved, setAppearance }}>
      {children}
    </AppearanceContext>
  );
}
export const useAppearance = () => useContext(AppearanceContext);
