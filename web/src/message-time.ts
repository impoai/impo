import { interfaceDate, interfaceLanguage, interfaceTime, t } from "./i18n/runtime";

const deviceTimeZone = () => new Intl.DateTimeFormat().resolvedOptions().timeZone;

export function messageDate(createdAt: unknown) {
  if (typeof createdAt !== "string") return undefined;
  // API timestamps are instants, not locale-dependent dates. Date's permissive
  // parser otherwise invents midnight for date-only values and rolls Feb 30 over.
  const parts =
    /^(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2}):(\d{2})(?:\.\d+)?(?:Z|[+-]\d{2}:\d{2})$/.exec(
      createdAt,
    );
  if (!parts) return undefined;
  const [year, month, day, hour, minute, second] = parts.slice(1).map(Number);
  const leap = year % 4 === 0 && (year % 100 !== 0 || year % 400 === 0);
  const days = [31, leap ? 29 : 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31];
  if (
    month < 1 ||
    month > 12 ||
    day < 1 ||
    day > days[month - 1] ||
    hour > 23 ||
    minute > 59 ||
    second > 59
  )
    return undefined;
  const date = new Date(createdAt);
  return Number.isNaN(date.getTime()) ? undefined : date;
}

/** Calendar grouping follows the reader's local time, including DST boundaries. */
export function messageDay(
  createdAt: string | null | undefined,
  now = new Date(),
) {
  const date = messageDate(createdAt);
  if (!date) return undefined;
  const key = (d: Date) =>
    `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, "0")}-${String(d.getDate()).padStart(2, "0")}`;
  const day = key(date);
  const yesterday = new Date(
    now.getFullYear(),
    now.getMonth(),
    now.getDate() - 1,
  );
  return {
    key: day,
    label:
      day === key(now)
        ? t("messageTime.today")
        : day === key(yesterday)
          ? t("messageTime.yesterday")
          : interfaceDate(date, { month: "short", day: "numeric", year: "numeric", timeZone: deviceTimeZone() }),
  };
}

export type HourCycle = "h11" | "h12" | "h23" | "h24";

const localDayNumber = (date: Date) =>
  Date.UTC(date.getFullYear(), date.getMonth(), date.getDate()) / 86_400_000;

function timeLabel(date: Date, daysAgo: number, thisYear: number, hourCycle: "h12" | "h23", timeZone: string) {
  const time = interfaceTime(date, { hour: "numeric", minute: "2-digit", hourCycle, timeZone });
  if (daysAgo <= 0) return time;
  if (daysAgo === 1) return t("messageTime.yesterdayTime", { time });
  if (daysAgo <= 6)
    return t("messageTime.weekday", { day: interfaceDate(date, { weekday: "long", timeZone }), time });
  const day = interfaceDate(date, {
    month: "numeric",
    day: "numeric",
    timeZone,
    ...(date.getFullYear() !== thisYear ? { year: "numeric" } : {}),
  });
  return t("common.timeAndDate", { date: day, time });
}

export function messageTimeLabels(
  messages: readonly { createdAt?: string | null }[],
  now: Date,
  hourCycle: HourCycle,
): (string | undefined)[] {
  const today = localDayNumber(now);
  const thisYear = now.getFullYear();
  const timeZone = deviceTimeZone();
  const displayCycle = hourCycle === "h11" || hourCycle === "h12" ? "h12" : "h23";
  let labelAt = 0;
  let labelDay: number | undefined;
  return messages.map((message) => {
    const date = messageDate(message.createdAt);
    if (!date) return undefined;
    const at = date.getTime();
    const day = localDayNumber(date);
    if (day === labelDay && at - labelAt < 300_000) return undefined;
    labelAt = at;
    labelDay = day;
    return timeLabel(date, today - day, thisYear, displayCycle, timeZone);
  });
}

/** Calendar arithmetic, rather than 24 hours, handles both DST transitions. */
export function nextLocalMidnight(now: Date) {
  return new Date(now.getFullYear(), now.getMonth(), now.getDate() + 1);
}

export type MessageCalendar = { now: Date; hourCycle: HourCycle; revision: string };

export function localCalendar(now = new Date()): MessageCalendar {
  const { timeZone, hourCycle = "h23" } = new Intl.DateTimeFormat(undefined, {
    hour: "numeric",
  }).resolvedOptions();
  return {
    now,
    hourCycle,
    revision: [
      now.getFullYear(),
      now.getMonth(),
      now.getDate(),
      now.getTimezoneOffset(),
      timeZone,
      hourCycle,
      interfaceLanguage(),
    ].join(":"),
  };
}
