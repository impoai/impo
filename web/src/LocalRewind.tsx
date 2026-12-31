import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import type { DeviceAction, DevicePage, DeviceRecording, DeviceTransfer } from "../../contracts/desktop";
import { useSession } from "./session";
import { t } from "./i18n/runtime";
import { bridgeError, useDesktopRewind } from "./DesktopRewind";
import { Button, Confirm, ErrorNotice, Eyebrow, HStack, Loading, SegmentedControl, SegmentedControlItem, TopBar, VStack, dateTime } from "./ui";
import { accessStatus, CloudHistory, DeleteNote, noteStatus, NoteSummary, useCloudNotes } from "./DeviceNotes";
import { RewindLanguage } from "./RewindLanguage";
import { RewindPlayer } from "./rewind-player";
import { RewindPlayerDock } from "./RewindPlayer";
import { recordingDuration } from "./rewind-reading";
import { playbackOffset } from "./rewind-audio";

function speech(r: DeviceRecording, blank = false) {
  if (r.speech === "failed" && r.missingSpeech) return t("notes.incomplete");
  switch (blank ? "silent" : r.speech) {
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
    case "consent": return t("notes.stopped");
    case "failed": return t(audio ? "localRewind.syncFailed" : "notes.stopped");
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

function passages(page: DevicePage) {
  return page.parts.flatMap(part => {
    const text = part.lines?.map(line => line.text.trim()).filter(Boolean).join(" ");
    if (!text) return [];
    const time = Date.parse(part.startedAt);
    const end = Date.parse(part.endedAt);
    const timed = Number.isFinite(time) && time >= page.item.startedAt && end > time;
    return [{ index: part.index, text, time: timed ? time : undefined }];
  });
}

type Reading = DevicePage & { offset: number; passages: ReturnType<typeof passages>; next?: number };

export function LocalHistory({ open, openCloud }: { open: (id: string) => void; openCloud: (id: string) => void }) {
  const query = useCloudNotes();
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
  const cloud = new Map(query.data?.pages.flatMap(p => p.sessions.map(n => [n.sessionId, n] as const)));
  const history = <CloudHistory query={query} local={new Set(list?.map(r => r.id))} open={openCloud} />;
  if (!available) return history;
  return (
    <VStack gap={3}>
      <Eyebrow>{t("localRewind.library")}</Eyebrow>
      {!!error && <ErrorNotice error={error} retry={() => refresh(n => n + 1)} />}
      {!list && !error && <Loading />}
      {list?.length === 0 && <p className="muted">{t("localRewind.none")}</p>}
      {list?.slice(0, limit).map(item => {
        const note = item.noteStatus === "deleted" ? undefined : cloud.get(item.id);
        const activity = item.id === state.sessionId ? state.activity : issues(item);
        const summary = item.noteStatus === "stopped" ? t("notes.stopped")
          : item.noteStatus === "failed" ? t("notes.failed") : note ? noteStatus(note)
          : item.summary === "complete" && t("echoNoteSession.summaryReady");
        return (
          <VStack key={item.id} gap={1}>
            <Button label={note?.title || title(item)} variant="ghost" isDisabled={item.deleting} onClick={() => open(item.id)} />
            <small className="muted">{[note?.title && title(item), activity, summary].filter(Boolean).join(" · ")}</small>
            {item.deleting && <Button label={t("app.retry")} variant="secondary" onClick={() => {
              void bridge?.rewindChange?.({ account, id: item.id, action: "resume" }).catch(e => setError(bridgeError(e)));
            }} />}
          </VStack>
        );
      })}
      {list && list.length > limit && <Button label={t("localRewind.more")} variant="secondary" onClick={() => setLimit(n => n + 20)} />}
      {(list || !!error) && history}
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
  const [section, setSection] = useState("summary");
  const [offsets, setOffsets] = useState([0]);
  const offset = offsets.at(-1)!;
  const heading = useRef<HTMLHeadingElement>(null);
  const [page, setPage] = useState<Reading>();
  const [paging, setPaging] = useState(false);
  const [error, setError] = useState<unknown>();
  const [locale, setLocale] = useState<string>();
  const [busy, setBusy] = useState(false);
  const [revision, refresh] = useState(0);
  const read = window.impoDesktop?.rewindRead;
  const enabled = !!state?.device && !!read && !api.owner;
  const item = enabled ? page?.item : undefined;
  const player = useLocalPlayer(account, id, !!item?.count && !!item.endedAt);
  const reload = useCallback(() => refresh(n => n + 1), []);
  useEffect(() => { heading.current?.scrollIntoView({ block: "start" }); }, [offset]);
  useEffect(() => {
    if (!enabled || !read) return;
    let current = true;
    let timer: ReturnType<typeof setTimeout>;
    const seek = async (start: number): Promise<Reading | undefined> => {
      let cursor = start;
      while (current) {
        const value = await read({ account, id, offset: cursor });
        if (!current) return;
        const visible = passages(value);
        const next = cursor + value.parts.length;
        if (visible.length || value.unreadableText || value.item.speech === "silent" || next <= cursor || next >= value.item.completed)
          return { ...value, offset: cursor, passages: visible };
        cursor = next;
      }
    };
    setPaging(true);
    let last: Reading | undefined;
    const load = async () => {
      try {
        const value = await seek(last?.offset ?? offset);
        if (!current || !value) return;
        setError(undefined);
        const { speech, audio, summary, completed } = value.item;
        const next = value.offset + value.parts.length;
        if (last && last.offset === value.offset && last.item.completed === completed && last.item.speech === speech) {
          value.next = last.next;
        } else if (speech !== "silent" && value.parts.length && next < completed) {
          if (!last) setPage({ ...value });
          try {
            const following = await seek(next);
            if (!current) return;
            if (following && (following.passages.length || following.unreadableText)) value.next = following.offset;
          } catch (e) {
            if (!current) return;
            setError(bridgeError(e));
          }
        }
        last = value;
        setPage({ ...value });
        if (!value.item.endedAt || speech === "working" || [audio, summary].some(s => s && ["pending", "waiting", "removing"].includes(s)))
          timer = setTimeout(load, 1800);
        else if (value.item.noteStatus && value.item.noteStatus !== "deleted") timer = setTimeout(load, 7000);
      } catch (e) {
        if (current) {
          setPage(undefined);
          setError(bridgeError(e));
        }
      } finally { if (current) setPaging(false); }
    };
    void load();
    return () => { current = false; clearTimeout(timer); };
  }, [account, id, offset, enabled, read, revision]);
  const change = async (action: DeviceAction) => {
    setBusy(true);
    try {
      await window.impoDesktop!.rewindChange!({ account, id, action, locale: locale ?? item?.locale });
      if (action === "delete") { player?.detach(); back(); }
      else {
        if (action === "retry") setOffsets([0]);
        reload();
      }
    } catch (e) { throw bridgeError(e); }
    finally { setBusy(false); }
  };
  const blank = item?.speech === "complete" && !page?.passages.length && !page?.unreadableText;
  const sync = item?.noteStatus;
  const access = state?.noteAccess;
  const stopped = sync === "stopped" || ((sync === "queued" || sync === "waiting") && access?.enabled === false);
  const warning = access?.deleting.includes(id) ? t("localRewind.removing")
    : sync === "deleted" ? t("notes.deleted") : stopped ? t("notes.stopped")
    : sync === "failed" ? t("notes.failed") : sync === "waiting" ? t("localRewind.waiting")
    : access && access.availability !== "ready" && sync !== "synced" ? accessStatus(access) : undefined;
  const retrySync = async () => {
    setBusy(true);
    try {
      await window.impoDesktop!.rewindNotes!({ account, id, action: "retry" });
      reload();
    } catch (failure) { setError(bridgeError(failure)); }
    finally { setBusy(false); }
  };
  const control = (audio: boolean) => {
    if (!item || !item.count || item.issue === "recovery") return null;
    const job = audio ? item.audio : item.summary;
    if (!audio && !job) return null;
    const label = t("localRewind.sync");
    const cancel = t(audio ? "localRewind.revoke" : "localRewind.withdraw");
    return (
      <VStack gap={2}>
        {!job ? <Confirm triggerVariant="secondary" label={label} title={label} isDisabled={busy}
          description={t("localRewind.audioConsent")}
          action={() => change("audio")} /> : (
          <>
            <p role="status">{status(job, audio)}</p>
            {(job === "waiting" || job === "removing") && <Button label={t("app.retry")} variant="secondary"
              isDisabled={busy} onClick={() => void change("resume").catch(setError)} />}
            {job !== "removing" && <Confirm title={cancel} label={cancel} isDisabled={busy}
              description={t(audio ? "localRewind.removeCloud" : "localRewind.removeSummary")}
              action={() => change(audio ? "cancelAudio" : "cancelSummary")} />}
          </>
        )}
      </VStack>
    );
  };
  const retry = !!item?.endedAt && item.speech !== "working" && !item.summary && (item.completed < item.count || item.missingSpeech || item.issue === "recovery") && (
    <VStack gap={2}>
      {item.missingSpeech && sync && <p className="muted">{t("notes.repair")}</p>}
      <RewindLanguage account={account} locale={locale ?? item.locale} choose={setLocale} disabled={busy} locked={item.completed > 0} />
      <Button label={t("localRewind.retry")} isDisabled={busy} variant="secondary"
        onClick={() => void change("retry").catch(setError)} />
    </VStack>
  );
  return (
    <>
      <TopBar title={t("localRewind.library")} onBack={back} trailing={<></>} />
      <VStack className="page rewind-reader" gap={5}>
        {!!error && <ErrorNotice error={error} retry={reload} />}
        {!!error && enabled && !item && <Confirm label={t("ui.delete")} title={t("rewind.localDeleteTitle")}
          description={t("localRewind.delete")} isDisabled={busy} action={() => change("delete")} />}
        {!item && !error && <Loading />}
        {page && item && <>
          <h2 className="page-title" ref={heading}>{page.cloud?.title || title(item)}</h2>
          {page.cloud?.title && <p className="muted">{title(item)}</p>}
          <SegmentedControl label={t("app.rewind")} value={section} onChange={setSection} layout="fill">
            <SegmentedControlItem value="summary" label={t("localRewind.summary")} />
            <SegmentedControlItem value="transcript" label={t("echoNoteSession.transcript")} />
          </SegmentedControl>
          {item.issue && <p role="alert" className="status attention">{t(`localRewind.${item.issue}` as const)}</p>}
          {item.retryFailed && <p role="alert" className="status attention">{t("localRewind.kept")}</p>}
          {section === "transcript" ? (
            <VStack as="section" aria-label={t("echoNoteSession.transcript")} gap={4}>
              <p role="status" className="muted">{page.unreadableText
                ? t("localRewind.unreadable") : speech(item, blank)}</p>
              {retry}
              {page.passages.map(({ index, time, text }) => (
                <VStack key={index} gap={1}>
                  {time !== undefined && <HStack>
                    <Button label={playbackOffset(time - item.startedAt)} variant="ghost" size="sm"
                      isDisabled={!player} onClick={() => player?.cue(time)} />
                  </HStack>}
                  <p>{text}</p>
                </VStack>
              ))}
              {(offsets.length > 1 || page.next !== undefined) && <HStack gap={2} wrap="wrap">
                <Button label={t("drive.previousPage")} variant="secondary" isDisabled={paging || offsets.length === 1}
                  onClick={() => setOffsets(offsets.slice(0, -1))} />
                <Button label={t("drive.nextPage")} variant="secondary" isDisabled={paging || page.next === undefined}
                  onClick={() => { if (page.next !== undefined) setOffsets([...offsets, page.next]); }} />
              </HStack>}
            </VStack>
          ) : (
            <VStack as="section" aria-label={t("localRewind.summary")} gap={3}>
              {page.summaries.map((summary, index) => <p key={index} style={{ whiteSpace: "pre-wrap" }}>{summary}</p>)}
              {page.cloud && <NoteSummary note={page.cloud} stopped={stopped || sync === "failed"} />}
              {!sync && !item.summary && <p className="muted">{t("notes.localHistory")}</p>}
              {sync && warning && <p role="status">{warning}</p>}
              {sync && !page.cloud && !warning && !retry && <p role="status" className="muted">{t("notes.queued")}</p>}
              {!stopped && (sync === "waiting" || (sync === "queued" && access?.availability === "offline")) &&
                <Button label={t("app.retry")} variant="secondary" isDisabled={busy} onClick={() => void retrySync()} />}
              {retry && <p className="status attention">{speech(item)}</p>}
              {(!page.cloud?.summary && !page.summaries.length || retry) &&
                <Button label={t("echoNoteSession.transcript")} variant="secondary" onClick={() => setSection("transcript")} />}
              {sync && sync !== "deleted" && <DeleteNote id={id} done={reload} />}
              {control(false)}
            </VStack>
          )}
          {!!item.endedAt && item.count > 0 && item.issue !== "recovery" && <VStack gap={2}>
            <Eyebrow>{t("rewindStart.audio")}</Eyebrow>
            {control(true)}
          </VStack>}
          {!!item.endedAt && <Confirm label={t("ui.delete")} title={t("rewind.localDeleteTitle")} description={t("localRewind.delete")}
            isDisabled={busy} action={() => change("delete")} />}
        </>}
      </VStack>
      {player && <RewindPlayerDock player={player} />}
    </>
  );
}
