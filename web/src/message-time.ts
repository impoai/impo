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

// en-US short dates ("Sep 30, 2026") from local fields: a list renders every row's
// separator per update, and an Intl.DateTimeFormat per call costs more than the row.
const months = ["Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"];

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
        ? "Today"
        : day === key(yesterday)
          ? "Yesterday"
          : `${months[date.getMonth()]} ${date.getDate()}, ${date.getFullYear()}`,
  };
}

/** Unknown timestamps do not break a known day's run or create a date. */
export function messageDaySeparator(
  messages: readonly { createdAt?: string | null }[],
  index: number,
  now = new Date(),
) {
  const day = messageDay(messages[index]?.createdAt, now);
  if (!day) return undefined;
  for (let previous = index - 1; previous >= 0; previous--) {
    const known = messageDay(messages[previous].createdAt, now);
    if (known) return known.key === day.key ? undefined : day;
  }
  return day;
}

/** Calendar arithmetic, rather than 24 hours, handles both DST transitions. */
export function nextLocalMidnight(now: Date) {
  return new Date(now.getFullYear(), now.getMonth(), now.getDate() + 1);
}

export function localCalendarRevision(now: Date) {
  return [
    now.getFullYear(),
    now.getMonth(),
    now.getDate(),
    now.getTimezoneOffset(),
    Intl.DateTimeFormat().resolvedOptions().timeZone,
  ].join(":");
}
