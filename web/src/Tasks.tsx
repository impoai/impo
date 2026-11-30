import { useSpaceLine } from "./FamilyContext";
import { authorLabel, startedBy } from "./family";
import { Fragment, useState } from "react";
import { Link, useNavigate, useSearchParams } from "react-router";
import { useQueryClient, useInfiniteQuery } from "@tanstack/react-query";
import {
  Bell,
  ChevronRight,
  CirclePause,
  Clock3,
  History,
  MessageCircle,
  Plus,
  Search,
  SquarePen,
} from "lucide-react";
import {
  Page,
  VStack,
  HStack,
  Button,
  Empty,
  Loading,
  ErrorNotice,
  Dialog,
  DialogHeader,
  DialogBody,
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
  dateTime,
  humanStatus,
} from "./ui";
import { useSession, useApiQuery } from "./session";
import { useConversationPages, useLoadMore } from "./SidebarConversations";
import type {
  ScheduledTask,
  ScheduledRun,
  Schedule,
  ScheduleAction,
} from "./api/types";
import { messageDate, messageDay } from "./message-time";
import { TaskUnreadMark } from "./read-state";

export default function Tasks({ triggers = false }: { triggers?: boolean }) {
  const space = useSpaceLine();
  const { pages: tasks, gadgets, conversations } = useConversationPages(!triggers);
  const more = useLoadMore(() => {
    if (tasks.hasNextPage && !tasks.isFetchingNextPage && !tasks.isError)
      void tasks.fetchNextPage();
  }, tasks.data?.pages.length ?? 0);
  const schedules = useApiQuery<{ schedules: ScheduledTask[] }>(
    "/scheduled-tasks",
    triggers,
  );
  const [params, setParams] = useSearchParams();
  const editing = triggers ? params.get("edit") : null;
  const cache = useQueryClient();
  const [search, setSearch] = useState("");
  const refresh = () =>
    cache.invalidateQueries({ queryKey: ["/scheduled-tasks"] });
  const close = () => setParams({});
  if (editing) {
    const existing = schedules.data?.schedules.find((t) => t.id === editing);
    if (editing !== "new" && !existing)
      return (
        <Page title="Edit trigger" onBack={close}>
          {schedules.isPending ? (
            <Loading />
          ) : (
            <ErrorNotice
              error={schedules.error ?? "This trigger is no longer available."}
              retry={() => void schedules.refetch()}
            />
          )}
        </Page>
      );
    return (
      <ScheduleEditor
        key={editing}
        task={existing ?? "new"}
        close={close}
        saved={async () => {
          await refresh();
          close();
        }}
      />
    );
  }
  if (triggers)
    return (
      <Page
        topTitle="Triggers"
        space={space}
        eyebrow="Triggers"
        title="Make time for what matters"
        description="Choose when a conversation starts, or when Impo reminds you on your phone. Triggers fire even when the app is closed."
      >
        {schedules.isPending ? (
          <Loading />
        ) : schedules.error ? (
          <ErrorNotice
            error={schedules.error}
            retry={() => void schedules.refetch()}
          />
        ) : (
          schedules.data.schedules.length > 0 && (
            <VStack gap={1}>
              {schedules.data.schedules.map((t) => (
                <Row
                  key={t.id}
                  icon={
                    !t.enabled
                      ? CirclePause
                      : t.action === "notify"
                        ? Bell
                        : Clock3
                  }
                  title={t.title}
                  detail={`${t.action === "notify" ? "Reminder · " : ""}${
                    t.enabled
                      ? t.nextRunAt
                        ? `Next: ${dateTime(t.nextRunAt)}`
                        : "Completed"
                      : "Paused"
                  } · ${t.schedule.timeZone}${
                    // contracts/family.md, Authorship: who created it, when someone else did.
                    authorLabel(t.author) ? ` · By ${authorLabel(t.author)}` : ""
                  }`}
                  href={`/triggers?edit=${t.id}`}
                />
              ))}
            </VStack>
          )
        )}
        <Button
          label="New trigger"
          icon={<Plus />}
          variant="primary"
          width="100%"
          onClick={() => setParams({ edit: "new" })}
        />
      </Page>
    );
  const query = search.trim().toLowerCase();
  const matching = conversations.filter(
    (t) => !query || t.title.toLowerCase().includes(query),
  );
  return (
    <Page title="Conversations">
      {tasks.isPending || gadgets.isPending ? (
        <Loading />
      ) : tasks.error || (!gadgets.data && gadgets.error) ? (
        <ErrorNotice
          error={tasks.error || gadgets.error}
          retry={() => {
            void tasks.refetch();
            void gadgets.refetch();
          }}
        />
      ) : !conversations.length ? (
        <Empty
          icon={MessageCircle}
          title="Start a conversation to explore something new."
          body=""
        >
          <Button
            label="New conversation"
            icon={<Plus />}
            variant="primary"
            href="/app/tasks/new"
          />
        </Empty>
      ) : (
        <>
          <HStack gap={2} vAlign="end">
            <TextInput
              label="Search conversations"
              value={search}
              onChange={setSearch}
              startIcon={<Search />}
              hasClear
              width="100%"
            />
            <Button
              label="New conversation"
              icon={<SquarePen />}
              isIconOnly
              variant="ghost"
              href="/app/tasks/new"
            />
          </HStack>
          {!matching.length && (
            <p className="muted">No matching conversations</p>
          )}
          <VStack gap={1}>
            {matching.map((t, index) => {
              const at = t.updatedAt || t.createdAt;
              const day = messageDay(at);
              const previous =
                index > 0
                  ? messageDay(
                      matching[index - 1].updatedAt ||
                        matching[index - 1].createdAt,
                    )
                  : undefined;
              const time = messageDate(at)?.toLocaleTimeString(undefined, {
                hour: "numeric",
                minute: "2-digit",
              });
              return (
                <Fragment key={t.taskId}>
                  {day && day.key !== previous?.key && (
                    <p className="eyebrow conversation-day">{day.label}</p>
                  )}
                  <Link className="row task-row" to={`/tasks/${t.taskId}`}>
                    <HStack gap={3} vAlign="center" className="row-inner">
                      {t.scheduleId ? (
                        <Clock3 className="row-icon" strokeWidth={1.5} aria-label="Trigger" />
                      ) : (
                        <MessageCircle className="row-icon" strokeWidth={1.5} />
                      )}
                      <VStack gap={1} className="grow">
                        <h3 className="row-title">{t.title}</h3>
                        <small className="row-detail">
                          {[time, startedBy(t.author)].filter(Boolean).join(" · ")}
                        </small>
                      </VStack>
                      <TaskUnreadMark taskId={t.taskId} />
                      <ChevronRight className="row-chevron" strokeWidth={1.5} />
                    </HStack>
                  </Link>
                </Fragment>
              );
            })}
          </VStack>
          {tasks.isFetchingNextPage && <Loading />}
        </>
      )}
      <div ref={more} aria-hidden className="sidebar-conversations-end" />
      {!(tasks.isPending || gadgets.isPending) && (
        <VStack gap={2}>
          <hr className="rule" />
          <Row title="Triggers" icon={Clock3} href="/triggers" />
        </VStack>
      )}
    </Page>
  );
}

