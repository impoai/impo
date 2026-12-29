import { t } from "./i18n/runtime";
import { useEffect, useId, useRef, useState } from "react";
import { Check } from "lucide-react";
import { Token } from "@astryxdesign/core/Token";
import type { DesktopBridge, DesktopState } from "../../contracts/desktop";
import { Button, ErrorNotice, HStack, VStack } from "./ui";

export function permissionAllowed(value?: string) {
  return value === "authorized" || value === "granted" || value === "available";
}
export function permissionLabel(value?: string) {
  if (permissionAllowed(value)) return t("settings.allowed");
  if (value === "denied") return t("settings.notAllowed");
  if (value === "restricted") return t("computerPermissionGuide.restrictedByMacos");
  if (value === "unavailable") return t("settings.unavailable");
  return t("computerPermissionGuide.notChecked");
}
type Step = "screen" | "accessibility";
const steps = [
  { id: "screen", get title() { return t("desktop.operator.screenRecording"); }, get purpose() { return t("computerPermissionGuide.letYourAgentSeeWhat"); } },
  { id: "accessibility", get title() { return t("desktop.operator.accessibility"); }, get purpose() { return t("computerPermissionGuide.letYourAgentUseKeyboard"); } },
] as const;

/** A demonstration is separate from real, native permission state. */
function PermissionIllustration({ title, replay }: { title: string; replay: number }) {
  const iconClip = useId();
  return <VStack as="figure" gap={2} className="computer-permission-figure" key={`${title}-${replay}`}>
    <svg className="computer-permission-demo" viewBox="0 0 440 180" aria-hidden="true" focusable="false">
      <defs>
        <clipPath id={`${iconClip}-destination`}><rect x="154" y="105" width="24" height="24" rx="5.3688" /></clipPath>
        <clipPath id={`${iconClip}-drag`}><rect x="30" y="91" width="38" height="38" rx="8.5006" /></clipPath>
      </defs>
      <rect className="permission-demo-window" x="132" y="12" width="296" height="156" rx="12" />
      <circle className="permission-demo-dot" cx="148" cy="28" r="3" /><circle className="permission-demo-dot" cx="160" cy="28" r="3" /><circle className="permission-demo-dot" cx="172" cy="28" r="3" />
      <text className="permission-demo-subtitle" x="148" y="55">{t("computerPermissionGuide.privacySecurity")}</text>
      <text className="permission-demo-title" x="148" y="77">{title}</text>
      <rect className="permission-demo-row" x="146" y="93" width="268" height="48" rx="8" />
      <g className="permission-demo-destination">
        <image href="/app/assets/avatar-impo.png" x="154" y="105" width="24" height="24" clipPath={`url(#${iconClip}-destination)`} />
        <text className="permission-demo-label" x="186" y="122">Impo Computer Use</text>
      </g>
      <rect className="permission-demo-toggle" x="366" y="108" width="34" height="20" rx="10" />
      <rect className="permission-demo-toggle-on" x="366" y="108" width="34" height="20" rx="10" />
      <circle className="permission-demo-thumb" cx="376" cy="118" r="7" />
      <path className="permission-demo-path" d="M78 113 C100 113 109 117 125 117" />
      <g className="permission-demo-drag">
        <rect className="permission-demo-app" x="20" y="80" width="58" height="66" rx="14" />
        <image href="/app/assets/avatar-impo.png" x="30" y="91" width="38" height="38" clipPath={`url(#${iconClip}-drag)`} />
        <path className="permission-demo-pointer" d="M65 125v23l6-6 6 10 5-3-6-10 9-1z" />
      </g>
    </svg>
    <small>{t("computerPermissionGuide.exampleOnlyStatusAboveComes")}</small>
  </VStack>;
}

