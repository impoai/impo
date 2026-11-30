import { useEffect, useRef, useState } from 'react';
import { Button, Confirm, Dialog, DialogBody, DialogFooter, DialogHeader, ErrorNotice, Select, TextInput, VStack } from './ui';
import { useSession } from './session';
import { safeHTTPS } from './api/client';
import type { Connector } from './api/types';
import { testSavedCustomConnector } from './custom-connector-control';

const authOptions = [
  { value: 'none', label: 'No authentication' }, { value: 'bearer', label: 'Bearer token' },
  { value: 'headers', label: 'Custom headers' }, { value: 'oauth', label: 'OAuth' },
];

/** Secret inputs live only in this mounted dialog, never in a query cache or browser storage. */
export function CustomConnectorDialog({ connector, close, changed }: { connector?: Connector; close: () => void; changed: () => Promise<unknown> }) {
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
    const entries = headers.filter(h => h.key || h.value);
    if (entries.some(h => !h.key.trim() || !h.value) || new Set(entries.map(h => h.key.toLowerCase())).size !== entries.length) {
      setError(new Error('Each header needs a unique name and a value.')); return;
    }
    const desktop = window.impoDesktop;
    const popup = authType === 'oauth' && !desktop ? window.open('about:blank', '_blank') : null;
    if (authType === 'oauth' && !desktop && !popup) { setError(new Error('Allow pop-up windows, then try again.')); return; }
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
        if (!redirect) throw new Error('The server did not return a valid sign-in link.');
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
    if (!current) return;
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
    <DialogHeader title={connector ? 'Manage custom connector' : 'Add custom connector'} onOpenChange={dismiss} />
    <DialogBody>
      <p>Impo connects to this remote MCP server to use its tools when you ask. Credentials stay on the Impo server.</p>
      {current && <VStack gap={1}>
        <p>{current.status} · {current.toolCount ?? 0} tools{current.testedAt ? ` · Tested ${new Date(current.testedAt).toLocaleString()}` : ''}</p>
        {current.pendingEdit && <p>Changes are not active until the connection test succeeds.</p>}
        {current.error && <ErrorNotice error={new Error(current.error)} />}
      </VStack>}
      <TextInput label="Name" value={name} onChange={setName} isDisabled={busy} width="100%" />
      <TextInput label={current ? 'Replace endpoint URL (optional)' : 'HTTPS MCP endpoint URL'} value={url} onChange={setURL}
        placeholder={current?.url ?? 'https://example.com/mcp'} description={current ? 'Leave blank to keep the saved endpoint. A new endpoint requires new credentials.' : 'Use a public HTTPS endpoint.'} isDisabled={busy} autoComplete="off" width="100%" />
      <Select label="Authentication" options={authOptions} value={authType} onChange={value => { setAuthType(String(value)); setBearer(''); setHeaders([{ key: '', value: '' }]); }} isDisabled={busy} width="100%" />
      {authType === 'bearer' && <TextInput label={current ? 'Replacement bearer token (optional)' : 'Bearer token'} type="password" value={bearer} onChange={setBearer} autoComplete="new-password" isDisabled={busy} width="100%" />}
      {authType === 'headers' && <VStack gap={3}>
        {current?.headerNames?.length ? <p>Configured: {current.headerNames.join(', ')}. Leave all fields blank to keep them, or enter the complete replacement set.</p> : null}
        {headers.map((header, index) => <VStack key={index} gap={2}>
          <TextInput label={`Header ${index + 1} name`} value={header.key} isDisabled={busy} onChange={key => setHeaders(rows => rows.map((row, i) => i === index ? { ...row, key } : row))} width="100%" />
          <TextInput label={`Header ${index + 1} value`} type="password" autoComplete="new-password" value={header.value} isDisabled={busy} onChange={value => setHeaders(rows => rows.map((row, i) => i === index ? { ...row, value } : row))} width="100%" />
          {headers.length > 1 && <Button label="Remove header" variant="ghost" isDisabled={busy} onClick={() => setHeaders(rows => rows.filter((_, i) => i !== index))} />}
        </VStack>)}
        <Button label="Add header" variant="secondary" isDisabled={busy || headers.length >= 16} onClick={() => setHeaders(rows => [...rows, { key: '', value: '' }])} />
      </VStack>}
      {authType === 'oauth' && <p>Sign in through the server's OAuth provider, then return to Connections. Closing the browser does not finish authorization.</p>}
      {!!error && <ErrorNotice error={error} />}
    </DialogBody>
    <DialogFooter>
      {current && !busy && <Confirm title={`Delete ${current.name}?`} description="Your agent will lose access. Impo removes its saved credentials; revoke API keys or grants at the provider if needed." label="Delete" triggerVariant="secondary" action={async () => { await api.mutate(base, { expectedRevision: current.revision }, 'DELETE'); await changed(); if (alive.current) close(); }} />}
      {current && <Button label="Test saved connection" variant="secondary" isDisabled={busy} onClick={() => void test()} />}
      <Button label="Cancel" variant="ghost" isDisabled={busy} onClick={close} />
      <Button label={authType === 'oauth' ? 'Sign in and save' : 'Test and save'} isLoading={busy} isDisabled={!name.trim() || (!current && !url.trim())} onClick={() => void save()} />
    </DialogFooter>
  </Dialog>;
}