const weekdayNames = ["Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"];
function ScheduleEditor({
  task,
  close,
  saved,
}: {
  task: ScheduledTask | "new";
  close: () => void;
  saved: () => Promise<void>;
}) {
  const existing = task === "new" ? null : task;
  const { api } = useSession();
  const [title, setTitle] = useState(existing?.title || "");
  const [goal, setGoal] = useState(existing?.goal || "");
  const [action, setAction] = useState<ScheduleAction>(
    existing?.action || "run",
  );
  const reminder = action === "notify";
  const [frequency, setFrequency] = useState<Schedule["frequency"]>(
    existing?.schedule.frequency || "daily",
  );
  const [zone, setZone] = useState(
    existing?.schedule.timeZone ||
      Intl.DateTimeFormat().resolvedOptions().timeZone,
  );
  const [time, setTime] = useState(existing?.schedule.time || "09:00");
  const [date, setDate] = useState(
    existing?.schedule.runAt
      ? new Date(
          new Date(existing.schedule.runAt).getTime() -
            new Date(existing.schedule.runAt).getTimezoneOffset() * 60000,
        )
          .toISOString()
          .slice(0, 16)
      : "",
  );
  const [days, setDays] = useState(
    existing?.schedule.weekdays.length
      ? existing.schedule.weekdays
      : [1, 2, 3, 4, 5],
  );
  const [enabled, setEnabled] = useState(existing?.enabled ?? true);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>();
  const [requestId] = useState(() => crypto.randomUUID());
  const [frozen, setFrozen] = useState<unknown>();
  const [runs, setRuns] = useState(false);
  async function save() {
    setBusy(true);
    setError(undefined);
    try {
      if (
        !title.trim() ||
        title.length > 120 ||
        !goal.trim() ||
        goal.length > 4000
      )
        throw new Error(
          `Enter a title (up to 120 characters) and ${reminder ? "reminder" : "instructions"} (up to 4,000).`,
        );
      new Intl.DateTimeFormat("en", { timeZone: zone });
      if (frequency === "once" && (!date || Date.parse(date) <= Date.now()))
        throw new Error("Choose a future date and time.");
      if (frequency === "weekly" && !days.length)
        throw new Error("Choose at least one day.");
      const body = frozen || {
        title: title.trim(),
        goal: goal.trim(),
        action,
        enabled,
        schedule: {
          frequency,
          timeZone: zone,
          runAt: frequency === "once" ? new Date(date).toISOString() : null,
          time: frequency === "once" ? null : time,
          weekdays: frequency === "weekly" ? days : [],
        },
        ...(existing
          ? { revision: existing.revision }
          : { clientRequestId: requestId }),
      };
      if (!existing) setFrozen(body);
      await api.mutate(
        existing ? `/scheduled-tasks/${existing.id}` : "/scheduled-tasks",
        body,
        existing ? "PUT" : "POST",
      );
      await saved();
    } catch (e) {
      setError(e);
    } finally {
      setBusy(false);
    }
  }
  return (
    <Page
      topTitle={existing ? "Edit trigger" : "New trigger"}
      eyebrow={existing ? "Edit trigger" : undefined}
      title={existing ? existing.title : "New trigger"}
      onBack={() => !busy && close()}
    >
      <VStack gap={2}>
        <SegmentedControl
          label="When it fires"
          value={action}
          onChange={(v) => setAction(v as ScheduleAction)}
          layout="fill"
          isDisabled={!!frozen}
        >
          <SegmentedControlItem value="run" label="Start a conversation" />
          <SegmentedControlItem value="notify" label="Remind me" />
        </SegmentedControl>
        <small className="field-caption">
          {reminder
            ? "Impo sends this reminder to your phones at the chosen time. Nothing runs."
            : "Impo carries out your instructions at the chosen time."}
        </small>
      </VStack>
      <TextInput
        label="Title"
        value={title}
        onChange={setTitle}
        isDisabled={!!frozen}
        width="100%"
      />
      <TextArea
        label={reminder ? "Reminder" : "Instructions"}
        description={
          reminder
            ? "The notification shows the title and this text."
            : "Include the details each run will need. Each result gets its own conversation."
        }
        rows={3}
        value={goal}
        onChange={setGoal}
        isDisabled={!!frozen}
        width="100%"
      />
      <Select
        label="Repeat"
        value={frequency}
        onChange={(v) => setFrequency(v as Schedule["frequency"])}
        width="100%"
        options={[
          { value: "once", label: "Once" },
          { value: "daily", label: "Every day" },
          { value: "weekly", label: "Every week" },
        ]}
      />
      {frequency === "weekly" && (
        <VStack gap={2}>
          <small className="field-caption">Repeat on</small>
          <HStack gap={2} wrap="wrap" role="group" aria-label="Repeat on">
            {weekdayNames.map((name, i) => {
              const on = days.includes(i + 1);
              return (
                <Button
                  key={name}
                  label={name}
                  aria-pressed={on}
                  variant={on ? "primary" : "secondary"}
                  isDisabled={!!frozen}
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
            label={reminder ? "Remind at" : "Run at"}
            value={date}
            onChange={setDate}
            width="100%"
          />
        ) : (
          <TimeInput
            label="Time"
            value={time}
            onChange={setTime}
            width="100%"
          />
        )}
        <TextInput
          label="Time zone"
          value={zone}
          onChange={setZone}
          description="An IANA time zone, for example America/Los_Angeles."
          width="100%"
        />
      </VStack>
      <Switch
        label="Trigger enabled"
        value={enabled}
        onChange={setEnabled}
        isDisabled={!!frozen}
        labelPosition="start"
        labelSpacing="spread"
        width="100%"
      />
      {!!error && <ErrorNotice error={error} />}
      <Button
        label={frozen ? "Retry save" : "Save"}
        variant="primary"
        width="100%"
        isLoading={busy}
        onClick={() => void save()}
      />
      {existing && (
        <>
          <Row
            title={existing.action === "notify" ? "Reminder history" : "Run history"}
            icon={History}
            onClick={() => setRuns(true)}
          />
          <Confirm
            label="Delete trigger"
            title="Delete this trigger?"
            description={
              existing.action === "notify"
                ? "Future reminders will stop."
                : "Future runs will stop. Existing results will stay in Conversations."
            }
            action={async () => {
              await api.mutate(
                `/scheduled-tasks/${existing.id}`,
                { revision: existing.revision },
                "DELETE",
              );
              await saved();
            }}
          />
          {runs && <RunHistory task={existing} close={() => setRuns(false)} />}
        </>
      )}
    </Page>
  );
}
function RunHistory({
  task,
  close,
}: {
  task: ScheduledTask;
  close: () => void;
}) {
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
  return (
    <Dialog isOpen onOpenChange={(v) => !v && close()} width={600}>
      <DialogHeader
        title={`${task.action === "notify" ? "Reminders" : "Runs"} · ${task.title}`}
        onOpenChange={(v) => !v && close()}
      />
      <DialogBody gap={3}>
        {q.isPending ? (
          <Loading />
        ) : q.error ? (
          <ErrorNotice error={q.error} retry={() => void q.refetch()} />
        ) : q.data.pages.flatMap((p) => p.runs).length ? (
          q.data.pages
            .flatMap((p) => p.runs)
            .map((r) => (
              <HStack className="list-row" key={r.id} hAlign="between">
                <VStack>
                  <p>{dateTime(r.scheduledAt)}</p>
                  <small>
                    {r.status === "skipped_overlap"
                      ? "Skipped — previous run still working"
                      : r.status === "notified"
                        ? "Reminder sent"
                        : humanStatus(r.status)}
                  </small>
                </VStack>
                {r.taskId && (
                  <HStack gap={2} vAlign="center">
                    <TaskUnreadMark taskId={r.taskId} />
                    <Button
                      label="Open conversation"
                      onClick={() => navigate(`/tasks/${r.taskId}`)}
                    />
                  </HStack>
                )}
              </HStack>
            ))
        ) : (
          <p>{task.action === "notify" ? "No reminders yet" : "No runs yet"}</p>
        )}
        {q.hasNextPage && (
          <Button
            label="Load earlier runs"
            isLoading={q.isFetchingNextPage}
            onClick={() => void q.fetchNextPage()}
          />
        )}
      </DialogBody>
    </Dialog>
  );
}
