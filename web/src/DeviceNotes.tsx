import { useEffect, useRef, useState } from "react";
import { useInfiniteQuery, useQuery, useQueryClient } from "@tanstack/react-query";
import { List, ListItem } from "@astryxdesign/core/List";
import { ChevronRight, FileText } from "lucide-react";
import { ApiError } from "./api/client";
import type { DeviceNote, DeviceNotePart, NoteAccess } from "./device-notes";
import { useSession } from "./session";
import { bridgeError, useDesktopRewind } from "./DesktopRewind";
import { Button, Confirm, ConfirmDialog, ErrorNotice, Eyebrow, HStack, Loading, SegmentedControl, SegmentedControlItem, TopBar, VStack, dateTime } from "./ui";
import { t } from "./i18n/runtime";
import { playbackOffset } from "./rewind-audio";

const path = "/listening/device-notes";
const uuid = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
const paged = (url: string, cursor: string) => cursor ? url + "?" + new URLSearchParams({ cursor }) : url;
const pending = (n: DeviceNote) => ["recording", "ended", "summarizing"].includes(n.status);
const period = (errors: number) => Math.min(120000, 7500 * 2 ** Math.min(4, errors));
const gone = (error: unknown) => error instanceof ApiError && [404, 410].includes(error.status);
const next = (page: { nextCursor: string | null }, cursor: string) =>
  page.nextCursor && page.nextCursor !== cursor ? page.nextCursor : undefined;

export function noteStatus(note: DeviceNote) {
  switch (note.status) {
    case "recording": return t("notes.live");
    case "ended": return t("notes.completing");
    case "summarizing": return t("echoNoteSession.preparingSummary");
    case "summarized": return t("echoNoteSession.summaryReady");
    case "empty": return t(note.transcriptionIncomplete ? "rewindCompletion.noTranscriptionAvailableYet" : "echoNoteSession.noSpeechWasDetected");
    case "failed": return t("echoNoteSession.summaryCouldnTBeCompleted");
    case "stopped": return t("notes.stopped");
  }
}

export function accessStatus(a: NoteAccess) {
  if (a.pending) return t("notes.pending");
  if (a.availability === "ai") return t("notes.ai");
  if (a.availability === "unsupported") return t("notes.unsupported");
  if (a.availability === "failed") return t("notes.accessError");
  if (a.availability === "offline") return t(a.enabled ? "notes.offline" : "notes.only");
  if (a.availability === "checking") return t("settings.loading");
  return t(a.enabled ? "notes.on" : "notes.only");
}

export function NoteSettings({ start = false }: { start?: boolean }) {
  const { account, api } = useSession();
  const { state, update } = useDesktopRewind();
  const access = state?.noteAccess;
  const [busy, setBusy] = useState(false);
  const [confirm, setConfirm] = useState(false);
  const [error, setError] = useState<unknown>();
  const bridge = window.impoDesktop;
  if (api.owner || !bridge?.rewindNotes || !state?.device || !access) return null;
  async function change(action: "enable" | "disable" | "refresh") {
    setBusy(true);
    setError(undefined);
    try {
      await bridge!.rewindNotes!({ account, action });
      update(await bridge!.rewindState());
    } catch (e) { setError(bridgeError(e)); }
    finally { setBusy(false); }
  }
  const offer = !start || !access.decided;
  return <VStack gap={2}>
    <Eyebrow>{t("notes.auto")}</Eyebrow>
    <p role="status">{accessStatus(access)}</p>
    {offer && !access.enabled && !access.pending && <p className="muted">{t("notes.disclosure")}</p>}
    <HStack gap={2} wrap="wrap">
      {(access.enabled || access.enabling) && <Confirm title={t("notes.turnOff")} label={t("notes.turnOff")}
        description={t("notes.offHelp")} isDisabled={busy} action={() => change("disable")} />}
      {offer && !access.pending && !access.enabled && access.availability === "ready" &&
        <Button label={t("notes.enable")} variant="secondary" isDisabled={busy} onClick={() => setConfirm(true)} />}
      {offer && !access.decided && !access.enabled && access.availability === "ready" && <Button label={t("notes.local")} variant="ghost"
        isDisabled={busy} onClick={() => void change("disable")} />}
      {["offline", "failed", "unsupported", "ai"].includes(access.availability) &&
        <Button label={t("connections.refresh")} variant="ghost" isDisabled={busy} onClick={() => void change("refresh")} />}
    </HStack>
    <ConfirmDialog open={confirm} onOpenChange={setConfirm} title={t("notes.auto")} description={t("notes.disclosure")}
      label={t("notes.enable")} destructive={false} native={false} action={() => change("enable")} />
    {!!error && <ErrorNotice error={error} />}
  </VStack>;
}

