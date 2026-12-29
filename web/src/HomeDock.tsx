import { useCallback, useEffect, useRef, useState, useSyncExternalStore } from "react";
import { useNavigate } from "react-router";
import { Keyboard, Settings as SettingsIcon } from "lucide-react";
import { chatDraftKey, editChatDraft, readChatDraft, writeChatDraft } from "./chat-draft";
import { chatOutgoingCommands } from "./api/chat-delivery";
import { outgoingStorage } from "./api/outbox";
import { clientContext } from "./api/client";
import { cancelAutoReadRetries, unlockAudio } from "./read-aloud";
import { holdCenter, saveInputMode } from "./composer-hold";
import { ImpoHomeAvatar } from "./SpacesPage";
import { MessageComposer } from "./MessageComposer";
import { SpaceMarkView, useSwitchSpace, type SpaceChoice } from "./FamilyContext";
import { SummonMark } from "./GroupAsk";
import { VoiceHoldScreen } from "./VoiceHoldScreen";
import { VoiceInputNotice, useVoiceInput } from "./VoiceInput";
import { spaceRowLabel } from "./SpaceRowLines";
import { t } from "./i18n/runtime";
import { useAccountRequests, useSession } from "./session";
import { useDesktop } from "./Desktop";
import { useDesktopRewind } from "./DesktopRewind";
import { useHoldToTalk } from "./HoldToTalk";
import { Button, HStack, VStack } from "./ui";

export interface HomeAsk { scope: string; text?: string; type?: boolean }

const subscribeOnline = (changed: () => void) => {
  window.addEventListener("online", changed);
  window.addEventListener("offline", changed);
  return () => {
    window.removeEventListener("online", changed);
    window.removeEventListener("offline", changed);
  };
};

export function HomeDock({ personal, setUp, settings }: { personal?: SpaceChoice; setUp?: () => void; settings: () => void }) {
  const navigate = useNavigate();
  const switchSpace = useSwitchSpace();
  const { api } = useAccountRequests();
  const open = useCallback((ask?: Omit<HomeAsk, "scope">) => {
    switchSpace(undefined, () => navigate("/", { replace: true, ...(ask ? { state: { homeAsk: { scope: api.scope, ...ask } } } : {}) }));
  }, [switchSpace, navigate, api.scope]);
  const words = personal?.mark?.kind === "count" ? personal.message?.text?.trim() : undefined;
  return (
    <VStack className="home-dock" gap={2} data-testid="groups.dock">
      {!setUp && words && (
        <button type="button" className="home-dock-bubble" onClick={() => open()} data-testid="home.ask.message">
          <span>{words}</span>
        </button>
      )}
      <HStack className="home-dock-row" gap={2} vAlign="center">
        <button type="button" className="home-dock-impo" aria-label={personal ? spaceRowLabel(personal, true) : t("app.name")}
          onClick={() => setUp ? setUp() : open()} data-testid="groups.dock.impo">
          <ImpoHomeAvatar />
          {!setUp && <SpaceMarkView mark={personal?.mark} />}
        </button>
        {setUp ? <span className="grow" /> : <HomeAskBar draft={personal?.draft} open={open} />}
        <Button className="home-dock-settings" label={t("app.settings")} icon={<SettingsIcon />} isIconOnly variant="ghost"
          onClick={settings} data-testid="groups.me" />
      </HStack>
    </VStack>
  );
}

