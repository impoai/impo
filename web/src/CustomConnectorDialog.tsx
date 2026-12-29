import { t, interfaceLanguage } from "./i18n/runtime";
import { useEffect, useRef, useState } from 'react';
import { Button, Confirm, Dialog, DialogBody, DialogFooter, DialogHeader, ErrorNotice, HStack, Select, TextInput, VStack } from './ui';
import { useSession } from './session';
import { safeHTTPS } from './api/client';
import type { Connector } from './api/types';
import { ConnectorLogo } from './ConnectorLogo';
import { testSavedCustomConnector } from './custom-connector-control';

const authOptions = [
  { value: 'none', get label() { return t("customConnectorDialog.noAuthentication"); } }, { value: 'bearer', get label() { return t("customConnectorDialog.bearerToken"); } },
  { value: 'headers', get label() { return t("customConnectorDialog.customHeaders"); } }, { value: 'oauth', get label() { return t("customConnectorDialog.oauth"); } },
];

const shortList = (names: string[]) => new Intl.ListFormat(interfaceLanguage()).format(names.slice(0, 5)) + (names.length > 5 ? "…" : "");

/** Secret inputs live only in this mounted dialog, never in a query cache or browser storage. */
export function CustomConnectorDialog({ connector, editable, close, changed }: { connector?: Connector; editable: boolean; close: () => void; changed: () => Promise<unknown> }) {
  const { api } = useSession();
  const [id] = useState(() => connector?.id ?? crypto.randomUUID());
  const [current, setCurrent] = useState(connector);
  const [name, setName] = useState(connector?.name ?? '');
  const [url, setURL] = useState('');
  const [authType, setAuthType] = useState(connector?.authType ?? 'none');
  const [bearer, setBearer] = useState('');
  const [headers, setHeaders] = useState([{ key: '', value: '' }]);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>();
  const alive = useRef(true);
  useEffect(() => { alive.current = true; return () => { alive.current = false; }; }, [api]);
  const base = `/connectors/custom/${id}`;
  const dismiss = (open: boolean) => { if (!open && !busy) close(); };
  async function save() {
    if (!editable) return;
    const entries = headers.filter(h => h.key || h.value);
    if (entries.some(h => !h.key.trim() || !h.value) || new Set(entries.map(h => h.key.toLowerCase())).size !== entries.length) {
      setError(new Error(t("customConnectorDialog.eachHeaderNeedsUniqueName"))); return;
    }
    const desktop = window.impoDesktop;
    const popup = authType === 'oauth' && !desktop ? window.open('about:blank', '_blank') : null;
    if (authType === 'oauth' && !desktop && !popup) { setError(new Error(t("customConnectorDialog.allowPopWindowsThenTry"))); return; }
    if (popup) popup.opener = null;
    setBusy(true); setError(undefined);
    try {
      const staged = await api.mutate<Connector>(base, {
        requestId: crypto.randomUUID(), ...(current?.revision ? { expectedRevision: current.revision } : {}), name, ...(url ? { url } : {}), authType,
        ...(authType === 'bearer' && bearer ? { bearer } : {}),
        ...(authType === 'headers' && entries.length ? { headers: Object.fromEntries(entries.map(h => [h.key.trim(), h.value])) } : {}),
      }, 'PUT');
      if (!alive.current) { popup?.close(); return; }
      setCurrent(staged); setBearer(''); setHeaders([{ key: '', value: '' }]); setURL('');
      const result = await api.mutate<{ connector: Connector; redirectURL?: string }>(`${base}/${authType === 'oauth' ? 'authorize' : 'test'}`, { expectedRevision: staged.revision });
      if (!alive.current) { popup?.close(); return; }
      if (authType === 'oauth') {
        const redirect = safeHTTPS(result.redirectURL);
        if (!redirect) throw new Error(t("customConnectorDialog.serverDidNotReturnValid"));
        if (desktop) await desktop.openExternal(redirect);
        else if (popup) popup.location.href = redirect;
      }
      await changed(); if (alive.current) close();
    } catch (e) {
      popup?.close();
      if (alive.current) {
        setError(e);
        // A command can commit before its response is lost. Recover its revision, never resend blindly.
        try { const latest = await api.get<Connector>(base); if (alive.current) setCurrent(latest); } catch { /* The original failure remains visible. */ }
        await changed();
      }
    } finally { if (alive.current) setBusy(false); }
  }
  async function test() {
    if (!current || !editable) return;
    setBusy(true); setError(undefined);
    try {
      const result = await testSavedCustomConnector(api, id, current.revision);
      if (!alive.current) return;
      if (result.connector) setCurrent(result.connector);
      setError(result.error);
      await changed();
    } catch (e) { if (alive.current) setError(e); }
    finally { if (alive.current) setBusy(false); }
  }
  return <Dialog isOpen purpose="form" onOpenChange={dismiss} width="min(100%, 36rem)">
    <DialogHeader title={connector ? t("customConnectorDialog.manageCustomConnector") : t("connections.addCustomConnector")} onOpenChange={dismiss} />
    <DialogBody>
      <p>{t("customConnectorDialog.impoConnectsThisRemoteMcp")}</p>
      {current && <VStack gap={1}>
        <HStack vAlign="center" gap={2}>
          <ConnectorLogo app={current} />
          <p>{t("connector.status", { status: current.status })} · {t("connector.tools", { count: current.toolCount ?? 0 })}{current.testedAt ? t("customConnectorDialog.testedValue", { value: new Date(current.testedAt).toLocaleString(interfaceLanguage()) }) : ''}</p>
        </HStack>
        {!!current.skippedTools?.length && <p style={{ overflowWrap: "anywhere" }}>{t("connector.toolsSkipped", { count: current.skippedTools.length, names: shortList(current.skippedTools.map(tool => tool.name)) })}</p>}
        {current.pendingEdit && <p>{t("customConnectorDialog.changesAreNotActiveUntil")}</p>}
        {current.error && <ErrorNotice error={new Error(current.error)} />}
      </VStack>}
      <TextInput label={t("customConnectorDialog.name")} value={name} onChange={setName} isDisabled={busy || !editable} width="100%" />
      <TextInput label={current ? t("customConnectorDialog.replaceEndpointUrlOptional") : t("customConnectorDialog.httpsMcpEndpointUrl")} value={url} onChange={setURL}
        placeholder={current?.url ?? 'https://example.com/mcp'} description={current ? t("customConnectorDialog.leaveBlankKeepSavedEndpoint") : t("customConnectorDialog.usePublicHttpsEndpoint")} isDisabled={busy || !editable} autoComplete="off" width="100%" />
      <Select label={t("customConnectorDialog.authentication")} options={authOptions} value={authType} onChange={value => { setAuthType(String(value)); setBearer(''); setHeaders([{ key: '', value: '' }]); }} isDisabled={busy || !editable} width="100%" />
      {authType === 'bearer' && <TextInput label={current ? t("customConnectorDialog.replacementBearerTokenOptional") : t("customConnectorDialog.bearerToken")} type="password" value={bearer} onChange={setBearer} autoComplete="new-password" isDisabled={busy || !editable} width="100%" />}
      {authType === 'headers' && <VStack gap={3}>
        {current?.headerNames?.length ? <p>{t("connector.configured", { headers: new Intl.ListFormat(interfaceLanguage()).format(current.headerNames) })}</p> : null}
        {headers.map((header, index) => <VStack key={index} gap={2}>
          <TextInput label={t("customConnectorDialog.headerValueName", { value: index + 1 })} value={header.key} isDisabled={busy || !editable} onChange={key => setHeaders(rows => rows.map((row, i) => i === index ? { ...row, key } : row))} width="100%" />
          <TextInput label={t("customConnectorDialog.headerValueValue", { value: index + 1 })} type="password" autoComplete="new-password" value={header.value} isDisabled={busy || !editable} onChange={value => setHeaders(rows => rows.map((row, i) => i === index ? { ...row, value } : row))} width="100%" />
          {headers.length > 1 && <Button label={t("customConnectorDialog.removeHeader")} variant="ghost" isDisabled={busy || !editable} onClick={() => setHeaders(rows => rows.filter((_, i) => i !== index))} />}
        </VStack>)}
        <Button label={t("customConnectorDialog.addHeader")} variant="secondary" isDisabled={!editable || busy || headers.length >= 16} onClick={() => setHeaders(rows => [...rows, { key: '', value: '' }])} />
      </VStack>}
      {authType === 'oauth' && <p>{t("customConnectorDialog.signThroughServerSOauth")}</p>}
      {!!error && <ErrorNotice error={error} />}
    </DialogBody>
    <DialogFooter>
      {current && editable && !busy && <Confirm title={t("customConnectorDialog.deleteName", { name: current.name })} description={t("customConnectorDialog.yourAgentWillLoseAccess")} label={t("ui.delete")} triggerVariant="secondary" action={async () => { await api.mutate(base, { expectedRevision: current.revision }, 'DELETE'); await changed(); if (alive.current) close(); }} />}
      {current && editable && <Button label={t("customConnectorDialog.testSavedConnection")} variant="secondary" isDisabled={busy || !editable} onClick={() => void test()} />}
      <Button label={t("settings.cancel")} variant="ghost" isDisabled={busy} onClick={close} />
      {editable && <Button label={authType === 'oauth' ? t("customConnectorDialog.signSave") : t("customConnectorDialog.testSave")} isLoading={busy} isDisabled={!name.trim() || (!current && !url.trim())} onClick={() => void save()} />}
    </DialogFooter>
  </Dialog>;
}