export function NoteSummary({ note, stopped = false }: { note: DeviceNote; stopped?: boolean }) {
  return <VStack gap={3}>
    {!stopped && <p className="muted" role="status">{noteStatus(note)}</p>}
    {!stopped && !note.summary && note.status === "recording" && <p className="muted">{t("notes.queued")}</p>}
    {note.transcriptionIncomplete && <p className="status attention">{t("notes.incomplete")}</p>}
    {note.summary && <p style={{ whiteSpace: "pre-wrap", overflowWrap: "anywhere" }}>{note.summary}</p>}
  </VStack>;
}

export function DeleteNote({ id, done }: { id: string; done: () => void }) {
  const { api, account } = useSession();
  const cache = useQueryClient();
  const { state, update } = useDesktopRewind();
  const bridge = window.impoDesktop;
  if (api.owner || !state?.device || !bridge?.rewindNotes || !uuid.test(id)) return null;
  if (state?.noteAccess?.deleting.includes(id)) return <p role="status">{t("localRewind.removing")}</p>;
  return <Confirm title={t("notes.remove")} label={t("notes.remove")} description={t("notes.removeHelp")}
    action={async () => {
      await bridge.rewindNotes!({ account, id, action: "delete" }).catch(e => { throw bridgeError(e); });
      update(await bridge.rewindState());
      cache.removeQueries({ queryKey: ["device-note", api.scope, id] });
      cache.removeQueries({ queryKey: ["device-notes", api.scope] });
      done();
    }} />;
}

export function useCloudNotes() {
  const { api } = useSession();
  return useInfiniteQuery({
    queryKey: ["device-notes", api.scope],
    enabled: !api.owner,
    initialPageParam: "", gcTime: 0, retry: false,
    queryFn: async ({ pageParam, signal }) => {
      if (api.owner) throw new Error(t("desktop.main.rewindRecordsOnlyYourOwn"));
      return api.get<{ sessions: DeviceNote[]; nextCursor: string | null }>(paged(path, pageParam), signal);
    },
    getNextPageParam: (page, _pages, cursor) => next(page, cursor),
    refetchInterval: query => gone(query.state.error) ? false : query.state.error ? period(query.state.errorUpdateCount) : 30_000,
  });
}

export function CloudHistory({ query, local, open }: {
  query: ReturnType<typeof useCloudNotes>; local: Set<string>; open: (id: string) => void;
}) {
  const { state } = useDesktopRewind();
  const rows = Array.from(new Map(query.data?.pages.flatMap(p => p.sessions.map(n => [n.sessionId, n] as const))).values())
    .filter(n => uuid.test(n.sessionId) && !local.has(n.sessionId) && !state?.noteAccess?.deleting.includes(n.sessionId));
  if (!query.isEnabled || gone(query.error) || (local.size && !rows.length && !query.hasNextPage && !query.error)) return null;
  return <VStack gap={2}>
    <Eyebrow>{t("notes.cloud")}</Eyebrow>
    {query.isLoading && <Loading />}
    {query.error && <ErrorNotice error={query.error} retry={() => void query.refetch()} />}
    {query.isSuccess && !rows.length && !query.hasNextPage && !local.size && <p className="muted">{t("notes.none")}</p>}
    {!!rows.length && <List>
      {rows.map(note => <ListItem key={note.sessionId} label={note.title || dateTime(note.startedAt)}
        description={[note.title && dateTime(note.startedAt), t(`localRewind.${note.source}` as const), noteStatus(note)].filter(Boolean).join(" · ")}
        startContent={<FileText />} endContent={<ChevronRight />} onClick={() => open(note.sessionId)} />)}
    </List>}
    {query.hasNextPage && <Button label={t("localRewind.more")} variant="secondary" isLoading={query.isFetchingNextPage}
      isDisabled={query.isFetching} onClick={() => void query.fetchNextPage()} />}
  </VStack>;
}

