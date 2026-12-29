import { groupPermissions } from "./group-permissions";
import { useOpenGroupRole } from "./FamilyContext";
import { t as tr, interfaceLanguage } from "./i18n/runtime";
import { useOpenGroupWork } from "./FamilyContext";
import { GroupWorkNotice } from "./GroupWorkNotice";
import { useEffect, useRef, useState } from "react";
import { Link, Navigate, useNavigate, useSearchParams } from "react-router";
import { useQueryClient, useInfiniteQuery } from "@tanstack/react-query";
import {
  Bell,
  ChevronDown,
  ChevronRight,
  CirclePause,
  Clock3,
  Plus,
  SquarePen,
} from "lucide-react";
import {
  Page,
  TopBar,
  Eyebrow,
  VStack,
  HStack,
  Button,
  Loading,
  ErrorNotice,
  TextInput,
  TextArea,
  Select,
  Switch,
  SegmentedControl,
  SegmentedControlItem,
  TimeInput,
  DateTimeInput,
  Confirm,
  Row,
  humanStatus,
} from "./ui";
import { useSession, useApiQuery } from "./session";
import { useConversationPages, useLoadMore } from "./SidebarConversations";
import type {
  ScheduledTask,
  ScheduledRun,
  Task,
  Schedule,
  ScheduleAction,
} from "./api/types";
import { driveDate } from "./drive-text";
import { GoalSection } from "./Goals";
import { ApiError } from "./api/client";
import { scheduleInstant, scheduleWallTime } from "./schedule-time";

const scheduleDate = (value: string, timeZone: string) =>
  new Date(value).toLocaleString(interfaceLanguage(), { dateStyle: "medium", timeStyle: "short", timeZone });

function nextSchedule(task: ScheduledTask) {
  if (task.missedAt && !task.nextRunAt)
    return tr("tasks.missedAt", { value: scheduleDate(task.missedAt, task.schedule.timeZone) });
  if (!task.enabled) return tr("tasks.paused");
  return task.nextRunAt ? scheduleDate(task.nextRunAt, task.schedule.timeZone) : tr("tasks.completed");
}

export function triggerList(schedules: readonly ScheduledTask[], query: string) {
  const matching = schedules.filter((task) => !query || task.title.toLowerCase().includes(query));
  const upcoming = (task: ScheduledTask) => task.enabled && !!task.nextRunAt;
  const active = matching.filter(upcoming)
    .sort((a, b) => (Date.parse(a.nextRunAt ?? "") || Infinity) - (Date.parse(b.nextRunAt ?? "") || Infinity));
  const paused = matching.filter((task) => !upcoming(task));
  const canFold = active.length > 3;
  return { active, paused, count: active.length, canFold, rows: (expanded: boolean) => canFold && !expanded ? active.slice(0, 2) : active };
}

function TriggerRow({ task, href }: { task: ScheduledTask; href: string }) {
  return (
    <Row
      icon={!task.enabled && !(task.missedAt && !task.nextRunAt) ? CirclePause : task.action === "notify" ? Bell : Clock3}
      title={task.title}
      detail={<>
        {`${task.action === "notify" ? tr("tasks.reminder") : ""}${
          task.enabled && task.nextRunAt ? tr("tasks.nextValue", { value: nextSchedule(task) }) : nextSchedule(task)
        } · ${task.schedule.timeZone}`}
        {task.author && <><br />{tr("tasks.createdBy", { name: task.author.name })}</>}
      </>}
      href={href}
    />
  );
}

function useKeptFlag(key: string) {
  const [value, setValue] = useState(() => { try { return localStorage.getItem(key) === "1"; } catch { return false; } });
  useEffect(() => { try { setValue(localStorage.getItem(key) === "1"); } catch { setValue(false); } }, [key]);
  const change = (next: boolean) => {
    setValue(next);
    try { localStorage.setItem(key, next ? "1" : "0"); } catch {}
  };
  return [value, change] as const;
}

