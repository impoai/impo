import { useCallback, useEffect, useMemo, useState } from "react";
import type { DeviceAction, DevicePage, DeviceRecording, DeviceTransfer } from "../../contracts/desktop";
import { useSession } from "./session";
import { t } from "./i18n/runtime";
import { bridgeError, useDesktopRewind } from "./DesktopRewind";
import { Button, Confirm, ErrorNotice, Eyebrow, HStack, Loading, TopBar, VStack, dateTime } from "./ui";
import { RewindLanguage } from "./RewindLanguage";
import { RewindPlayer } from "./rewind-player";
import { RewindPlayerDock } from "./RewindPlayer";
import { recordingDuration } from "./rewind-reading";
import { playbackOffset } from "./rewind-audio";

function speech(r: DeviceRecording) {
  switch (r.speech) {
    case "working": return t("localRewind.working", { done: r.completed, count: r.count });
    case "unsupported": return t("localRewind.unsupported");
    case "missing": return t("localRewind.missing");
    case "complete": return t("localRewind.done");
    case "silent": return t("echoNoteSession.noSpeechWasDetected");
    default: return t("localRewind.failed");
  }
}

function title(r: DeviceRecording) {
  const start = new Date(r.startedAt).toISOString();
  return [dateTime(start), recordingDuration(start, r.endedAt ? new Date(r.endedAt).toISOString() : null), r.locale].filter(Boolean).join(" · ");
}

function status(state: DeviceTransfer, audio: boolean) {
  switch (state) {
    case "complete": return t(audio ? "localRewind.synced" : "echoNoteSession.summaryReady");
    case "consent": return t("localRewind.consent");
    case "failed": return t("localRewind.syncFailed");
    case "removing": return t("localRewind.removing");
    case "waiting": return t("localRewind.waiting");
    default: return t(audio ? "rewind.localSyncing" : "echoNoteSession.preparingSummary");
  }
}

function issues(item: DeviceRecording) {
  if (item.deleting) return t("localRewind.removing");
  if (item.retryFailed) return t("localRewind.kept");
  if (item.issue) return t(`localRewind.${item.issue}` as const);
  return speech(item);
}

export function LocalHistory({ open }: { open: (id: string) => void }) {
  const { account, api } = useSession();
  const { state } = useDesktopRewind();
  const bridge = window.impoDesktop;
  const [list, setList] = useState<DeviceRecording[]>();
  const [error, setError] = useState<unknown>();
  const [limit, setLimit] = useState(20);
  const [revision, refresh] = useState(0);
  const available = state?.available && state.device && !api.owner;
  useEffect(() => {
    if (!available || !bridge?.rewindHistory) return;
    let current = true;
    let timer: ReturnType<typeof setTimeout>;
    const load = async () => {
      try {
        const value = await bridge.rewindHistory!({ account });
        if (current) { setList(value); setError(undefined); }
      } catch (failure) { if (current) setError(bridgeError(failure)); }
      if (current) timer = setTimeout(load, 3000);
    };
    void load();
    return () => { current = false; clearTimeout(timer); };
  }, [account, available, bridge, state?.sessionId, revision]);
  if (!available) return null;
  return (
    <VStack gap={3}>
      <Eyebrow>{t("localRewind.library")}</Eyebrow>
      {!!error && <ErrorNotice error={error} retry={() => refresh(n => n + 1)} />}
      {!list && !error && <Loading />}
      {list?.length === 0 && <p className="muted">{t("localRewind.none")}</p>}
      {list?.slice(0, limit).map(item => (
        <VStack key={item.id} gap={1}>
          <Button label={title(item)} variant="ghost" isDisabled={item.deleting} onClick={() => open(item.id)} />
          <small className="muted">{issues(item)}</small>
          {item.deleting && <Button label={t("app.retry")} variant="secondary" onClick={() => {
            void bridge?.rewindChange?.({ account, id: item.id, action: "resume" }).catch(e => setError(bridgeError(e)));
          }} />}
        </VStack>
      ))}
      {list && list.length > limit && <Button label={t("localRewind.more")} variant="secondary" onClick={() => setLimit(n => n + 20)} />}
    </VStack>
  );
}

function useLocalPlayer(account: string, id: string, available: boolean) {
  const player = useMemo(() => {
    const bridge = window.impoDesktop;
    if (!bridge?.rewindPlay || !bridge.rewindTimeline || !available) return;
    return new RewindPlayer({
      async rewindAudio() {
        const parts = await bridge.rewindTimeline!({ account, id });
        return {
          sessionId: id, expiresAt: new Date(Date.now() + 86_400_000).toISOString(),
          segments: parts.map(({ startedAt, endedAt }, index) => ({
            id: String(index), recordingId: id, startedAt, endedAt, mimeType: "audio/mp4", url: String(index),
          })),
        };
      },
      async media(key, signal) {
        signal.throwIfAborted();
        const bytes = await bridge.rewindPlay!({ account, id, index: Number(key) });
        signal.throwIfAborted();
        return new Blob([new Uint8Array(bytes)], { type: "audio/mp4" });
      },
    }, id);
  }, [account, id, available]);
  useEffect(() => {
    player?.attach();
    return () => player?.detach();
  }, [player]);
  return player;
}