function CloudTranscript({ note }: { note: DeviceNote }) {
  const { api } = useSession();
  const previousCount = useRef(note.partCount);
  const query = useInfiniteQuery({
    queryKey: ["device-note", api.scope, note.sessionId, "parts"],
    enabled: !api.owner,
    gcTime: 0, retry: false, initialPageParam: "",
    queryFn: async ({ pageParam, signal }) => {
      const seen = new Set<string>();
      let cursor = pageParam;
      for (;;) {
        signal.throwIfAborted();
        if (seen.has(cursor)) throw new Error(t("client.requestCouldNotComplete"));
        seen.add(cursor);
        const page = await api.get<{ parts: DeviceNotePart[]; nextCursor: string | null }>(
          paged(path + "/" + note.sessionId + "/parts", cursor), signal);
        if (!page.nextCursor || page.parts.some(part => part.text.trim())) return page;
        cursor = page.nextCursor;
      }
    },
    getNextPageParam: (page, _pages, cursor) => next(page, cursor),
  });
  useEffect(() => {
    if (previousCount.current === note.partCount || query.isFetching) return;
    previousCount.current = note.partCount;
    void query.refetch();
  }, [note.partCount, query.isFetching, query.refetch]);
  const parts = Array.from(new Map(query.data?.pages.flatMap(p => p.parts.map(item => [item.partId, item] as const))).values())
    .filter(item => item.text.trim()).sort((a, b) => a.sequence - b.sequence);
  return <VStack gap={4}>
    {note.transcriptionIncomplete && <p role="status">{t("notes.incomplete")}</p>}
    {query.isPending && <Loading />}
    {query.error && <ErrorNotice error={query.error} retry={() => void query.refetch()} />}
    {!parts.length && query.isSuccess && !query.hasNextPage &&
      <p className="muted">{pending(note) ? t("notes.completing") : note.transcriptionIncomplete
        ? t("rewindCompletion.noTranscriptionAvailableYet") : t("echoNoteSession.noSpeechWasDetected")}</p>}
    {parts.map(part => {
      const time = Date.parse(part.startedAt) - Date.parse(note.startedAt);
      return <VStack gap={1} key={part.partId}>
        {Number.isFinite(time) && time >= 0 && <small className="muted">{playbackOffset(time)}</small>}
        <p style={{ whiteSpace: "pre-wrap" }}>{part.text}</p>
      </VStack>;
    })}
    {query.hasNextPage && <Button label={t("notes.more")} variant="secondary" isLoading={query.isFetchingNextPage}
      isDisabled={query.isFetching} onClick={() => void query.fetchNextPage()} />}
  </VStack>;
}

export function CloudReader({ id, back }: { id: string; back: () => void }) {
  const { api } = useSession();
  const [section, setSection] = useState("summary");
  const query = useQuery({
    queryKey: ["device-note", api.scope, id], enabled: !api.owner && uuid.test(id), gcTime: 0, retry: false,
    queryFn: async ({ signal }) => {
      const { session } = await api.get<{ session: DeviceNote }>(path + "/" + id, signal);
      if (session.sessionId !== id) throw new Error(t("client.requestCouldNotComplete"));
      return session;
    },
    refetchInterval: query => gone(query.state.error) ? false : period(query.state.error ? query.state.errorUpdateCount : 0),
  });
  if (api.owner || !uuid.test(id)) return null;
  const note = gone(query.error) || (query.error instanceof ApiError && [401, 403].includes(query.error.status)) ? undefined : query.data;
  return <>
    <TopBar title={t("notes.cloud")} onBack={back} trailing={<></>} />
    <VStack className="page rewind-reader" gap={4}>
      {query.isPending && <Loading />}
      {query.error && <ErrorNotice error={gone(query.error) ? t("echoNotes.thatRewindWasDeleted") : query.error}
        retry={gone(query.error) ? undefined : () => void query.refetch()} />}
      {note && <>
        <h2 className="page-title">{note.title || dateTime(note.startedAt)}</h2>
        <p className="muted">{dateTime(note.startedAt)} · {t(`localRewind.${note.source}` as const)}</p>
        <SegmentedControl label={t("app.rewind")} layout="fill" value={section} onChange={setSection}>
          <SegmentedControlItem value="summary" label={t("localRewind.summary")} />
          <SegmentedControlItem value="transcript" label={t("echoNoteSession.transcript")} />
        </SegmentedControl>
        {section === "summary" ? <NoteSummary note={note} /> : <CloudTranscript note={note} />}
        <DeleteNote id={id} done={back} />
      </>}
    </VStack>
  </>;
}