function TriggerSection({ schedules, query, create }: {
  schedules: ReturnType<typeof useApiQuery<{ schedules: ScheduledTask[] }>>;
  query: string;
  create?: () => void;
}) {
  const { api } = useSession();
  const [expanded, setExpanded] = useKeptFlag(`impo:group:triggersExpanded:${api.scope}`);
  const [pausedOpen, setPausedOpen] = useKeptFlag(`impo:group:pausedTriggersExpanded:${api.scope}`);
  const list = triggerList(schedules.data?.schedules ?? [], query);
  const foldLabel = expanded ? tr("tasks.showLess") : tr("tasks.showAllTriggers", { count: list.count });
  return (
    <VStack gap={1} as="section" aria-label={tr("app.triggers")} className="trigger-section">
      <HStack gap={2} vAlign="center" className="trigger-section-header">
        <span className="eyebrow grow" role="heading" aria-level={2}>{tr("app.triggers")} <span className="trigger-count">{list.count}</span></span>
        {list.canFold && <Button label={foldLabel} icon={<ChevronDown className={expanded ? "flipped" : undefined} />}
          isIconOnly variant="ghost" aria-expanded={expanded} onClick={() => setExpanded(!expanded)} data-testid="schedule.fold" />}
        {create && <Button label={tr("tasks.newTrigger")} icon={<Plus />} isIconOnly variant="ghost"
          onClick={create} data-testid="schedule.new" />}
      </HStack>
      {schedules.error ? (
        <ErrorNotice error={schedules.error} retry={() => void schedules.refetch()} />
      ) : list.count === 0 ? (
        schedules.isPending ? <Loading label={tr("tasks.loadingTriggers")} />
          : <p className="muted trigger-status">{list.paused.length ? tr("tasks.noActiveTriggers")
            : query ? tr("tasks.noMatchingTriggers") : tr("tasks.noTriggersYet")}</p>
      ) : null}
      {list.rows(expanded).map((task) => <TriggerRow key={task.id} task={task} href={`/tasks?edit=${task.id}`} />)}
      {list.canFold && <Button label={foldLabel} variant="ghost" className="trigger-fold-row"
        onClick={() => setExpanded(!expanded)} data-testid="schedule.foldRow" />}
      {list.paused.length > 0 && <>
        <Button label={tr("tasks.pausedCount", { count: list.paused.length })} variant="ghost" className="trigger-paused-toggle"
          icon={<ChevronRight className={pausedOpen ? "rotated" : undefined} />} aria-expanded={pausedOpen}
          onClick={() => setPausedOpen(!pausedOpen)} data-testid="schedule.paused" />
        {pausedOpen && list.paused.map((task) => <TriggerRow key={task.id} task={task} href={`/tasks?edit=${task.id}`} />)}
      </>}
    </VStack>
  );
}