export function LocalReader({ id, back }: { id: string; back: () => void }) {
  const { account, api } = useSession();
  const { state } = useDesktopRewind();
  const [offset, setOffset] = useState(0);
  const [page, setPage] = useState<DevicePage>();
  const [error, setError] = useState<unknown>();
  const [locale, setLocale] = useState<string>();
  const [busy, setBusy] = useState(false);
  const [revision, refresh] = useState(0);
  const enabled = !!state?.device && !api.owner;
  const item = enabled ? page?.item : undefined;
  const player = useLocalPlayer(account, id, !!item?.count);
  const reload = useCallback(() => refresh(n => n + 1), []);
  useEffect(() => {
    if (!enabled) return;
    let current = true;
    let timer: ReturnType<typeof setTimeout>;
    const load = async () => {
      try {
        const value = await window.impoDesktop!.rewindRead!({ account, id, offset });
        if (!current) return;
        setPage(value);
        setError(undefined);
        const { speech, audio, summary } = value.item;
        if (speech === "working" || [audio, summary].some(s => s && ["pending", "waiting", "removing"].includes(s)))
          timer = setTimeout(load, 1800);
      } catch (e) {
        if (current) { setPage(undefined); setError(bridgeError(e)); }
      }
    };
    void load();
    return () => { current = false; clearTimeout(timer); };
  }, [account, id, offset, enabled, revision]);
  const change = async (action: DeviceAction) => {
    setBusy(true);
    try {
      await window.impoDesktop!.rewindChange!({ account, id, action, locale: locale ?? item?.locale });
      if (action === "delete") { player?.detach(); back(); }
      else reload();
    } catch (e) { throw bridgeError(e); }
    finally { setBusy(false); }
  };
  const control = (audio: boolean) => {
    if (!item || !item.count || item.issue === "recovery") return null;
    const job = audio ? item.audio : item.summary;
    if (!audio && !job && (item.speech !== "complete" || page?.unreadableText)) return null;
    const label = t(audio ? "localRewind.sync" : "localRewind.summarize");
    const cancel = t(audio ? "localRewind.revoke" : "localRewind.withdraw");
    return (
      <VStack gap={2}>
        {!job ? <Confirm triggerVariant="secondary" label={label} title={label} isDisabled={busy}
          description={t(audio ? "localRewind.audioConsent" : "localRewind.textConsent")}
          action={() => change(audio ? "audio" : "summary")} /> : (
          <>
            <p role="status">{label} · {status(job, audio)}</p>
            {job !== "removing" && <Confirm title={cancel} label={cancel} isDisabled={busy}
              description={t(audio ? "localRewind.removeCloud" : "localRewind.removeSummary")}
              action={() => change(audio ? "cancelAudio" : "cancelSummary")} />}
          </>
        )}
      </VStack>
    );
  };
  return (
    <>
      <TopBar title={t("localRewind.library")} onBack={back} trailing={<></>} />
      <VStack className="page rewind-reader" gap={5}>
        {!!error && <ErrorNotice error={error} retry={reload} />}
        {!!error && enabled && !item && <Confirm label={t("ui.delete")} title={t("rewind.localDeleteTitle")}
          description={t("localRewind.delete")} isDisabled={busy} action={() => change("delete")} />}
        {!item && !error && <Loading />}
        {page && item && <>
          <h2 className="page-title">{title(item)}</h2>
          {item.issue && <p role="alert" className="status attention">{t(`localRewind.${item.issue}` as const)}</p>}
          {item.retryFailed && <p role="alert" className="status attention">{t("localRewind.kept")}</p>}
          {item.count > 0 && <p role="status">{page.unreadableText ? t("localRewind.unreadable") : speech(item)}</p>}
          {item.speech !== "working" && !item.summary && (!!item.count || item.issue === "recovery") &&
            <VStack gap={2}>
              <RewindLanguage account={account} locale={locale ?? item.locale} choose={setLocale} disabled={busy} />
              <Button label={t("localRewind.retry")} isDisabled={busy} variant="secondary"
                onClick={() => void change("retry").catch(setError)} />
            </VStack>}
          {control(false)}
          {control(true)}
          {[item.summary, item.audio].some(s => s === "waiting" || s === "removing") &&
            <Button label={t("app.retry")} variant="secondary" isDisabled={busy} onClick={() => void change("resume").catch(setError)} />}
          {page.summaries.map((summary, index) => <p key={index} style={{ whiteSpace: "pre-wrap" }}>{summary}</p>)}
          <Confirm label={t("ui.delete")} title={t("rewind.localDeleteTitle")} description={t("localRewind.delete")}
            isDisabled={busy} action={() => change("delete")} />
          {item.count > 0 && <Eyebrow>{t("echoNoteSession.transcript")}</Eyebrow>}
          {page.parts.map(part => (
            <VStack key={part.index} gap={1}>
              <HStack><Button label={playbackOffset(Date.parse(part.startedAt) - item.startedAt)} variant="ghost" size="sm"
                onClick={() => player?.cue(Date.parse(part.startedAt))} /></HStack>
              <p>{part.lines?.map(line => line.text).join(" ") || (part.lines ? t("echoNoteSession.noSpeechWasDetected") : "—")}</p>
            </VStack>
          ))}
          {item.count > 30 && <HStack gap={2}>
            <Button label={t("drive.previousPage")} variant="secondary" isDisabled={!offset} onClick={() => setOffset(offset - 30)} />
            <Button label={t("drive.nextPage")} variant="secondary" isDisabled={offset + 30 >= item.count} onClick={() => setOffset(offset + 30)} />
          </HStack>}
        </>}
      </VStack>
      {player && <RewindPlayerDock player={player} />}
    </>
  );
}
