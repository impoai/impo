import { useEffect, useRef, useState } from "react";
import { Table, TableBody, TableCell, TableHeader, TableHeaderCell, TableRow } from "@astryxdesign/core/Table";
import { mergeNetworkSnapshots, type NetworkSnapshot } from "../../contracts/network-meter";
import { networkMeter } from "./network-debug";
import { interfaceNumber, interfaceTime, t } from "./i18n/runtime";
import { Button, Dialog, DialogBody, DialogHeader, HStack, VStack } from "./ui";

const endpointName = ({ method, path }: { method: string; path: string }) => `${method} ${path}`;
const bytes = (size: number) => interfaceNumber(size, { style: "unit", unit: "byte", unitDisplay: "short" });
const duration = (ms: number) => interfaceNumber(ms / 1000, { style: "unit", unit: "second", unitDisplay: "short", maximumFractionDigits: 1 });

function elapsed(ms: number) {
  const seconds = Math.max(0, Math.floor(ms / 1000));
  return `${Math.floor(seconds / 60)}:${String(seconds % 60).padStart(2, "0")}`;
}

export function NetworkDebugPanel() {
  const [browser, setBrowser] = useState(() => networkMeter.snapshot());
  const [desktop, setDesktop] = useState<NetworkSnapshot>();
  const [now, setNow] = useState(Date.now);
  const [opened, setOpened] = useState<string>();
  const resetAt = useRef(0);
  useEffect(() => {
    let active = true;
    let reading = false;
    const refresh = async () => {
      setNow(Date.now());
      setBrowser(networkMeter.snapshot());
      if (reading || !window.impoDesktop?.networkSnapshot) return;
      reading = true;
      try {
        const snapshot = await window.impoDesktop.networkSnapshot();
        if (active && snapshot.since >= resetAt.current) setDesktop(snapshot);
      } catch {
        if (active) setDesktop(undefined);
      } finally {
        reading = false;
      }
    };
    void refresh();
    const timer = window.setInterval(() => void refresh(), 1000);
    return () => { active = false; window.clearInterval(timer); };
  }, []);

  const snapshot = mergeNetworkSnapshots(browser.since, desktop && desktop.since >= resetAt.current ? [browser, desktop] : [browser]);
  const period = Math.max(now - snapshot.since, 0);
  const selected = snapshot.endpoints.find((endpoint) => endpointName(endpoint) === opened);
  const reset = () => {
    const at = Date.now();
    resetAt.current = at;
    networkMeter.reset(at);
    setBrowser(networkMeter.snapshot());
    setDesktop(undefined);
    setNow(at);
    setOpened(undefined);
    void window.impoDesktop?.networkReset?.(at).catch(() => {});
  };

  return (
    <VStack as="section" aria-label={t("networkDebug.network")} gap={3} data-testid="debug-network">
      <HStack hAlign="between" vAlign="center" gap={2}>
        <h3>{t("networkDebug.network")}</h3>
        <Button label={t("networkDebug.reset")} size="sm" variant="secondary" onClick={reset} />
      </HStack>
      <dl className="debug-network-totals">
        <div><dt>{t("networkDebug.sinceReset")}</dt><dd>{elapsed(period)}</dd></div>
        <div><dt>{t("networkDebug.requests")}</dt><dd>{interfaceNumber(snapshot.requests)}</dd></div>
        <div><dt>{t("networkDebug.perMinute")}</dt><dd>{interfaceNumber(period > 0 ? snapshot.requests * 60_000 / period : 0, { maximumFractionDigits: 1 })}</dd></div>
        <div><dt>{t("networkDebug.received")}</dt><dd>{bytes(snapshot.received)}</dd></div>
        <div><dt>{t("networkDebug.sent")}</dt><dd>{bytes(snapshot.sent)}</dd></div>
        <div><dt>{t("networkDebug.cancelled")}</dt><dd>{interfaceNumber(snapshot.cancelled)}</dd></div>
      </dl>
      <div className="table-scroll">
        <Table density="compact" aria-label={t("networkDebug.endpoints")}>
          <TableHeader>
            <TableRow>
              <TableHeaderCell>{t("networkDebug.endpoint")}</TableHeaderCell>
              <TableHeaderCell>{t("networkDebug.requests")}</TableHeaderCell>
              <TableHeaderCell>{t("networkDebug.received")}</TableHeaderCell>
            </TableRow>
          </TableHeader>
          <TableBody>
            {snapshot.endpoints.map((endpoint) => {
              const name = endpointName(endpoint);
              return <TableRow key={name}>
                <TableCell>
                  <Button label={name} size="sm" variant="ghost" onClick={() => setOpened(name)} />
                </TableCell>
                <TableCell>{interfaceNumber(endpoint.count)}</TableCell>
                <TableCell>{bytes(endpoint.received)}</TableCell>
              </TableRow>;
            })}
          </TableBody>
        </Table>
      </div>
      {selected && (
        <Dialog isOpen onOpenChange={(open) => { if (!open) setOpened(undefined); }}>
          <DialogHeader title={endpointName(selected)} onOpenChange={(open) => { if (!open) setOpened(undefined); }} />
          <DialogBody>
            <div className="table-scroll">
              <Table density="compact" aria-label={t("networkDebug.recentCalls")}>
                <TableHeader>
                  <TableRow>
                    <TableHeaderCell>{t("networkDebug.time")}</TableHeaderCell>
                    <TableHeaderCell>{t("networkDebug.status")}</TableHeaderCell>
                    <TableHeaderCell>{t("networkDebug.received")}</TableHeaderCell>
                    <TableHeaderCell>{t("networkDebug.sent")}</TableHeaderCell>
                    <TableHeaderCell>{t("networkDebug.duration")}</TableHeaderCell>
                  </TableRow>
                </TableHeader>
                <TableBody>
                  {selected.calls.map((call, index) => (
                    <TableRow key={`${call.at}:${index}`}>
                      <TableCell>{interfaceTime(new Date(call.at), { hour: "numeric", minute: "2-digit", second: "2-digit" })}</TableCell>
                      <TableCell>{call.cancelled
                        ? [call.status, t("networkDebug.cancelled")].filter(Boolean).join(" · ")
                        : call.status ?? t(call.duration === undefined ? "networkDebug.inProgress" : "networkDebug.failed")}</TableCell>
                      <TableCell>{bytes(call.received)}</TableCell>
                      <TableCell>{bytes(call.sent)}</TableCell>
                      <TableCell>{duration(call.duration ?? now - call.at)}</TableCell>
                    </TableRow>
                  ))}
                </TableBody>
              </Table>
            </div>
          </DialogBody>
        </Dialog>
      )}
    </VStack>
  );
}
