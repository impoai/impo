import { useInterfaceLanguage } from "./i18n/react";
import { t } from "./i18n/runtime";
import { useEffect, useMemo, useRef, useState } from "react";
import { Check, ChevronDown, Search } from "lucide-react";
import { Popover } from "@astryxdesign/core/Popover";
import {
  countries,
  examplePlaceholder,
  pinnedCountries,
  searchCountries,
  typePhone,
  type Country,
  type CountryCode,
} from "./phone-number";



/** Flag and calling code on the left, the national number on the right: the same field on every client. */
export function PhoneNumberField({
  country,
  text,
  onChange,
  onEnter,
  autoFocus,
}: {
  country: CountryCode;
  text: string;
  onChange(country: CountryCode, text: string): void;
  onEnter?(): void;
  autoFocus?: boolean;
}) {
  const input = useRef<HTMLInputElement>(null);
  return (
    <div className="phone-field">
      <span className="phone-field-label" id="phone-field-label">
        {t("phoneNumberField.phoneNumber")}
      </span>
      <div className="phone-field-row">
        <CountryPicker
          country={country}
          onSelect={(code) => {
            onChange(code, typePhone(code, text).text);
            input.current?.focus();
          }}
        />
        <input
          ref={input}
          className="phone-field-number"
          aria-labelledby="phone-field-label"
          type="tel"
          inputMode="tel"
          autoComplete="tel-national"
          autoFocus={autoFocus}
          placeholder={examplePlaceholder(country)}
          value={text}
          onChange={(event) => {
            let typed = event.target.value;
            // Deleting a "(" ")" "-" or space removes the digit before it, or formatting would put it straight back.
            const digits = (value: string) => value.replace(/\D/g, "");
            if (typed.length < text.length && digits(typed) === digits(text))
              typed = digits(typed).slice(0, -1);
            const next = typePhone(country, typed);
            onChange(next.country, next.text);
          }}
          onKeyDown={(event) => event.key === "Enter" && onEnter?.()}
        />
      </div>
    </div>
  );
}

export function CountryPicker({ country, onSelect }: { country: CountryCode; onSelect(code: CountryCode): void }) {
  const { language } = useInterfaceLanguage();
  const all = useMemo(() => countries(language), [language]);
  const current = all.find((entry) => entry.code === country) ?? all[0];
  const [picking, setPicking] = useState(false);
  return (
    <Popover
      isOpen={picking}
      onOpenChange={setPicking}
      placement="below"
      alignment="start"
      width={320}
      padding={0}
      label={t("phoneNumberField.countryOrRegion")}
      content={
        <CountryList
          countries={all}
          selected={country}
          onSelect={(code) => {
            setPicking(false);
            onSelect(code);
          }}
        />
      }
    >
      {(trigger) => (
        <button
          {...trigger}
          type="button"
          className="phone-field-country"
          aria-label={t("phoneNumberField.countryOrRegionNameDial", { name: current.name, dial: current.dial })}
        >
          <span className="phone-field-flag" aria-hidden="true">
            {current.flag}
          </span>
          <span>{current.dial}</span>
          <ChevronDown size={14} aria-hidden="true" />
        </button>
      )}
    </Popover>
  );
}

function CountryList({
  countries: all,
  selected,
  onSelect,
}: {
  countries: Country[];
  selected: CountryCode;
  onSelect(code: CountryCode): void;
}) {
  const [query, setQuery] = useState("");
  const search = useRef<HTMLInputElement>(null);
  useEffect(() => search.current?.focus(), []);
  const pinned = searchCountries(
    pinnedCountries.map((code) => all.find((entry) => entry.code === code)!),
    query,
  );
  const rest = searchCountries(
    all.filter((entry) => !pinnedCountries.includes(entry.code)),
    query,
  );
  const row = (entry: Country) => (
    <li key={entry.code}>
      <button
        type="button"
        className="country-row"
        aria-current={entry.code === selected}
        onClick={() => onSelect(entry.code)}
      >
        <span className="phone-field-flag" aria-hidden="true">
          {entry.flag}
        </span>
        <span className="country-row-name">{entry.name}</span>
        <span className="country-row-dial">{entry.dial}</span>
        <span className="country-row-check" aria-hidden="true">
          {entry.code === selected && <Check size={16} />}
        </span>
      </button>
    </li>
  );
  return (
    <div className="country-list">
      <label className="country-search">
        <Search size={16} aria-hidden="true" />
        <input
          ref={search}
          placeholder={t("phoneNumberField.searchCountries")}
          aria-label={t("phoneNumberField.searchCountries")}
          value={query}
          onChange={(event) => setQuery(event.target.value)}
          onKeyDown={(event) => {
            const first = pinned[0] ?? rest[0];
            if (event.key === "Enter" && first) onSelect(first.code);
          }}
        />
      </label>
      <ul className="country-rows">
        {pinned.map(row)}
        {pinned.length > 0 && rest.length > 0 && (
          <li className="country-divider" role="separator" />
        )}
        {rest.map(row)}
        {!pinned.length && !rest.length && (
          <li className="country-empty">{t("phoneNumberField.noMatches")}</li>
        )}
      </ul>
    </div>
  );
}

/** Six digits with the platform's one-time-code autofill; complete codes submit themselves. */
export function CodeField({
  value,
  onChange,
  onComplete,
}: {
  value: string;
  onChange(value: string): void;
  onComplete(code: string): void;
}) {
  return (
    <div className="phone-field">
      <span className="phone-field-label" id="code-field-label">
        {t("phoneNumberField.code")}
      </span>
      <input
        className="code-field"
        aria-labelledby="code-field-label"
        inputMode="numeric"
        autoComplete="one-time-code"
        autoFocus
        maxLength={6}
        placeholder="000000"
        value={value}
        onChange={(event) => {
          const digits = event.target.value.replace(/\D/g, "").slice(0, 6);
          onChange(digits);
          if (digits.length === 6) onComplete(digits);
        }}
      />
    </div>
  );
}
