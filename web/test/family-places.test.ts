import test from "node:test";
import assert from "node:assert/strict";
import { createElement } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import ReactMarkdown from "react-markdown";
import remarkGfm from "remark-gfm";
import remarkMath from "remark-math";
import { ImpoClient } from "../src/api/client.ts";
import { markdownURL, remarkReplyParts, replyLinksAsLabels } from "../src/reply-parts.ts";
import {
  ago,
  canRemoveSharedPhoto,
  circleRing,
  distance,
  familyLibraryPhotos,
  familyLocations,
  familyTrail,
  fitBounds,
  focusBounds,
  inLinkOrder,
  isFamilyLinkAddress,
  keptMember,
  located,
  memberDetail,
  parseFamilyLink,
  parsePhotosLink,
  parseTrailLink,
  photoBounds,
  photoCaption,
  photoPeople,
  photosOf,
  photosSummary,
  setLocationSharing,
  reportGroupLocation,
  removeSharedPhoto,
  sharingLine,
  trailNote,
  trailStops,
  trailSummary,
  gadgetStatus,
  type FamilyLibraryPhoto,
  type FamilyMemberLocation,
  type FamilyTrail,
} from "../src/family-places.ts";

const MEMBER = "6f1c2d3e-4b5a-4c7d-8e9f-0a1b2c3d4e5f";
const P1 = "11111111-2222-4333-8444-555555555555";
const P2 = "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee";
const now = Date.parse("2026-11-18T12:00:00Z");
const person = (userId: string, name: string, self = false) => ({ userId, name, imageUrl: null, self });
const mia = person("u-mia", "Mia", true), leo = person("u-leo", "Leo");

test("only the reader's chosen photos can be removed from a Group", async () => {
  assert.equal(canRemoveSharedPhoto({ person: mia }, "chosen"), true);
  assert.equal(canRemoveSharedPhoto({ person: leo }, "chosen"), false);
  assert.equal(canRemoveSharedPhoto({ person: mia }, "recent"), false);
  assert.equal(canRemoveSharedPhoto({ person: mia }), false);

  const api = new ImpoClient("alice", async () => "session", async (url, options) => {
    assert.equal(url, `/api/v1/family/library/${P1}`);
    assert.equal(options?.method, "DELETE");
    assert.equal(new Headers(options?.headers).get("Impo-Owner"), "group");
    return Response.json({ removed: 1 });
  }).forOwner("group");
  assert.deepEqual(await removeSharedPhoto(api, P1), { removed: 1 });
});

test("how long ago a point was measured follows iOS FamilyGeo.ago", () => {
  const at = (seconds: number) => new Date(now - seconds * 1000).toISOString();
  assert.equal(ago(at(0), now), "Now");
  assert.equal(ago(at(59), now), "Now");
  assert.equal(ago(at(60), now), "1 min ago");
  assert.equal(ago(at(4 * 60 + 59), now), "4 min ago");
  assert.equal(ago(at(3599), now), "59 min ago");
  assert.equal(ago(at(3600), now), "1 h ago");
  assert.equal(ago(at(23 * 3600), now), "23 h ago");
  assert.equal(ago(at(86_400), now), "Yesterday");
  assert.equal(ago(at(2 * 86_400), now), "2 days ago");
  assert.equal(ago(at(9 * 86_400 + 5), now), "9 days ago");
  // A point measured a little ahead of this computer's clock is "Now", never negative.
  assert.equal(ago(new Date(now + 30_000).toISOString(), now), "Now");
  assert.equal(ago("2026-11-18T19:58:00+08:00", now), "2 min ago");
  assert.equal(ago("yesterday", now), undefined);
  assert.equal(ago("2026-11-18", now), undefined);
});