export default function Tasks({ triggers = false }: { triggers?: boolean }) {
  const { api } = useSession();
  const personal = !api.owner;
  const { locked } = useOpenGroupWork();
  const { pages: tasks, conversations } = useConversationPages(!triggers);
  const more = useLoadMore(() => {
    if (tasks.hasNextPage && !tasks.isFetchingNextPage && !tasks.isError)
      void tasks.fetchNextPage();
  }, tasks.data?.pages.length ?? 0);
  const schedules = useApiQuery<{ schedules: ScheduledTask[] }>("/scheduled-tasks");
  const [params, setParams] = useSearchParams();
  const reminder = triggers ? params.get("reminder") : null;
  const selectedReminder = schedules.data?.schedules.find((task) => task.id === reminder &&
    (task.schedule.frequency !== "once" || (task.enabled && task.nextRunAt)));
  const editing = params.get("edit") ?? selectedReminder?.id;
  const cache = useQueryClient();
  const refresh = () =>
    cache.invalidateQueries({ queryKey: ["/scheduled-tasks"] });
  const close = () => setParams({});
  useEffect(() => {
    if (reminder && !selectedReminder && schedules.isFetchedAfterMount && schedules.isSuccess && !schedules.isFetching)
      setParams({}, { replace: true });
  }, [reminder, selectedReminder, schedules.isFetchedAfterMount, schedules.isSuccess, schedules.isFetching, setParams]);
  if (editing === "new" && !personal) return <Navigate to="/tasks" replace />;
  if (editing) {
    const existing = schedules.data?.schedules.find((t) => t.id === editing);
    if (editing !== "new" && !existing)
      return (
        <Page title={tr("tasks.trigger")} onBack={close}>
          {schedules.isPending ? (
            <Loading />
          ) : (
            <ErrorNotice
              error={schedules.error ?? tr("tasks.thisTriggerNoLongerAvailable")}
              retry={() => void schedules.refetch()}
            />
          )}
        </Page>
      );
    return (
      <ScheduleEditor
        key={editing}
        task={existing ?? "new"}
        locked={locked}
        close={close}
        saved={() => {
          close();
          void refresh();
        }}
      />
    );
  }
  if (triggers)
    return reminder ? <Loading /> : <Navigate to="/tasks" replace />;
  const changed = (task: Task) => Date.parse(task.updatedAt ?? task.createdAt) || 0;
  const matching = [...conversations].sort((a, b) => changed(b) - changed(a));
  const now = Date.now();
  return (
    <>
      <TopBar title={tr("app.tasks")} trailing={null} />
      <VStack className="page tasks-page" gap={4}>
        <GoalSection key={api.scope} />
        <TriggerSection schedules={schedules} query="" create={personal ? () => setParams({ edit: "new" }) : undefined} />
        <hr className="rule" />
        <VStack gap={0} as="section" aria-label={tr("app.tasks")}>
          {tasks.isPending && <Loading label={tr("tasks.loadingTasks")} />}
          {tasks.error && <ErrorNotice error={tasks.error} retry={() => void tasks.refetch()} />}
          {tasks.data && !tasks.error && !conversations.length && <p className="muted task-status">{tr("tasks.noTasksYet")}</p>}
          {matching.map((t) => (
            <Link key={t.taskId} className="row task-row" to={`/tasks/${t.taskId}`} data-testid="task.row">
              <HStack gap={2} vAlign="center" className="row-inner">
                <span className="row-title grow">{t.title}</span>
                {t.scheduleId && <Clock3 className="task-row-trigger" size={14} strokeWidth={1.75} aria-label={tr("tasks.trigger")} />}
                <small className="muted task-row-time">{driveDate(t.updatedAt ?? t.createdAt, now)}</small>
              </HStack>
            </Link>
          ))}
          {tasks.isFetchingNextPage && <Loading />}
          <div ref={more} aria-hidden className="sidebar-conversations-end" />
        </VStack>
        {locked && <GroupWorkNotice />}
        {personal && <Button label={tr("chat.newTask")} icon={<SquarePen />} variant="primary"
          href="/app/tasks/new" width="100%" data-testid="task.new" />}
      </VStack>
    </>
  );
}

const repeatLabels = { once: "tasks.once", daily: "tasks.everyDay", weekly: "tasks.everyWeek" } as const;
const weekdayNames = () => {
  const formatter = new Intl.DateTimeFormat(interfaceLanguage(), { weekday: "short", timeZone: "UTC" });
  return Array.from({ length: 7 }, (_, index) => formatter.format(Date.UTC(2026, 0, 5 + index)));
};
type ScheduleSave = { title: string; goal: string; action: ScheduleAction; enabled: boolean; schedule: Schedule } &
  ({ revision: string } | { clientRequestId: string });

