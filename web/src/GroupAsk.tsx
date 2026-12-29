import { GroupRulesList } from "./GroupRulesList";
import { createContext, type ReactNode, useCallback, useContext, useEffect, useLayoutEffect, useRef, useState } from "react";
import { Check } from "lucide-react";
import { isGroupAskOn, groupAskAfterSend, GROUP_ASK_IDLE_MS, groupAgentIntroSeenAfter, showsGroupAgentIntro } from "./group-ask";
import { t } from "./i18n/runtime";
import { Button, HStack, VStack } from "./ui";
import { ImpoMark } from "./ImpoMark";

const hintKey = "impo:group-ask-hint";
const introKey = "impo:group-agent-intro-seen";
const launchFlags = import.meta.env.DEV && typeof window !== "undefined" ? new URLSearchParams(window.location.search) : null;
let resetIntro = launchFlags?.has("group-agent-intro-reset") ?? false;
const idleMs = launchFlags?.has("ask-impo-short-idle") ? 10_000 : GROUP_ASK_IDLE_MS;
const seenOnDevice = new Set<string>();

function readSeen(key: string): boolean {
  try {
    if (key === introKey && resetIntro) {
      resetIntro = false;
      localStorage.removeItem(key);
    }
    return seenOnDevice.has(key) || localStorage.getItem(key) === "1";
  } catch {
    return seenOnDevice.has(key);
  }
}

function keepSeen(key: string) {
  seenOnDevice.add(key);
  try { localStorage.setItem(key, "1"); } catch {}
}

type GroupAsk = {
  on: boolean;
  hint: boolean;
  intro: boolean;
  set(on: boolean): void;
  targetsAgent(): boolean;
  sent(): void;
  dismissIntro(): void;
};

const GroupAskContext = createContext<GroupAsk>({
  on: false,
  hint: false,
  intro: false,
  set() {},
  targetsAgent: () => false,
  sent() {},
  dismissIntro() {},
});

export function useGroupAsk() {
  return useContext(GroupAskContext);
}

export function GroupAskProvider({ enabled, startsOn = false, inGroupChat, locked, children }: {
  enabled: boolean;
  startsOn?: boolean;
  inGroupChat: boolean;
  locked: boolean;
  children: ReactNode;
}) {
  const [deadline, setDeadline] = useState<number | null>(null);
  const [hint, setHint] = useState(false);
  const [introSeen, setIntroSeen] = useState(() => readSeen(introKey));
  const introShownThisVisit = useRef(false);
  const intro = showsGroupAgentIntro(inGroupChat, locked, introSeen);

  useLayoutEffect(() => {
    if (intro) introShownThisVisit.current = true;
    if (enabled) return;
    introShownThisVisit.current = false;
    setDeadline(null);
    setHint(false);
  }, [enabled, intro]);
  useLayoutEffect(() => {
    if (enabled && startsOn) setDeadline(Date.now() + idleMs);
  }, [enabled, startsOn]);

  const targetsAgent = useCallback(() => enabled && isGroupAskOn(deadline, Date.now()), [enabled, deadline]);
  const on = targetsAgent();

  useEffect(() => {
    if (deadline === null) return;
    const expire = () => {
      if (!isGroupAskOn(deadline, Date.now())) {
        setDeadline((current) => current === deadline ? null : current);
        setHint(false);
      }
    };
    const timer = window.setTimeout(expire, Math.max(0, deadline - Date.now()));
    document.addEventListener("visibilitychange", expire);
    return () => {
      window.clearTimeout(timer);
      document.removeEventListener("visibilitychange", expire);
    };
  }, [deadline]);

  useEffect(() => {
    if (!hint) return;
    const timer = window.setTimeout(() => setHint(false), 8000);
    return () => window.clearTimeout(timer);
  }, [hint]);

  const markIntroSeen = useCallback((action: "dismiss" | "switch-on") => {
    const seen = groupAgentIntroSeenAfter(introSeen, action);
    if (seen && !introSeen) {
      keepSeen(introKey);
      setIntroSeen(seen);
    }
  }, [introSeen]);
  const set = useCallback((next: boolean) => {
    if (!enabled || next === targetsAgent()) return;
    setDeadline(next ? Date.now() + idleMs : null);
    if (next) {
      markIntroSeen("switch-on");
      if (!intro && !introShownThisVisit.current && !readSeen(hintKey)) {
        keepSeen(hintKey);
        setHint(true);
      }
    } else setHint(false);
  }, [enabled, intro, markIntroSeen, targetsAgent]);
  const sent = useCallback(() => setDeadline((current) => groupAskAfterSend(current, Date.now(), idleMs)), []);

  return (
    <GroupAskContext.Provider value={{
      on, hint: hint && on, intro, set, targetsAgent, sent, dismissIntro: () => markIntroSeen("dismiss"),
    }}>
      {children}
    </GroupAskContext.Provider>
  );
}

export function GroupAgentIntro({ dismiss }: { dismiss: () => void }) {
  return (
    <VStack className="group-agent-intro" as="aside" aria-label={t("groupAsk.introTitle")} gap={2}>
      <strong>{t("groupAsk.introTitle")}</strong>
      <GroupRulesList kind="ask" />
      <HStack hAlign="end">
        <Button label={t("groupAsk.introDone")} onClick={dismiss} size="sm" />
      </HStack>
    </VStack>
  );
}

export function SummonMark({ state }: { state: "off" | "on" | "personal" }) {
  const Badge = state === "on" ? Check : undefined;
  return (
    <span className="summon-mark" data-state={state} aria-hidden="true">
      <ImpoMark />
      {Badge && <span className="summon-mark-badge"><Badge size={9} strokeWidth={3} /></span>}
    </span>
  );
}