test("a trail link carries a member UUID and a range, sent again in UTC", () => {
  assert.deepEqual(
    parseTrailLink(`ai.impo://family/trail/${MEMBER.toUpperCase()}?from=2026-11-18T15:00:00+08:00&to=2026-11-18T17:00:00%2B08:00`),
    { member: MEMBER, from: "2026-11-18T07:00:00.000Z", to: "2026-11-18T09:00:00.000Z" },
  );
  // Scheme and host in any case; the query in any order; fractional seconds and Z.
  assert.deepEqual(
    parseTrailLink(`AI.IMPO://Family/trail/${MEMBER}?to=2026-11-18T09:00:00.5Z&from=2026-11-18T07:00:00Z`),
    { member: MEMBER, from: "2026-11-18T07:00:00.000Z", to: "2026-11-18T09:00:00.500Z" },
  );
  for (const address of [
    `ai.impo://family/trail/not-a-uuid?from=2026-11-18T07:00:00Z&to=2026-11-18T09:00:00Z`,
    `ai.impo://family/trail/${MEMBER}`,
    `ai.impo://family/trail/${MEMBER}?from=2026-11-18T07:00:00Z`,
    `ai.impo://family/trail/${MEMBER}?from=2026-11-18T09:00:00Z&to=2026-11-18T07:00:00Z`,
    `ai.impo://family/trail/${MEMBER}?from=2026-11-18T07:00:00Z&to=2026-11-18T07:00:00Z`,
    `ai.impo://family/trail/${MEMBER}?from=2026-11-18&to=2026-11-19`,
    `ai.impo://family/trail/${MEMBER}/extra?from=2026-11-18T07:00:00Z&to=2026-11-18T09:00:00Z`,
    `ai.impo://family/photos/${P1}?from=2026-11-18T07:00:00Z&to=2026-11-18T09:00:00Z`,
    `https://impo.ai/family/trail/${MEMBER}?from=2026-11-18T07:00:00Z&to=2026-11-18T09:00:00Z`,
  ])
    assert.equal(parseTrailLink(address), undefined, address);
});

test("a Family photo link carries 1–12 photo UUIDs in order, repeats dropped", () => {
  assert.deepEqual(parsePhotosLink(`ai.impo://family/photos/${P2.toUpperCase()},${P1},${P2}`), { ids: [P2, P1] });
  assert.deepEqual(parsePhotosLink(`ai.impo://family/photos/${P1},`), { ids: [P1] });
  const twelve = Array.from({ length: 12 }, (_, i) => `00000000-0000-4000-8000-${String(i).padStart(12, "0")}`);
  assert.equal(parsePhotosLink(`ai.impo://family/photos/${twelve.join(",")}`)?.ids.length, 12);
  for (const address of [
    `ai.impo://family/photos/${[...twelve, P1].join(",")}`,
    `ai.impo://family/photos/${P1},nope`,
    `ai.impo://family/photos/`,
    `ai.impo://family/photos/${P1}?x=1`,
    `ai.impo://photos/${P1}`,
  ])
    assert.equal(parsePhotosLink(address), undefined, address);
  assert.equal(parseFamilyLink(`ai.impo://family/photos/${P1}`)?.kind, "photos");
  assert.equal(parseFamilyLink(`ai.impo://family/trail/${MEMBER}?from=2026-11-18T07:00:00Z&to=2026-11-18T09:00:00Z`)?.kind, "trail");
  assert.equal(parseFamilyLink(42), undefined);
  assert.equal(isFamilyLinkAddress(" ai.impo://family/trail/x"), true);
  assert.equal(isFamilyLinkAddress("ai.impo://reply"), false);
});

const render = (text: string) =>
  renderToStaticMarkup(
    createElement(ReactMarkdown, { remarkPlugins: [remarkGfm, remarkMath, remarkReplyParts], urlTransform: markdownURL, children: text }),
  );
const cards = (html: string) => [...html.matchAll(/data-family-link="([^"]*)" data-family-label="([^"]*)"/g)].map((m) => m[2]);
const trailURL = `ai.impo://family/trail/${MEMBER}?from=2026-11-18T07:00:00Z&to=2026-11-18T09:00:00Z`;

