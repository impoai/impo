import assert from "node:assert/strict";
import test from "node:test";
import { ImpoClient } from "../src/api/client";
import { familyDayRoute, familyDayStops, familyPlacesToday, familyStaySince, readFamilyDay } from "../src/family-day";
import type { FamilyLocation, FamilyTrail } from "../src/family-places";

const midnight = new Date(2026, 11, 10).getTime();
const minute = 60_000;
const point = (minutes: number, longitude: number, place: string | null, accuracy = 12): FamilyLocation =>
  ({ at: new Date(midnight + minutes * minute).toISOString(), latitude: 0, longitude, place, accuracy });
const trail = (name: string, points: FamilyLocation[], sharing = true): FamilyTrail =>
  ({ person: { userId: name, name, imageUrl: null, self: false }, sharing, points, from: "", to: "", truncated: false });

test("today includes a stay across midnight and skips unnamed stops, pass-through fixes and coarse samples", () => {
  const data = trail("Kai", [
    point(-120, 0.03, "Old appointment"), point(-30, 0, null), point(20, 0, "Home"),
    point(22, 0.01, "Passing through"), point(24, 0.02, "Park"), point(26, 0.05, "Coarse", 501),
    point(45, 0.02, "Park"), point(60, 0.04, null),
  ]);
  assert.deepEqual(familyDayStops(data, midnight + 90 * minute).map(({ place, start, end }) => [
    place, (start - midnight) / minute, (end - midnight) / minute,
  ]), [["Home", -30, 20], ["Park", 24, 45]]);
});

test("the latest named stay and Since agree when earlier fixes were near the latest point", () => {
  const points = [point(5, 0, "Street"), point(12, 0.001, "Street"), point(20, 0.0018, "School")];
  const data = trail("Mia", points);
  assert.equal(familyStaySince(data, points[2]), midnight + 12 * minute);
  assert.equal(familyDayStops(data, midnight + 25 * minute).at(-1)?.start, midnight + 12 * minute);
  const readAhead = { ...data, points: [...points, point(25, 0.02, "Park")] };
  assert.equal(familyStaySince(readAhead, points[2]), midnight + 12 * minute);
});

test("Home groups today's visits by place, keeps the newest first and hides non-sharing trails", () => {
  const now = midnight + 120 * minute;
  const mia = trail("Mia", [point(-20, 0.02, "School"), point(30, 0.02, "School"), point(70, 0, "Home")]);
  const kai = trail("Kai", [point(90, 0.02, "School")]);
  const hidden = trail("Lea", [point(100, 0.05, "Hidden")], false);
  const places = familyPlacesToday([mia, kai, hidden], now);
  assert.deepEqual(places.map(({ name }) => name), ["School", "Home"]);
  assert.deepEqual(places[0].visits.map(({ person }) => person.name), ["Kai", "Mia"]);
  assert.deepEqual(familyDayRoute(mia, now), [[0.02, 0], [0, 0]]);
  assert.deepEqual(familyDayRoute(hidden, now), []);
  assert.deepEqual(familyDayStops(hidden, now), []);
});

test("a truncated member day retries with six hours in the same Group", async () => {
  const starts: number[] = [];
  const signal = new AbortController().signal;
  const now = midnight + 120 * minute;
  const api = new ImpoClient("account", async () => "session", async (url, request) => {
    assert.equal(new Headers(request?.headers).get("Impo-Owner"), "group");
    const query = new URL(url as string, "https://example.test").searchParams;
    assert.equal(query.get("member"), "member");
    assert.equal(Date.parse(query.get("to")!), now + 5 * minute);
    starts.push(Date.parse(query.get("from")!));
    return Response.json({ trail: { ...trail("Mia", []), truncated: starts.length === 1 } });
  }, "/api/v1", "group");
  assert.equal((await readFamilyDay(api, "member", signal, now)).truncated, false);
  assert.deepEqual(starts, [now - 24 * 60 * minute, now - 6 * 60 * minute]);
});
