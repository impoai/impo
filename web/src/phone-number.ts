import {
  AsYouType,
  getCountries,
  getCountryCallingCode,
  getExampleNumber,
  parsePhoneNumberFromString,
  type CountryCode,
} from "libphonenumber-js/mobile";
import examples from "libphonenumber-js/mobile/examples";

export type { CountryCode };
export interface Country {
  code: CountryCode;
  name: string;
  dial: string;
  flag: string;
}

/** Pinned above the A–Z list on every client. */
export const pinnedCountries: CountryCode[] = ["US", "CA"];

export function flag(code: string) {
  return String.fromCodePoint(
    ...[...code.toUpperCase()].map((letter) => 0x1f1a5 + letter.charCodeAt(0)),
  );
}

export function countries(locale: string): Country[] {
  const names = new Intl.DisplayNames([locale, "en"], { type: "region" });
  return getCountries()
    .map((code) => ({
      code,
      name: names.of(code) ?? code,
      dial: `+${getCountryCallingCode(code)}`,
      flag: flag(code),
    }))
    .sort((a, b) => a.name.localeCompare(b.name, locale));
}

/** The device region when it has a calling code, else the United States. */
export function defaultCountry(languages: readonly string[]): CountryCode {
  const supported = new Set<string>(getCountries());
  for (const language of languages) {
    const region = new Intl.Locale(language).maximize().region;
    if (region && supported.has(region)) return region as CountryCode;
  }
  return "US";
}

export function matchesCountry(country: Country, query: string) {
  const text = query.trim().toLowerCase();
  if (!text) return true;
  const digits = text.replace(/\D/g, "");
  return (
    country.name.toLowerCase().includes(text) ||
    country.code.toLowerCase() === text ||
    (!!digits && country.dial.slice(1).startsWith(digits))
  );
}

/** Names that start with the query come first, then the rest in their usual order. */
export function searchCountries(list: Country[], query: string) {
  const text = query.trim().toLowerCase();
  const matches = list.filter((country) => matchesCountry(country, text));
  if (!text) return matches;
  const starts = (country: Country) =>
    country.name.toLowerCase().startsWith(text) ||
    country.code.toLowerCase() === text;
  return [
    ...matches.filter(starts),
    ...matches.filter((country) => !starts(country)),
  ];
}

export function examplePlaceholder(country: CountryCode) {
  return getExampleNumber(country, examples)?.formatNational() ?? "";
}

/** Formats what the person typed as a national number; a leading + may switch the country. */
export function typePhone(country: CountryCode, typed: string) {
  if (typed.trim().startsWith("+")) {
    const formatter = new AsYouType();
    const international = formatter.input(typed);
    const parsed = formatter.getNumber();
    const detected = formatter.getCountry();
    if (parsed && detected)
      return {
        country: detected,
        text: new AsYouType(detected).input(parsed.formatNational()),
      };
    return { country, text: international };
  }
  return { country, text: new AsYouType(country).input(typed) };
}

/** The E.164 number when it is a valid mobile number for the country, else null. */
export function e164(country: CountryCode, text: string) {
  const parsed = parsePhoneNumberFromString(text, country);
  return parsed?.isValid() ? parsed.number : null;
}

/** "+1 415 555 0100" with the flag, for "the code sent to …". */
export function displayPhone(number: string) {
  const parsed = parsePhoneNumberFromString(number);
  if (!parsed) return number;
  return `${parsed.country ? `${flag(parsed.country)} ` : ""}${parsed.formatInternational()}`;
}
