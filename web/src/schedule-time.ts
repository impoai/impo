const minute = 60_000;
const day = 24 * 60 * minute;

function wallClockFormatter(timeZone: string) {
  return new Intl.DateTimeFormat("en-CA", {
    timeZone, calendar: "iso8601", numberingSystem: "latn", hourCycle: "h23",
    year: "numeric", month: "2-digit", day: "2-digit", hour: "2-digit", minute: "2-digit",
  });
}

function clockFields(formatter: Intl.DateTimeFormat, time: number) {
  const fields = Object.fromEntries(formatter.formatToParts(time).map(({ type, value }) => [type, value]));
  return `${fields.year}-${fields.month}-${fields.day}T${fields.hour}:${fields.minute}`;
}

export function scheduleWallTime(instant: string, timeZone: string) {
  const time = Date.parse(instant);
  return Number.isFinite(time) ? clockFields(wallClockFormatter(timeZone), time) : "";
}

export function scheduleInstant(value: string, timeZone: string) {
  if (!/^\d{4}-\d\d-\d\dT\d\d:\d\d(?::\d\d)?$/.test(value)) return;
  const parsed = Date.parse(value + "Z");
  if (!Number.isFinite(parsed) || new Date(parsed).toISOString().slice(0, value.length) !== value) return;
  const wall = Math.floor(parsed / minute) * minute;
  const formatter = wallClockFormatter(timeZone);
  const clock = (time: number) => Date.parse(clockFields(formatter, time) + "Z");
  const offsets = new Set([wall - day, wall, wall + day].map((time) => clock(time) - time));
  const candidates = [...offsets].map((offset) => wall - offset).sort((a, b) => a - b);
  const instant = candidates.find((time) => clock(time) === wall) ?? candidates.find((time) => clock(time) > wall);
  return instant === undefined ? undefined : new Date(instant + parsed - wall).toISOString();
}