export function ComputerPermissionGuide({ bridge, helper, screen, accessibility, busy, pending, onAction }: {
  bridge: DesktopBridge;
  helper: NonNullable<DesktopState["helper"]>;
  screen?: string;
  accessibility?: string;
  busy: boolean;
  pending?: string;
  onAction: (name: string, run: () => Promise<unknown>, returnsState?: boolean) => Promise<void>;
}) {
  const [selected, setSelected] = useState<Step>(() => permissionAllowed(screen) && !permissionAllowed(accessibility) ? "accessibility" : "screen");
  const previous = useRef({ screen: permissionAllowed(screen), accessibility: permissionAllowed(accessibility) });
  const [replay, setReplay] = useState(0);
  const [reviewing, setReviewing] = useState(false);
  const [dragError, setDragError] = useState<unknown>();
  const dragged = useRef(false);
  useEffect(() => bridge.onComputerUseDragError?.(message => setDragError(new Error(message))), [bridge]);
  const guide = useRef<HTMLElement>(null);
  const granted = { screen: permissionAllowed(screen), accessibility: permissionAllowed(accessibility) };
  const ready = granted.screen && granted.accessibility;
  useEffect(() => { if (!ready) setReviewing(false); }, [ready]);
  useEffect(() => {
    const target = guide.current;
    if (!target) return;
    const observer = new IntersectionObserver(entries => {
      if (entries.some(entry => entry.isIntersecting)) setReplay(value => value + 1);
    }, { threshold: 0.2 });
    observer.observe(target);
    return () => observer.disconnect();
  }, [ready, reviewing]);
  useEffect(() => {
    // A manual selection stays put during polling; only a newly granted current step advances.
    const next: Step = selected === "screen" ? "accessibility" : "screen";
    if (!previous.current[selected] && granted[selected] && !granted[next]) setSelected(next);
    previous.current = granted;
  }, [screen, accessibility, selected]);
  const step = steps.find(step => step.id === selected)!;
  const value = selected === "screen" ? screen : accessibility;
  const helperBusy = helper.status === "starting";
  const helperLabels = { "not-started": t("computerPermissionGuide.notStarted"), starting: t("desktop.rewind.starting"), ready: t("computerPermissionGuide.running"), error: t("computerPermissionGuide.needsAttention") } as const;
  if (ready && !reviewing) return <VStack gap={2} className="computer-permission-guide" aria-label={t("computerPermissionGuide.computerAccessPermissionGuide")}>
    <HStack gap={3} wrap="wrap" vAlign="center" hAlign="between">
      <Token label={t("computerPermissionGuide.permissionsReady")} icon={<Check />} color="green" />
      <Button label={t("computerPermissionGuide.reviewPermissions")} variant="ghost" onClick={() => setReviewing(true)} />
    </HStack>
    <p className="muted" role="status">{t("computerPermissionGuide.screenRecordingAccessibilityAreAllowed")}</p>
  </VStack>;
  return <VStack as="section" ref={guide} gap={4} className="computer-permission-guide" aria-label={t("computerPermissionGuide.computerAccessPermissionGuide")}>
    <HStack gap={3} wrap="wrap" vAlign="center" hAlign="between">
      <h3>{t("computerPermissionGuide.allowComputerAccess")}</h3>
      <Token label={ready ? t("computerPermissionGuide.permissionsReady") : t("computerPermissionGuide.value2Allowed", { value: Number(granted.screen) + Number(granted.accessibility) })} color={ready ? "green" : "default"} />
    </HStack>
    <p className="muted">{helper.name} {t("computerPermissionGuide.includedWithImpoAllowThis")}</p>
    <HStack gap={2} wrap="wrap" aria-label={t("computerPermissionGuide.permissionSteps")}>
      {steps.map((item, index) => <Button key={item.id} label={t("computerPermissionGuide.valueTitle", { value: index + 1, title: item.title })} variant={selected === item.id ? "secondary" : "ghost"}
        aria-pressed={selected === item.id} icon={granted[item.id] ? <Check /> : undefined}
        onClick={() => setSelected(item.id)} />)}
    </HStack>
    <VStack gap={3}>
      <HStack gap={3} vAlign="center" wrap="wrap"><h4>{step.title}</h4><Token label={permissionLabel(value)} color={granted[selected] ? "green" : "default"} /></HStack>
      <p className="muted">{step.purpose}</p>
      <PermissionIllustration title={step.title} replay={replay} />
      <HStack gap={3} wrap="wrap">
        <Button label={t("computerPermissionGuide.openTitleSettings", { title: step.title })} variant="primary" isDisabled={busy || helperBusy || value === "restricted"}
          isLoading={busy && pending === `${selected}-permission`}
          onClick={() => void onAction(`${selected}-permission`, () => bridge.permission(selected))} />
        <Button label={t("computerPermissionGuide.replayGuide")} variant="ghost" onClick={() => setReplay(value => value + 1)} />
      </HStack>
      {value === "restricted" ? <p className="muted">{t("computerPermissionGuide.yourMacOrDeviceAdministrator")}</p>
        : <p className="muted">{t("computerPermissionGuide.find")} {helper.name} {t("computerPermissionGuide.turnIfMissingDragApp")}</p>}
      <HStack gap={3} wrap="wrap" vAlign="center">
        {bridge.startComputerUseDrag && <Button label={t("computerPermissionGuide.dragName", { name: helper.name })} className="computer-guide-drag-source" draggable={!busy}
          isDisabled={busy} icon={<img src="/app/assets/avatar-impo.png" alt="" draggable={false} style={{ width: 24, height: 24, borderRadius: "22.37%" }} />} onPointerDown={() => { dragged.current = false; }} onDragStart={event => {
            event.preventDefault();
            if (busy) return;
            dragged.current = true;
            setDragError(undefined);
            try { bridge.startComputerUseDrag!(); } catch (error) { setDragError(error); }
          }} onClick={event => {
            // A cancelled native drag may still end in a browser click. Keep its error visible.
            if (dragged.current && event.detail !== 0) return;
            setDragError(undefined);
            if (bridge.revealComputerUse) void onAction("reveal", () => bridge.revealComputerUse!());
          }} />}
        {bridge.revealComputerUse && <Button label={t("computerPermissionGuide.showFinder")} variant="ghost" isDisabled={busy} isLoading={busy && pending === "reveal"}
          onClick={() => { setDragError(undefined); void onAction("reveal", () => bridge.revealComputerUse!()); }} />}
      </HStack>
      {!!dragError && <VStack gap={2}><ErrorNotice error={dragError} /><p className="muted">{t("computerPermissionGuide.chooseShowFinderThenUse")}</p></VStack>}
    </VStack>
    <HStack gap={3} wrap="wrap" vAlign="center" hAlign="between">
      <HStack gap={2} wrap="wrap" vAlign="center"><small>{t("computerPermissionGuide.computerUse")}</small><Token label={helperLabels[helper.status]} color={helper.status === "error" ? "orange" : "default"} /></HStack>
      {bridge.refreshPermissions && <Button label={t("computerPermissionGuide.retryComputerUse")} isDisabled={busy || helperBusy} isLoading={(busy && pending === "permissions") || helperBusy}
        onClick={() => void onAction("permissions", () => bridge.refreshPermissions!(), true)} />}
    </HStack>
    <small role="status">{ready ? t("computerPermissionGuide.permissionsAreAllowedYourComputer") : t("computerPermissionGuide.afterOpeningSettingsHereReturn")}</small>
    {helper.status === "error" && <ErrorNotice error={helper.error || t("computerPermissionGuide.computerUseCouldNotStart")} />}
  </VStack>;
}
