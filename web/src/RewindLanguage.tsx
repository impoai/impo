import { useEffect, useState } from "react";
import type { RewindLanguages } from "../../contracts/desktop";
import { interfaceLanguage, t } from "./i18n/runtime";
import { Button, ErrorNotice, Loading, Select, VStack } from "./ui";
import { bridgeError } from "./DesktopRewind";

export function RewindLanguage({ account, locale, choose, disabled, locked }: {
  account: string; locale: string; choose: (locale: string) => void; disabled: boolean; locked?: boolean;
}) {
  const [data, setData] = useState<RewindLanguages>();
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>();
  const [attempt, setAttempt] = useState(0);
  useEffect(() => {
    let current = true;
    setError(undefined);
    const request = window.impoDesktop?.rewindLanguages?.({ account });
    if (!request) setData({ state: "unsupported" });
    void request?.then(value => {
      if (current) setData(value);
    }, failure => {
      if (current) setError(bridgeError(failure));
    });
    return () => { current = false; };
  }, [account, attempt]);
  const languages = data?.languages ?? [];
  const selected = languages.find(language => language.locale === locale);
  const names = new Intl.DisplayNames([interfaceLanguage()], { type: "language" });
  const label = (tag: string) => { try { return names.of(tag) ?? tag; } catch { return tag; } };
  const install = async () => {
    setBusy(true);
    setError(undefined);
    try {
      setData(await window.impoDesktop!.rewindLanguages!({ account, install: locale }));
    } catch (failure) { setError(bridgeError(failure)); }
    finally { setBusy(false); }
  };
  return (
    <VStack gap={2}>
      {!data && !error && <Loading />}
      {data && !!languages.length && (
        <Select label={t("localRewind.language")} width="100%" hasSearch={languages.length > 8} value={locale}
          options={[...new Set([locale, ...languages.map(item => item.locale)])].sort()
            .map(value => ({ value, label: label(value) }))}
          onChange={value => { if (value) choose(value); }} isDisabled={busy || disabled || !!locked} />
      )}
      {data && <p className="note-hint" role="status">
        {data.state === "unsupported" || !selected ? t("localRewind.unsupported") :
          selected.installed ? t("localRewind.ready") : t("localRewind.missing")}
      </p>}
      {selected && !selected.installed && <Button label={t("localRewind.install")} variant="secondary"
        isLoading={busy} isDisabled={disabled} onClick={() => void install()} />}
      {!!error && <ErrorNotice error={error} retry={() => setAttempt(n => n + 1)} />}
    </VStack>
  );
}
