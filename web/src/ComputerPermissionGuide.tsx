import { useEffect, useId, useRef, useState } from "react";
import { Check } from "lucide-react";
import { Token } from "@astryxdesign/core/Token";
import type { DesktopBridge, DesktopState } from "../../contracts/desktop";
import { Button, ErrorNotice, HStack, VStack } from "./ui";

export function permissionAllowed(value?: string) {
  return value === "authorized" || value === "granted" || value === "available";
}
export function permissionLabel(value?: string) {
  if (permissionAllowed(value)) return "Allowed";
  if (value === "denied") return "Not allowed";
  if (value === "restricted") return "Restricted by macOS";
  if (value === "unavailable") return "Unavailable";
  return "Not checked";
}
type Step = "screen" | "accessibility";
const steps = [
  { id: "screen", title: "Screen Recording", purpose: "Let your agent see what is on your screen." },
  { id: "accessibility", title: "Accessibility", purpose: "Let your agent use the keyboard and mouse when you allow it." },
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
      <text className="permission-demo-subtitle" x="148" y="55">Privacy &amp; Security</text>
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
    <small>Example only. The status above comes from your Mac.</small>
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
  const helperLabels = { "not-started": "Not started", starting: "Starting…", ready: "Running", error: "Needs attention" } as const;
  if (ready && !reviewing) return <VStack gap={2} className="computer-permission-guide" aria-label="Computer access permission guide">
    <HStack gap={3} wrap="wrap" vAlign="center" hAlign="between">
      <Token label="Permissions ready" icon={<Check />} color="green" />
      <Button label="Review permissions" variant="ghost" onClick={() => setReviewing(true)} />
    </HStack>
    <p className="muted" role="status">Screen Recording and Accessibility are allowed. Your computer access choices stay unchanged.</p>
  </VStack>;
  return <VStack as="section" ref={guide} gap={4} className="computer-permission-guide" aria-label="Computer access permission guide">
    <HStack gap={3} wrap="wrap" vAlign="center" hAlign="between">
      <h3>Allow computer access</h3>
      <Token label={ready ? "Permissions ready" : `${Number(granted.screen) + Number(granted.accessibility)} of 2 allowed`} color={ready ? "green" : "default"} />
    </HStack>
    <p className="muted">{helper.name} is included with Impo. Allow this bundled component in System Settings.</p>
    <HStack gap={2} wrap="wrap" aria-label="Permission steps">
      {steps.map((item, index) => <Button key={item.id} label={`${index + 1}. ${item.title}`} variant={selected === item.id ? "secondary" : "ghost"}
        aria-pressed={selected === item.id} icon={granted[item.id] ? <Check /> : undefined}
        onClick={() => setSelected(item.id)} />)}
    </HStack>
    <VStack gap={3}>
      <HStack gap={3} vAlign="center" wrap="wrap"><h4>{step.title}</h4><Token label={permissionLabel(value)} color={granted[selected] ? "green" : "default"} /></HStack>
      <p className="muted">{step.purpose}</p>
      <PermissionIllustration title={step.title} replay={replay} />
      <HStack gap={3} wrap="wrap">
        <Button label={`Open ${step.title} Settings`} variant="primary" isDisabled={busy || helperBusy || value === "restricted"}
          isLoading={busy && pending === `${selected}-permission`}
          onClick={() => void onAction(`${selected}-permission`, () => bridge.permission(selected))} />
        <Button label="Replay guide" variant="ghost" onClick={() => setReplay(value => value + 1)} />
      </HStack>
      {value === "restricted" ? <p className="muted">Your Mac or device administrator restricts this access. Contact your administrator to change it.</p>
        : <p className="muted">Find {helper.name} and turn it on. If it is missing, drag the app below into the list. You can also use the + button to add it from Finder.</p>}
      <HStack gap={3} wrap="wrap" vAlign="center">
        {bridge.startComputerUseDrag && <Button label={`Drag ${helper.name}`} className="computer-guide-drag-source" draggable={!busy}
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
        {bridge.revealComputerUse && <Button label="Show in Finder" variant="ghost" isDisabled={busy} isLoading={busy && pending === "reveal"}
          onClick={() => { setDragError(undefined); void onAction("reveal", () => bridge.revealComputerUse!()); }} />}
      </HStack>
      {!!dragError && <VStack gap={2}><ErrorNotice error={dragError} /><p className="muted">Choose Show in Finder, then use the + button in System Settings to add the app.</p></VStack>}
    </VStack>
    <HStack gap={3} wrap="wrap" vAlign="center" hAlign="between">
      <HStack gap={2} wrap="wrap" vAlign="center"><small>Computer Use</small><Token label={helperLabels[helper.status]} color={helper.status === "error" ? "orange" : "default"} /></HStack>
      {bridge.refreshPermissions && <Button label="Retry Computer Use" isDisabled={busy || helperBusy} isLoading={(busy && pending === "permissions") || helperBusy}
        onClick={() => void onAction("permissions", () => bridge.refreshPermissions!(), true)} />}
    </HStack>
    <small role="status">{ready ? "Permissions are allowed. Your computer access choices stay unchanged." : "After opening Settings here, return to Impo to check your changes automatically. You can also choose Retry Computer Use."}</small>
    {helper.status === "error" && <ErrorNotice error={helper.error || "Computer Use could not start. Choose Retry Computer Use to try again."} />}
  </VStack>;
}
