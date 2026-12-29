export const mapOrigin = "https://impo-place-map.pages.dev";
export const mapProtocol = "impo.place-map.v1";

export type MapLaunch = {
  type: typeof mapProtocol;
  places: string[];
  index: number;
  language: string;
  appearance: "light" | "dark";
};

const appOrigins = new Set(["https://impo.ai", "https://www.impo.ai", "http://localhost:5178", "http://127.0.0.1:5178"]);
export function validMapSender(origin: string, embedded: boolean) {
  return embedded ? appOrigins.has(origin) : origin === mapOrigin;
}

export function mapLanguage(tag: string) {
  const language = tag.toLowerCase().replaceAll("_", "-");
  if (/^zh(-|$)/.test(language)) return /-(tw|hk|mo|hant)(-|$)/.test(language) ? "zh-TW" : "zh-CN";
  const code = language.split("-")[0];
  return ["ja", "ko", "es"].includes(code) ? code : "en";
}

const excluded = /[\[\]\x00-\x1f\x7f-\x9f|:<>\\`@\u200b-\u200f\u202a-\u202e\u2060-\u206f]|(?:\d[\s()+.-]*){9}|[+-]?\d{1,3}\.\d+\s*[,， ]\s*[+-]?\d{1,3}\.\d+|(?:\d{1,3}\.){3}\d{1,3}/;

export function isMapLaunch(data: unknown): data is MapLaunch {
  if (!data || typeof data !== "object") return false;
  const { type, places, language, index, appearance } = data as MapLaunch;
  return type === mapProtocol && Array.isArray(places) && places.length >= 1 && places.length <= 6
    && Array.from(places).every(place => typeof place === "string" && place.length <= 160 && /\p{L}/u.test(place) && !excluded.test(place))
    && Number.isInteger(index) && index >= -1 && index < places.length
    && typeof language === "string" && (appearance === "dark" || appearance === "light");
}

export function mapCaption(places: string[], fallback: string) {
  const labels = places.map(place => place.split(/[,，]/).map(part => part.trim()));
  const area = labels[0]?.slice(1).join(", ");
  if (area && labels.every(parts => parts.slice(1).join(", ") === area)) return area;
  return places.length === 1 ? places[0] : fallback;
}