test("a trail or photo link alone on its line, or as a bullet, becomes a card; one in a sentence stays its label", () => {
  assert.deepEqual(cards(render(`Leo walked home.\n\n[Leo, 3–5 pm](${trailURL})\n\nThen he stayed in.`)), ["Leo, 3–5 pm"]);
  assert.deepEqual(cards(render(`- [Park photos](ai.impo://family/photos/${P1},${P2})\n- [Leo](${trailURL})`)), ["Park photos", "Leo"]);
  assert.deepEqual(cards(render(`- Morning\n  - [Leo](${trailURL})`)), ["Leo"]);
  for (const text of [
    `See [Leo's route](${trailURL}) for details.`,
    `1. [Leo](${trailURL})`,
    `> [Leo](${trailURL})`,
    `[Leo](ai.impo://family/trail/${MEMBER})`,
    `[](${trailURL})`,
  ])
    assert.deepEqual(cards(render(text)), [], text);
  // A link in a sentence keeps its address out of reach: the renderer shows only the label.
  assert.match(render(`See [Leo's route](${trailURL}).`), /href="ai\.impo:\/\/family\/trail\//);
});

test("copy and share keep a trail or photo link's label and drop the address", () => {
  assert.equal(
    replyLinksAsLabels(`Here:\n\n[Leo, 3–5 pm](${trailURL})\n\n- [3 photos](ai.impo://family/photos/${P1},${P2})\n\`[x](${trailURL})\``),
    `Here:\n\nLeo, 3–5 pm\n\n- 3 photos\n\`[x](${trailURL})\``,
  );
});

test("bounds hold every point with a margin and at least the least size", () => {
  const [[west, south], [east, north]] = fitBounds([[116.39, 39.9], [116.41, 39.92]])!;
  assert.ok(west < 116.39 && east > 116.41 && south < 39.9 && north > 39.92);
  assert.ok(Math.abs((east - west) - 0.02 * 1.4) < 1e-9);
  // One point: a square of at least `least` metres around it.
  const [[w1, s1], [e1, n1]] = fitBounds([[2.35, 48.85]], 1500)!;
  assert.ok(Math.abs(distance([w1, 48.85], [e1, 48.85]) - 1500) < 5);
  assert.ok(Math.abs(distance([2.35, s1], [2.35, n1]) - 1500) < 5);
  assert.equal(fitBounds([]), undefined);
  const focus = focusBounds({ latitude: 48.85, longitude: 2.35, accuracy: 400, at: "", place: null });
  assert.ok(Math.abs(distance([2.35, focus[0][1]], [2.35, focus[1][1]]) - 1600) < 5);
  // Room above the northernmost photo for the photo standing on it.
  const photo = photoBounds([[2.35, 48.85]])!, plain = fitBounds([[2.35, 48.85]], 1500)!;
  assert.ok(photo[1][1] - plain[1][1] > plain[0][1] - photo[0][1]);
  const ring = circleRing([2.35, 48.85], 100);
  assert.deepEqual(ring[0], ring.at(-1));
  for (const point of ring) assert.ok(Math.abs(distance([2.35, 48.85], point) - 100) < 1);
});

const location = (minutesAgo: number, place: string | null = "Home") => ({
  latitude: 39.9, longitude: 116.4, accuracy: 10, at: new Date(now - minutesAgo * 60_000).toISOString(), place,
});

test("a member row says where and how long ago; the reader's time goes with the place", () => {
  const rows: FamilyMemberLocation[] = [
    { person: mia, role: "owner", sharing: true, location: location(4) },
    { person: leo, role: "member", sharing: true, location: location(120, null) },
    { person: person("u-kai", "Kai"), role: "member", sharing: false, location: null },
    { person: person("u-ana", "Ana"), role: "member", sharing: true, location: null },
  ];
  assert.deepEqual(rows.map((row) => memberDetail(row, now)), [
    { line: "Home · 4 min ago" },
    { line: "On the map", trailing: "2 h ago" },
    { line: "Not sharing location", trailing: undefined },
    { line: "No location yet", trailing: undefined },
  ]);
  assert.deepEqual(located(rows).map((row) => row.person.name), ["Mia", "Leo"]);
});

const trail = (points: [string | null, number][], extra: Partial<FamilyTrail> = {}): FamilyTrail => ({
  person: leo, sharing: true, from: "", to: "", truncated: false,
  points: points.map(([place, minute]) => ({ latitude: 39.9, longitude: 116.4, accuracy: 10, at: new Date(Date.UTC(2026, 10, 18, 7, minute)).toISOString(), place })),
  ...extra,
});

test("a trail's stops, summary and notes follow iOS FamilyTrailCard", () => {
  const walk = trail([["School", 0], [null, 5], ["School", 10], ["Park", 30], ["Home", 50], ["Home", 55]]);
  assert.deepEqual(trailStops(walk).map((stop) => [stop.place, (stop.end - stop.start) / 60_000]), [["School", 10], ["Park", 0], ["Home", 5]]);
  assert.match(trailSummary(walk, "en-US"), /^School → Home · /);
  assert.match(trailSummary(trail([["Home", 0], ["Home", 9]], { truncated: true }), "en-US"), /^Home · .* · first 1,000 points$/);
  assert.equal(trailStops(trail([[null, 0]]))[0].place, "Unknown place");
  assert.equal(trailNote(trail([], { sharing: false })), "Leo doesn't share their location.");
  assert.equal(trailNote(trail([])), "No places were reported in this time.");
  assert.equal(trailNote(walk), undefined);
});

const photo = (id: string, who: typeof mia, takenAt: string | null, at?: [number, number], place: string | null = null): FamilyLibraryPhoto => ({
  id, person: who, takenAt, latitude: at?.[1] ?? null, longitude: at?.[0] ?? null, place,
  thumbnail: { fileId: `upload_${id}`, width: 640, height: 480 },
});

test("shared photos group by member, newest first, and a member who stops sharing falls back to everyone", () => {
  const kai = person("u-kai", "Kai");
  const photos = [
    photo(P1, leo, "2026-11-17T08:00:00Z", [116.4, 39.9], "Olympic Park"),
    photo(P2, mia, "2026-11-15T08:00:00Z"),
    photo("c", leo, null),
    photo("d", kai, "2026-11-16T08:00:00Z"),
  ];
  assert.deepEqual(photoPeople(photos).map((p) => p.name), ["Leo", "Mia", "Kai"]);
  assert.deepEqual(photosOf(photos, "u-leo").map((p) => p.id), [P1, "c"]);
  assert.equal(photosOf(photos, undefined).length, 4);
  assert.equal(keptMember(photos, "u-leo"), "u-leo");
  assert.equal(keptMember(photos, "u-gone"), undefined);
  assert.match(photoCaption(photos[0], "en-US"), /^Leo · Nov 17, 2026.* · Olympic Park$/);
  assert.equal(photoCaption(photos[1], "en-US").startsWith("You · "), true);
  assert.equal(photosSummary(photos, "en-US"), "Shared by Leo, you, and Kai · Nov 15, 2026 – Nov 17, 2026");
  assert.equal(photosSummary([photos[2]], "en-US"), "Shared by Leo");
  // A photo link's answer comes back newest first; the card keeps the model's order and drops the missing.
  assert.deepEqual(inLinkOrder([P2, "gone", P1], [photos[0], photos[1]]).map((p) => p.id), [P2, P1]);
});

test("the sharing card says sharing starts on iPhone, or what the iPhone shares now", () => {
  assert.equal(sharingLine("off", "The Lins").title, "Share your photos with The Lins");
  assert.equal(sharingLine(undefined, "The Lins").detail, "Manage sharing in Impo on your phone.");
  assert.equal(sharingLine("recent", "The Lins").title, "Shared with The Lins");
  assert.equal(sharingLine("year", "The Lins").detail, "Sharing photos from the last year");
  assert.equal(sharingLine("chosen", "The Lins").detail, "Sharing selected photos");
});

/** A client whose requests are answered by `answer`, recording what was asked. */
function client(answer: (path: string, init: RequestInit) => unknown) {
  const asked: { path: string; method: string; body?: string; owner?: string | null }[] = [];
  const fetcher = (async (input: RequestInfo | URL, init: RequestInit = {}) => {
    const path = String(input).replace("/api/v1", "");
    asked.push({ path, method: init.method ?? "GET", body: init.body as string | undefined, owner: new Headers(init.headers).get("Impo-Owner") });
    return new Response(JSON.stringify(answer(path, init)), { status: 200, headers: { "Content-Type": "application/json" } });
  }) as typeof fetch;
  return { api: new ImpoClient("alice", async () => "token", fetcher, "/api/v1", "fam_1"), asked };
}

test("a gadget row says online or offline and no placeholder location", () => {
  assert.equal(gadgetStatus(true), "Online");
  assert.equal(gadgetStatus(false), "Offline");
});

test("the manual location control survives a read with sharing off, while the public point stays hidden", async () => {
  const locationControl = { point: { latitude: 0, longitude: -73.1 } };
  const { api } = client(() => ({ members: [
    { person: mia, role: "owner", sharing: false, locationControl, location: location(4) },
    { person: leo, role: "member", sharing: false },
  ] }));
  const members = await familyLocations(api);
  assert.deepEqual(members[0].locationControl, locationControl);
  assert.equal(members[0].location, null);
  assert.equal(members[1].locationControl, undefined);
});

test("the routes carry the Family, the trail's range and the photo ids; missing sharing stays private", async () => {
  const { api, asked } = client((path) => {
    if (path === "/family/locations") return { members: [{ person: leo, role: "member", location: location(4) }] };
    if (path.startsWith("/family/locations/trail")) return { trail: { person: leo, from: "a", to: "b", points: [location(4)] } };
    if (path === "/family/locations/sharing") return { sharing: false };
    return { photos: [photo(P1, leo, null)] };
  });
  assert.deepEqual(await familyLocations(api), [{ person: leo, role: "member", sharing: false, location: null }]);
  const link = parseTrailLink(`ai.impo://family/trail/${MEMBER}?from=2026-11-18T15:00:00+08:00&to=2026-11-18T17:00:00+08:00`)!;
  const read = await familyTrail(api, link);
  assert.equal(read.sharing, false);
  assert.deepEqual(read.points, []);
  assert.equal(read.truncated, false);
  assert.equal(await setLocationSharing(api, false), false);
  assert.deepEqual((await familyLibraryPhotos(api, [P2, P1])).map((p) => p.id), [P1]);
  assert.deepEqual(asked.map((a) => [a.method, a.path, a.owner]), [
    ["GET", "/family/locations", "fam_1"],
    ["GET", `/family/locations/trail?member=${MEMBER}&from=2026-11-18T07%3A00%3A00.000Z&to=2026-11-18T09%3A00%3A00.000Z`, "fam_1"],
    ["PUT", "/family/locations/sharing", "fam_1"],
    ["GET", `/family/library?ids=${P2},${P1}`, "fam_1"],
  ]);
  assert.equal(asked[2].body, JSON.stringify({ sharing: false }));
});

test("a browser location report uses the active group and sends the measured point", async () => {
  const { api, asked } = client(() => ({ stored: 1 }));
  await reportGroupLocation(api, {
    coords: { latitude: 34, longitude: 114, accuracy: 20 },
    timestamp: Date.parse("2026-12-03T12:00:00Z"),
  } as GeolocationPosition, new AbortController().signal);
  assert.equal(asked[0].owner, "fam_1");
  assert.equal(asked[0].path, "/family/locations");
  assert.equal(asked[0].method, "POST");
  const [{ id, ...point }] = JSON.parse(asked[0].body!).points;
  assert.match(id, /^[a-f0-9-]{36}$/);
  assert.deepEqual(point, { latitude: 34, longitude: 114, accuracy: 20, at: "2026-12-03T12:00:00.000Z" });
});