function HomeAskBar({ draft, open }: { draft?: string; open: (ask?: Omit<HomeAsk, "scope">) => void }) {
  const { restoring } = useSession();
  const { api } = useAccountRequests();
  const online = useSyncExternalStore(subscribeOnline, () => navigator.onLine, () => true);
  const desktop = useDesktop();
  const { state: rewind } = useDesktopRewind();
  const rewindMicrophone = !!window.impoDesktop && rewind?.status !== "idle" && rewind?.sources?.microphone === "on";
  const [notice, setNotice] = useState<string>();
  const [heard, setHeard] = useState<string>();
  const place = useCallback((text: string) => open({ text }), [open]);
  const voice = useVoiceInput(api, `${api.scope}:main`, { onInsert: place, onNotice: setNotice });
  const { holdOpen } = voice;
  const field = useRef<HTMLTextAreaElement>(null);
  const area = useRef<HTMLDivElement>(null);
  const canHold = !rewindMicrophone && voice.state === "idle" && !holdOpen;
  const target = {
    voice: false,
    inserts: false,
    sendVoice() {},
    keepVoice() {},
    sendText: setHeard,
    place,
    leaveWords(text: string) {
      try {
        const storage = outgoingStorage(), key = chatDraftKey(api.scope, "main");
        const kept = readChatDraft(storage.getItem(key));
        storage.setItem(key, writeChatDraft(editChatDraft(kept, kept.text + (kept.text ? "\n" : "") + text), crypto.randomUUID()));
      } catch {}
    },
  };
  const hold = useHoldToTalk({
    mode: "voice",
    canHold,
    onBegin(start) {
      setNotice(undefined);
      if (!voice.start(target, start.x === undefined ? undefined : holdCenter(start.x, window.innerWidth))) hold.end();
    },
    onZone: (zone) => voice.hold.move(zone),
    onRelease(zone) {
      voice.hold.release(zone);
      unlockAudio();
    },
    onInterrupt: () => voice.hold.interrupt(),
  });
  useEffect(() => {
    if (voice.stage !== "holding") hold.end();
  }, [voice.stage]);
  useEffect(() => {
    if (rewindMicrophone) voice.hold.interrupt();
  }, [rewindMicrophone]);
  useEffect(() => {
    if (!heard || voice.state !== "idle" || holdOpen) return;
    setHeard(undefined);
    try {
      chatOutgoingCommands(api, undefined, "main").capture({
        path: "/conversation/messages",
        body: {
          clientMessageId: crypto.randomUUID(),
          steer: true,
          text: heard,
          clientContext: clientContext(),
          ...(desktop?.deviceId ? { deviceId: desktop.deviceId } : {}),
        },
        createdAt: new Date().toISOString(),
        preserveComposer: true,
        ...(restoring || !online ? { awaitingAuthorization: true } : {}),
      });
      cancelAutoReadRetries();
      open();
    } catch {
      place(heard);
    }
  });
  const shown = notice ?? (rewindMicrophone ? t("chat.rewindMicrophoneBusy") : undefined);
  const label = hold.holding ? t("chat.listening") : t("chat.holdAskName");
  const { touchArea } = hold;
  const holdArea = useCallback((element: HTMLDivElement | null) => {
    area.current = element;
    const release = touchArea(element);
    return () => {
      area.current = null;
      release?.();
    };
  }, [touchArea]);
  return (
    <div className="home-ask grow">
      {(shown || voice.error) && (
        <VStack className="home-ask-notice" gap={2}>
          {shown && <HStack className="notice" gap={2} vAlign="center">
            <p role="status">{shown}</p>
            {notice && <Button label={t("desktop.main.dismiss")} variant="ghost" size="sm" onClick={() => setNotice(undefined)} />}
          </HStack>}
          {voice.error && <VoiceInputNotice key={voice.error.kind} error={voice.error} onRetry={() => void voice.retry()}
            onPermissionRestored={voice.permissionRestored} disabled={!canHold} />}
        </VStack>
      )}
      <VoiceHoldScreen hold={voice.hold} from={area} />
      <div ref={holdArea} className="composer-hold-area" data-mode="voice" {...hold.area}>
        <MessageComposer
          className={`message-composer is-asking-agent is-hold-button${hold.holding ? " is-recording" : ""}`}
          handleRef={field}
          leadingActions={<span className="summon-mark-static" aria-hidden="true"><SummonMark state="personal" /></span>}
          input={
            <Button className="composer-hold" label={label} variant="composer-hold" width="100%"
              style={{ paddingInline: "var(--spacing-1)" }} isDisabled={!hold.holding && !canHold} {...hold.bar} data-testid="home.ask.voice">
              <span className="composer-ask-label">{label}</span>
            </Button>
          }
          sendButton={
            <span className="button-mark">
              <Button className="composer-mode-toggle" label={t("chat.switchKeyboard")} tooltip={t("chat.switchKeyboard")} isIconOnly
                icon={<Keyboard className="composer-icon" strokeWidth={1.5} />} variant="composer-voice" isDisabled={hold.holding || holdOpen}
                aria-description={draft ? `${t("groupRow.draft")} ${draft}` : undefined} data-testid="home.ask"
                onClick={() => {
                  try { saveInputMode(window.localStorage, "text"); } catch {}
                  open({ type: true });
                }} />
              {draft && <span className="home-ask-draft" aria-hidden="true" />}
            </span>
          }
        />
      </div>
    </div>
  );
}
