import type { ImpoClient } from "./api/client";
import type { FamilyPerson } from "./family";
import { distance, familyTrail, lngLat, parseTime, type FamilyLocation, type FamilyTrail } from "./family-places";

const minute = 60_000;
const hour = 60 * minute;
const samePlace = (first: FamilyLocation, next: FamilyLocation) =>
  distance(lngLat(first), lngLat(next)) <= Math.max(150, first.accuracy + next.accuracy);

export async function readFamilyDay(api: ImpoClient, member: string, signal: AbortSignal, now = Date.now()) {
  const range = (hours: number) => ({ member, from: new Date(now - hours * hour).toISOString(), to: new Date(now + 5 * minute).toISOString() });
  const trail = await familyTrail(api, range(24), signal);
  return trail.truncated ? familyTrail(api, range(6), signal) : trail;
}

type TimedPoint = { point: FamilyLocation; at: number };
export type FamilyDayStop = { place: string; start: number; end: number; location: FamilyLocation };
type Visit = { person: FamilyPerson; start: number; end: number };

function timedPoints(points: FamilyLocation[]) {
  return points.flatMap((point): TimedPoint[] => {
    const at = parseTime(point.at);
    return at !== undefined && point.accuracy <= 500 ? [{ point, at }] : [];
  });
}

function arrival(points: TimedPoint[], latest: TimedPoint) {
  let since = latest.at;
  for (let i = points.length - 1; i >= 0; i--) {
    const point = points[i];
    if (!samePlace(point.point, latest.point)) break;
    since = point.at;
  }
  return since;
}

function locationStops(points: TimedPoint[]) {
  const runs: TimedPoint[][] = [];
  for (const point of points) {
    const run = runs.at(-1);
    if (run && samePlace(run[0].point, point.point)) run.push(point);
    else runs.push([point]);
  }
  const stops: FamilyDayStop[] = [];
  for (const [index, run] of runs.entries()) {
    const first = run[0], last = run.at(-1)!;
    const place = run.find(({ point }) => point.place?.trim())?.point.place;
    if (!place) continue;
    const before = runs[index - 1]?.at(-1), after = runs[index + 1]?.[0];
    if (run.length === 1 && before && after && first.at - before.at < 3 * minute && after.at - first.at < 3 * minute) continue;
    const lastStop = stops.at(-1);
    if (lastStop?.place === place) lastStop.end = last.at;
    else stops.push({ place, start: first.at, end: last.at, location: first.point });
  }
  const latest = points.at(-1), last = stops.at(-1);
  if (!latest || !last || last.end !== latest.at) return stops;
  const start = arrival(points, latest);
  if (start >= last.start) return stops;
  stops.pop();
  const kept = stops.filter((stop) => stop.start < start).map((stop) => ({ ...stop, end: Math.min(stop.end, start) }));
  const previous = kept.at(-1);
  if (previous?.place === last.place) previous.end = last.end;
  else kept.push({ ...last, start });
  return kept;
}

function startOfDay(now: number) {
  return new Date(now).setHours(0, 0, 0, 0);
}

export function familyDayStops(trail: FamilyTrail | undefined, now: number) {
  const today = startOfDay(now);
  return trail?.sharing ? locationStops(timedPoints(trail.points)).filter((stop) => stop.end >= today) : [];
}

export function familyStaySince(trail: FamilyTrail | undefined, latest: FamilyLocation) {
  const at = parseTime(latest.at);
  if (at === undefined) return;
  const points = timedPoints((trail?.sharing ? trail.points : []).filter((point) => (parseTime(point.at) ?? Infinity) < at));
  const last = locationStops([...points, ...timedPoints([latest])]).at(-1);
  return last?.end === at ? last.start : arrival(points, { point: latest, at });
}

export function familyDayRoute(trail: FamilyTrail | undefined, now: number) {
  if (!trail?.sharing) return [];
  const start = startOfDay(now);
  const today = trail.points.filter((point) => (parseTime(point.at) ?? 0) >= start);
  return (today.length > 1 ? today : trail.points).map(lngLat);
}

export function familyPlacesToday(trails: FamilyTrail[], now: number) {
  const places = new Map<string, { name: string; location: FamilyLocation; visits: Visit[] }>();
  for (const trail of trails) {
    for (const stop of familyDayStops(trail, now)) {
      const place = places.get(stop.place) ?? { name: stop.place, location: stop.location, visits: [] };
      place.visits.push({ person: trail.person, start: stop.start, end: stop.end });
      places.set(stop.place, place);
    }
  }
  for (const { visits } of places.values()) visits.sort((a, b) => b.end - a.end);
  return [...places.values()].sort((a, b) => b.visits[0].end - a.visits[0].end);
}