function ScheduleEditor({
  task,
  locked,
  close,
  saved,
}: {
  task: ScheduledTask | "new";
  locked: boolean;
  close: () => void;
  saved: () => void;
}) {
  const existing = task === "new" ? null : task;
  const weekdays = weekdayNames();
  const { api } = useSession();
  const permissions = groupPermissions(api.owner, useOpenGroupRole());
  const editable = !existing || permissions.managesItem(existing.author);
  const [title, setTitle] = useState(existing?.title || "");
  const [goal, setGoal] = useState(existing?.goal || "");
  const [action, setAction] = useState<ScheduleAction>(
    existing?.action || "run",
  );
  const reminder = action === "notify";
  const [frequency, setFrequency] = useState<Schedule["frequency"]>(
    existing?.schedule.frequency || "daily",
  );
  const deviceZone = Intl.DateTimeFormat().resolvedOptions().timeZone;
  const [zone, setZone] = useState(existing?.schedule.timeZone || deviceZone);
  const zones = [...new Set([zone, deviceZone, "UTC", ...Intl.supportedValuesOf("timeZone")])];
  const [time, setTime] = useState(existing?.schedule.time || "09:00");
  const [original] = useState(existing);
  const originalDate = original?.schedule.runAt
    ? scheduleWallTime(original.schedule.runAt, original.schedule.timeZone) : "";
  const [date, setDate] = useState(originalDate);
  const [days, setDays] = useState(
    existing?.schedule.weekdays.length
      ? existing.schedule.weekdays
      : [1, 2, 3, 4, 5],
  );
  const [enabled, setEnabled] = useState(existing?.enabled ?? true);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>();
  const [requestId, setRequestId] = useState(() => crypto.randomUUID());
  const saving = useRef(false);
  const [frozen, setFrozen] = useState<ScheduleSave>();
  const fieldsDisabled = busy || !!frozen;
  async function save() {
    if (!editable || saving.current) return;
    if (locked && (!existing || enabled)) return;
    saving.current = true;
    setBusy(true);
    setError(undefined);
    try {
      let body = frozen;
      if (!body) {
        if (!title.trim() || title.trim().length > 120 || !goal.trim() || goal.trim().length > 4000)
          throw new Error(tr("tasks.triggerTitleAndBody", { type: reminder ? "reminder" : "instructions" }));
        const sameInstant = !!original?.schedule.runAt && zone === original.schedule.timeZone && date === originalDate;
        const runAt = frequency === "once"
          ? sameInstant ? original.schedule.runAt : scheduleInstant(date, zone)
          : null;
        if (frequency === "once" && (!runAt || enabled && Date.parse(runAt) <= Date.now()))
          throw new Error(tr("tasks.chooseFutureDateTime"));
        if (frequency === "weekly" && !days.length) throw new Error(tr("tasks.chooseAtLeastOneDay"));
        body = {
          title: title.trim(),
          goal: goal.trim(),
          action,
          enabled,
          schedule: { frequency, timeZone: zone, runAt: runAt ?? null, time: frequency === "once" ? null : time,
            weekdays: frequency === "weekly" ? [...days].sort((a, b) => a - b) : [] },
          ...(original ? { revision: original.revision } : { clientRequestId: requestId }),
        };
        setFrozen(body);
      }
      await api.mutate(
        existing ? `/scheduled-tasks/${existing.id}` : "/scheduled-tasks",
        body,
        existing ? "PUT" : "POST",
      );
      saved();
    } catch (e) {
      if (e instanceof ApiError && e.status >= 400 && e.status < 500 && !e.retryable) {
        setFrozen(undefined);
        setRequestId(crypto.randomUUID());
      }
      setError(e);
    } finally {
      saving.current = false;
      setBusy(false);
    }
  }
  return (
    <>
    <TopBar
      title={existing ? tr(reminder ? "tasks.reminder2" : "tasks.trigger") : tr(reminder ? "tasks.newReminder" : "tasks.newTrigger")}
      onBack={() => !busy && close()}
      trailing={editable ? <Button
        label={frozen ? tr("tasks.retrySave") : tr("settings.save")}
        variant="primary"
        isLoading={busy}
        isDisabled={locked && enabled}
        onClick={() => void save()}
        data-testid="schedule.save"
      /> : null}
    />
    <VStack className="page" gap={6}>
      {editable ? <>
        <VStack gap={2}>
          <SegmentedControl
            label={tr("tasks.whenFires")}
            value={action}
            onChange={(v) => setAction(v as ScheduleAction)}
            layout="fill"
            isDisabled={fieldsDisabled}
          >
            <SegmentedControlItem value="run" label={tr("tasks.startTask")} />
            <SegmentedControlItem value="notify" label={tr("tasks.remindMe")} />
          </SegmentedControl>
          <small className="field-caption">
            {reminder
              ? tr("tasks.impoSendsThisReminderYour")
              : tr("tasks.impoCarriesOutYourInstructions")}
          </small>
        </VStack>
        <VStack gap={4} as="section" aria-label={tr(reminder ? "tasks.reminder2" : "tasks.instructions")}>
        <Eyebrow>{tr(reminder ? "tasks.reminder2" : "tasks.instructions")}</Eyebrow>
        <TextInput
          label={tr(reminder ? "tasks.notificationTitle" : "tasks.aShortTitle")}
          value={title}
          onChange={setTitle}
          isDisabled={fieldsDisabled}
          width="100%"
        />
        <TextArea
          label={tr(reminder ? "tasks.whatRemind" : "tasks.whatDo")}
          description={reminder ? undefined : tr("tasks.includeDetailsEachRunWill")}
          rows={3}
          value={goal}
          onChange={setGoal}
          isDisabled={fieldsDisabled}
          width="100%"
        />
        </VStack>
        <VStack gap={4} as="section" aria-label={tr(reminder ? "tasks.when" : "tasks.trigger")}>
        <Eyebrow>{tr(reminder ? "tasks.when" : "tasks.trigger")}</Eyebrow>
        <Select
          label={tr("tasks.repeat")}
          value={frequency}
          isDisabled={fieldsDisabled}
          onChange={(v) => setFrequency(v as Schedule["frequency"])}
          width="100%"
          options={Object.entries(repeatLabels).map(([value, label]) => ({ value, label: tr(label) }))}
        />
        {frequency === "weekly" && (
          <VStack gap={2}>
            <small className="field-caption">{tr("tasks.repeat2")}</small>
            <HStack gap={2} wrap="wrap" role="group" aria-label={tr("tasks.repeat2")}>
              {weekdays.map((name, i) => {
                const on = days.includes(i + 1);
                return (
                  <Button
                    key={i}
                    label={name}
                    aria-pressed={on}
                    variant={on ? "primary" : "secondary"}
                    isDisabled={fieldsDisabled}
                    onClick={() =>
                      setDays((v) =>
                        on ? v.filter((x) => x !== i + 1) : [...v, i + 1],
                      )
                    }
                  />
                );
              })}
            </HStack>
          </VStack>
        )}
        <VStack gap={4}>
          {frequency === "once" ? (
            <DateTimeInput
              label={reminder ? tr("tasks.remindAt") : tr("tasks.runAt")}
              value={date}
              isDisabled={fieldsDisabled}
              onChange={setDate}
              width="100%"
            />
          ) : (
            <TimeInput
              label={tr("tasks.time")}
              value={time}
              isDisabled={fieldsDisabled}
              onChange={setTime}
              width="100%"
            />
          )}
          <Select
            label={tr("languageRegionForm.timeZone")}
            value={zone}
            isDisabled={fieldsDisabled}
            onChange={setZone}
            hasSearch
            searchPlaceholder={tr("languageRegionForm.searchTimeZones")}
            options={zones.map((value) => ({ value, label: value.replaceAll("_", " ") }))}
            width="100%"
          />
        </VStack>
        <Switch
          label={tr(reminder ? "tasks.reminderEnabled" : "tasks.triggerEnabled")}
          value={enabled}
          onChange={(next) => { if (!locked || !next) setEnabled(next); }}
          isDisabled={fieldsDisabled || (locked && !enabled)}
          labelPosition="start"
          labelSpacing="spread"
          width="100%"
        />
        <small className="field-caption">{tr(reminder ? "tasks.reminderKeepsZone" : "tasks.triggerKeepsZone")}</small>
        </VStack>
        {!!error && <ErrorNotice error={error} />}
      </> : <>
        <VStack gap={2}>
          <b>{existing?.title}</b>
          <p>{existing?.goal}</p>
          {existing?.author && <small className="muted">{tr("tasks.createdBy", { name: existing.author.name })}</small>}
        </VStack>
        {existing && <p className="muted">{[
          tr(repeatLabels[existing.schedule.frequency]), existing.schedule.time,
          ...existing.schedule.weekdays.map((day) => weekdays[day - 1]),
        ].filter(Boolean).join(" · ")}</p>}
        <p className="muted">{tr("tasks.triggerManagedByAuthor")}</p>
      </>}
      {locked && <GroupWorkNotice />}
      {existing && (
        <>
          <VStack gap={1}>
            <h2>{tr(existing.action === "notify" ? "tasks.nextReminder" : "tasks.nextRun")}</h2>
            <p>{nextSchedule(existing)} · {existing.schedule.timeZone}</p>
          </VStack>
          <RunHistory task={existing} />
          {editable && <Confirm
            label={tr(existing.action === "notify" ? "tasks.deleteReminder" : "tasks.deleteTrigger")}
            title={tr(existing.action === "notify" ? "tasks.deleteThisReminder" : "tasks.deleteThisTrigger")}
            isDisabled={fieldsDisabled}
            description={
              existing.action === "notify"
                ? tr("tasks.futureRemindersWillStop")
                : tr("tasks.futureRunsWillStopExisting")
            }
            action={async () => {
              await api.mutate(
                `/scheduled-tasks/${existing.id}`,
                { revision: original?.revision ?? existing.revision },
                "DELETE",
              );
              saved();
            }}
          />}
        </>
      )}
    </VStack>
    </>
  );
}
function RunHistory({ task }: { task: ScheduledTask }) {
  const { api } = useSession();
  const navigate = useNavigate();
  const q = useInfiniteQuery({
    queryKey: ["runs", task.id],
    initialPageParam: "",
    queryFn: ({ pageParam, signal }) =>
      api.get<{ runs: ScheduledRun[]; nextCursor: string | null }>(
        `/scheduled-tasks/${task.id}/runs${pageParam ? `?before=${encodeURIComponent(pageParam)}` : ""}`,
        signal,
      ),
    getNextPageParam: (p) => p.nextCursor || undefined,
  });
  const runs = q.data?.pages.flatMap((page) => page.runs) ?? [];
  return (
    <VStack gap={3}>
      <h2>{tr(task.action === "notify" ? "tasks.reminderHistory" : "tasks.runHistory")}</h2>
      {q.error && <ErrorNotice error={q.error}
        retry={() => void (q.isFetchNextPageError ? q.fetchNextPage() : q.refetch())} />}
      {q.isPending && !q.isPaused ? (
        <Loading />
      ) : runs.length ? (
        runs.map((r) => (
          <HStack className="list-row" key={r.id} hAlign="between">
            <VStack>
              <p>{scheduleDate(r.scheduledAt, task.schedule.timeZone)}</p>
              <small>
                {r.status === "skipped_overlap"
                  ? tr("tasks.skippedPreviousRunStillWorking")
                  : r.status === "missed"
                  ? tr(task.action === "notify" ? "tasks.missedReminder" : "tasks.missedRun")
                  : r.status === "notified"
                    ? tr("tasks.reminderSent")
                    : tr("tasks.runState", { status: r.status, fallback: humanStatus(r.status) })}
              </small>
            </VStack>
            {r.taskId && (
              <HStack gap={2} vAlign="center">
                <Button
                  label={tr("outgoingMessages.openTask")}
                  onClick={() => navigate(`/tasks/${r.taskId}`)}
                />
              </HStack>
            )}
          </HStack>
        ))
      ) : q.data && (
        <p>{task.action === "notify" ? tr("tasks.noRemindersYet") : tr("tasks.noRunsYet")}</p>
      )}
      {q.hasNextPage && (
        <Button
          label={tr("tasks.loadEarlierRuns")}
          isLoading={q.isFetchingNextPage}
          onClick={() => void q.fetchNextPage()}
        />
      )}
    </VStack>
  );
}
