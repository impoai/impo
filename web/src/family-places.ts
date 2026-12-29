import { t, interfaceLanguage } from "./i18n/runtime";
import type { ImpoClient } from "./api/client";
import type { Family, FamilyPerson, FamilyRole } from "./family";

// A Family's places and shared photos on Web and Desktop (contracts/family-everyday.md, Map and Shared photos;
// contracts/reply-parts.md, Trail links and Family photo links). The rules and copy follow iOS
// (FamilyLocations.swift, FamilyLibrary.swift, FamilyMapView.swift, FamilyTrailCard.swift, FamilySharedPhotos.swift).

/** A point a phone measured, in WGS-84. */
export interface FamilyLocation {
  latitude: number;
  longitude: number;
  /** Horizontal accuracy in metres. */
  accuracy: number;
  at: string;
  /** The place the reporting phone named, when it could. */
  place: string | null;
}
export type GroupCoordinate = Pick<FamilyLocation, "latitude" | "longitude">;

/** An active member and their latest point; `location` is null before their first report and while sharing is off. */
export interface FamilyMemberLocation {
  person: FamilyPerson;
  role: FamilyRole;
  sharing: boolean;
  location: FamilyLocation | null;
  locationControl?: { point: GroupCoordinate | null };
}
/** One member's points over a time, oldest first; none while they do not share. */
export interface FamilyTrail {
  person: FamilyPerson;
  sharing: boolean;
  from: string;
  to: string;
  points: FamilyLocation[];
  /** More than the server returns at once: only the first 1000 points are here. */
  truncated: boolean;
}
export interface FamilyPhotoImage {
  fileId: string;
  width: number;
  height: number;
  mediaType?: string;
}
/** A photo a member shares from their iPhone: a thumbnail and the facts Photos keeps for it. */
export interface FamilyLibraryPhoto {
  id: string;
  person: FamilyPerson;
  takenAt: string | null;
  latitude: number | null;
  longitude: number | null;
  place: string | null;
  thumbnail: FamilyPhotoImage;
}
/** Which of the reader's photos their iPhone shares with the Family (`photoSharing` in `GET /family`). */
export type FamilyPhotoSharing = NonNullable<Family["photoSharing"]>;


type Raw<T> = Omit<T, "sharing" | "location"> & { sharing?: boolean; location?: FamilyLocation | null };

export const familyLocations = (api: ImpoClient, signal?: AbortSignal) =>
  api
    .get<{ members: Raw<FamilyMemberLocation>[] }>("/family/locations", signal)
    .then(({ members }) =>
      members.map((member) => ({ ...member, sharing: member.sharing === true, location: member.sharing ? member.location ?? null : null })),
    );

/** Turns the reader's own sharing on or off (`PUT /family/locations/sharing`); answers the new value. */
export async function setLocationSharing(api: ImpoClient, sharing: boolean, signal?: AbortSignal): Promise<boolean> {
  const saved = await api.mutate<{ sharing: boolean }>("/family/locations/sharing", { sharing }, "PUT", signal);
  return saved.sharing;
}

export async function reportGroupLocation(api: ImpoClient, position: GeolocationPosition, signal: AbortSignal) {
  const { latitude, longitude, accuracy } = position.coords;
  await api.response("/family/locations", {
    method: "POST",
    body: JSON.stringify({
      points: [{ id: crypto.randomUUID(), latitude, longitude, accuracy, at: new Date(position.timestamp).toISOString() }],
    }),
    signal,
  });
}

/** One member's points in a link's range, read with the viewer's own access (`GET /family/locations/trail`). */
export const familyTrail = (api: ImpoClient, link: TrailLink, signal?: AbortSignal) =>
  api
    .get<{ trail: Omit<FamilyTrail, "sharing" | "truncated"> & { sharing?: boolean; truncated?: boolean } }>(
      `/family/locations/trail?${new URLSearchParams({ member: link.member, from: link.from, to: link.to })}`,
      signal,
    )
    .then(({ trail }) => ({ ...trail, sharing: trail.sharing === true, points: trail.sharing ? trail.points : [], truncated: trail.truncated ?? false }));

/** Every active member's shared photos, newest first, at most 500 (`GET /family/library`). */
export const familyLibrary = (api: ImpoClient, signal?: AbortSignal) =>
  api.get<{ photos: FamilyLibraryPhoto[]; truncated?: boolean }>("/family/library", signal).then((answer) => ({
    photos: answer.photos,
    truncated: answer.truncated ?? false,
  }));

export function canRemoveSharedPhoto(photo: Pick<FamilyLibraryPhoto, "person">, range?: FamilyPhotoSharing) {
  return photo.person.self && range === "chosen";
}

export function removeSharedPhoto(api: ImpoClient, id: string) {
  return api.mutate<{ removed: number }>(`/family/library/${encodeURIComponent(id)}`, {}, "DELETE");
}

/** Shared photos by id, in the order the answer named them; those no longer shared are left out. */
export const familyLibraryPhotos = (api: ImpoClient, ids: string[], signal?: AbortSignal) =>
  api
    .get<{ photos: FamilyLibraryPhoto[] }>(`/family/library?ids=${ids.map(encodeURIComponent).join(",")}`, signal)
    .then((answer) => inLinkOrder(ids, answer.photos));

export function inLinkOrder(ids: string[], photos: FamilyLibraryPhoto[]): FamilyLibraryPhoto[] {
  const byId = new Map<string, FamilyLibraryPhoto>();
  for (const photo of photos) if (!byId.has(photo.id.toLowerCase())) byId.set(photo.id.toLowerCase(), photo);
  return ids.flatMap((id) => byId.get(id) ?? []);
}

/** The react-query keys of these reads; `familyLocations` and `familyLibrary` notices refetch them (contracts/sync). */
export const placesKeys = {
  locations: ["family-locations"] as const,
  day: (member: string) => ["family-locations", "day", member] as const,
  trail: (link: TrailLink) => ["family-locations", "trail", link.member, link.from, link.to] as const,
  library: ["family-library"] as const,
  libraryPhotos: (ids: string[]) => ["family-library", "ids", ids.join(",")] as const,
};

// --- Time ------------------------------------------------------------------------------------

const RFC3339 = /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d+)?(?:Z|[+-]\d{2}:\d{2})$/i;

/** An internet date-time with its offset (what iOS reads); anything else, including a bare date, is undefined. */
export function parseTime(value: string | null | undefined): number | undefined {
  if (!value || !RFC3339.test(value)) return undefined;
  const time = Date.parse(value);
  return Number.isFinite(time) ? time : undefined;
}

/** How long ago a point was measured: "Now", "4 min ago", "2 h ago", "Yesterday", "3 days ago". */
export function ago(at: string, now = Date.now()): string | undefined {
  const time = parseTime(at);
  if (time === undefined) return undefined;
  const seconds = Math.max(0, (now - time) / 1000);
  if (seconds < 60) return t("familyPlaces.now");
  if (seconds < 3600) return t("familyPlaces.minutesAgo", { minutes: Math.floor(seconds / 60) });
  if (seconds < 86_400) return t("familyPlaces.hoursAgo", { hours: Math.floor(seconds / 3600) });
  if (seconds < 172_800) return t("messageTime.yesterday");
  return t("familyPlaces.daysAgo", { days: Math.floor(seconds / 86_400) });
}

const sameDay = (a: Date, b: Date) =>
  a.getFullYear() === b.getFullYear() && a.getMonth() === b.getMonth() && a.getDate() === b.getDate();

/** "3:05 PM–4:50 PM" on one day, "Nov 17, 9:00 PM – Nov 18, 7:10 AM" across days. */
export function span(start: number, end: number, locale?: string): string {
  const time = (value: number) => new Date(value).toLocaleTimeString(locale ?? interfaceLanguage(), { hour: "numeric", minute: "2-digit" });
  if (sameDay(new Date(start), new Date(end))) return start === end ? time(start) : `${time(start)}–${time(end)}`;
  const both = (value: number) =>
    new Date(value).toLocaleString(locale ?? interfaceLanguage(), { month: "short", day: "numeric", hour: "numeric", minute: "2-digit" });
  return `${both(start)} – ${both(end)}`;
}

// --- Reply links -----------------------------------------------------------------------------

export interface TrailLink {
  member: string;
  /** ISO 8601 in UTC with milliseconds, as sent to the server. */
  from: string;
  to: string;
}
export interface PhotosLink {
  ids: string[];
}
export const PHOTOS_LINK_LIMIT = 12;

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const FAMILY_LINK = /^ai\.impo:\/\/family\/(trail|photos)\/([^/?#]+)\/?(?:\?([^#]*))?(?:#.*)?$/i;

/** The query's values without turning `+` into a space: an offset like +08:00 survives (RFC 3986). */
export function queryValues(query: string): Map<string, string> {
  const values = new Map<string, string>();
  for (const pair of query.split("&")) {
    const equals = pair.indexOf("=");
    const [name, value] = equals < 0 ? [pair, ""] : [pair.slice(0, equals), pair.slice(equals + 1)];
    try {
      const key = decodeURIComponent(name);
      if (!values.has(key)) values.set(key, decodeURIComponent(value));
    } catch {
      // A malformed escape: the pair is ignored.
    }
  }
  return values;
}

/** `ai.impo://family/trail/<member_id>?from=<time>&to=<time>`: a member's UUID and a range with `from` before `to`. */
export function parseTrailLink(address: string): TrailLink | undefined {
  const match = FAMILY_LINK.exec(address.trim());
  if (!match || match[1].toLowerCase() !== "trail" || !UUID.test(match[2]) || match[3] === undefined) return undefined;
  const query = queryValues(match[3]);
  const from = parseTime(query.get("from")), to = parseTime(query.get("to"));
  if (from === undefined || to === undefined || from >= to) return undefined;
  // Sent again as UTC: a `+` in a query reaches the server as a space.
  return { member: match[2].toLowerCase(), from: new Date(from).toISOString(), to: new Date(to).toISOString() };
}

/** `ai.impo://family/photos/<id>,<id>`: 1–12 photo UUIDs in the model's order, repeats dropped, no query. */
export function parsePhotosLink(address: string): PhotosLink | undefined {
  const match = FAMILY_LINK.exec(address.trim());
  if (!match || match[1].toLowerCase() !== "photos" || match[3] !== undefined) return undefined;
  const ids: string[] = [];
  for (const part of match[2].split(",").filter(Boolean)) {
    if (!UUID.test(part)) return undefined;
    const id = part.toLowerCase();
    if (!ids.includes(id)) ids.push(id);
  }
  return ids.length && ids.length <= PHOTOS_LINK_LIMIT ? { ids } : undefined;
}

export type FamilyLink = { kind: "trail"; link: TrailLink } | { kind: "photos"; link: PhotosLink };

/** A reply's trail or Family photo link, else undefined (the link then shows as its label). */
export function parseFamilyLink(address: unknown): FamilyLink | undefined {
  if (typeof address !== "string") return undefined;
  const trail = parseTrailLink(address);
  if (trail) return { kind: "trail", link: trail };
  const photos = parsePhotosLink(address);
  return photos ? { kind: "photos", link: photos } : undefined;
}

/** True for any address in the Family link space; the Markdown sanitizer keeps these so they can render. */
export const isFamilyLinkAddress = (url: unknown) =>
  typeof url === "string" && /^ai\.impo:\/\/family\/(?:trail|photos)\//i.test(url.trim());

// --- Geometry --------------------------------------------------------------------------------

export type LngLat = [longitude: number, latitude: number];
/** West-south and east-north corners. */
export type Bounds = [LngLat, LngLat];

const EARTH = 6_371_000;
const radians = (degrees: number) => (degrees * Math.PI) / 180;

/** Great-circle distance in metres. */
export function distance(a: LngLat, b: LngLat): number {
  const dLat = radians(b[1] - a[1]), dLon = radians(b[0] - a[0]);
  const h = Math.sin(dLat / 2) ** 2 + Math.cos(radians(a[1])) * Math.cos(radians(b[1])) * Math.sin(dLon / 2) ** 2;
  return 2 * EARTH * Math.atan2(Math.sqrt(h), Math.sqrt(1 - h));
}

/**
 * Every point with a margin (40% of the span) around it, and at least `least` metres across, so a single place is
 * not a street corner (iOS FamilyTrailMap.fit). Longitudes are taken as they are; a Family's points do not span the
 * antimeridian in practice.
 */
export function fitBounds(points: LngLat[], least = 600): Bounds | undefined {
  if (!points.length) return undefined;
  let west = Infinity, south = Infinity, east = -Infinity, north = -Infinity;
  for (const [lon, lat] of points) {
    west = Math.min(west, lon); east = Math.max(east, lon);
    south = Math.min(south, lat); north = Math.max(north, lat);
  }
  const midLat = (south + north) / 2, midLon = (west + east) / 2;
  const metresPerLat = (Math.PI * EARTH) / 180;
  const metresPerLon = metresPerLat * Math.max(0.01, Math.cos(radians(midLat)));
  const halfLat = Math.max(((north - south) * 1.4) / 2, least / 2 / metresPerLat);
  const halfLon = Math.max(((east - west) * 1.4) / 2, least / 2 / metresPerLon);
  const clamp = (lat: number) => Math.max(-85, Math.min(85, lat));
  return [
    [midLon - halfLon, clamp(midLat - halfLat)],
    [midLon + halfLon, clamp(midLat + halfLat)],
  ];
}

/** Bounds that leave room above the northernmost point for a photo standing on it (iOS FamilyPhotosMap). */
export function photoBounds(points: LngLat[]): Bounds | undefined {
  const fit = fitBounds(points, 1500);
  if (!fit) return undefined;
  const [[west, south], [east, north]] = fit;
  const width = east - west, height = north - south;
  return [
    [west - width * 0.1, south - height * 0.05],
    [east + width * 0.1, Math.min(85, north + height * 0.4)],
  ];
}

/** How far around one point the map zooms when its row is chosen: at least 600 m, or four times its accuracy. */
export const focusBounds = (location: FamilyLocation): Bounds =>
  fitBounds([[location.longitude, location.latitude]], Math.max(600, location.accuracy * 4))!;

export const lngLat = (point: { latitude: number; longitude: number }): LngLat => [point.longitude, point.latitude];

/** A closed ring of `steps` points `radius` metres around `center`: how unsure a point is, drawn on the map. */
export function circleRing(center: LngLat, radius: number, steps = 48): LngLat[] {
  const metresPerLat = (Math.PI * EARTH) / 180;
  const metresPerLon = metresPerLat * Math.max(0.01, Math.cos(radians(center[1])));
  const ring: LngLat[] = [];
  for (let step = 0; step <= steps; step++) {
    const angle = (2 * Math.PI * (step % steps)) / steps;
    ring.push([center[0] + (radius * Math.cos(angle)) / metresPerLon, center[1] + (radius * Math.sin(angle)) / metresPerLat]);
  }
  return ring;
}

/** A point drawn with a ring of its accuracy: only when it is unsure by more than 25 m (iOS FamilyMapView). */
export const showsAccuracy = (location: FamilyLocation) => location.accuracy > 25;

// --- The Location page -----------------------------------------------------------------------

export const located = (members: FamilyMemberLocation[]) =>
  members.filter((member): member is FamilyMemberLocation & { location: FamilyLocation } => !!member.location);

/** A row's name: "Mia (you)" for the reader. */
export const memberName = (person: FamilyPerson) => (person.self ? `${person.name} (you)` : person.name);

/** A pin's label: "You" for the reader. */
export const pinName = (person: FamilyPerson) => (person.self ? t("settings.you") : person.name);

/**
 * A member row's second line. The reader's own row has their switch on the right, so its time goes with the place;
 * another member's time is on the right.
 */
export function memberDetail(member: FamilyMemberLocation, now = Date.now()): { line: string; trailing?: string } {
  const when = member.location ? ago(member.location.at, now) : undefined;
  const line = !member.sharing
    ? t("familyPlaces.notSharingLocation")
    : !member.location
      ? t("familyPlaces.noLocationYet")
      : // The reporting phone names the place; this computer has no geocoder of its own.
        (member.location.place ?? t("familyPlaces.map"));
  if (member.person.self) return { line: [line, when].filter(Boolean).join(" · ") };
  return { line, trailing: when };
}

export const locationEmpty = () => t("familyPlaces.peopleShowHereWhenThey");
/** A gadget row says whether it is online; gadgets have no location yet (contracts/family-everyday.md, Map). */
export const gadgetStatus = (online: boolean) => (online ? t("chat.online") : t("gadgets.offline"));

// --- Trails ----------------------------------------------------------------------------------

/** "School → Home · 3:05 PM–4:50 PM": the first and last named places and when the points were measured. */
export function trailSummary(trail: FamilyTrail, locale?: string): string {
  const places = trail.points.flatMap((point) => point.place ?? []);
  const parts: string[] = [];
  if (places.length) {
    const first = places[0], last = places.at(-1)!;
    parts.push(first === last ? first : `${first} → ${last}`);
  }
  const start = parseTime(trail.points[0]?.at), end = parseTime(trail.points.at(-1)?.at);
  if (start !== undefined && end !== undefined) parts.push(span(start, end, locale));
  if (trail.truncated) parts.push(t("familyPlaces.firstThousand"));
  return parts.join(" · ");
}

export interface TrailStop {
  place: string;
  start: number;
  end: number;
}

/** The places of a trail in order: consecutive points with the same place are one stop; unnamed points join the stop before them. */
export function trailStops(trail: FamilyTrail): TrailStop[] {
  const stops: TrailStop[] = [];
  for (const point of trail.points) {
    const at = parseTime(point.at);
    if (at === undefined) continue;
    const last = stops.at(-1);
    if (last && (point.place === null || point.place === last.place)) last.end = at;
    else stops.push({ place: point.place ?? t("familyPlaces.unknownPlace"), start: at, end: at });
  }
  return stops;
}

/** What a trail card says instead of a map, or undefined when it draws one. */
export function trailNote(trail: FamilyTrail): string | undefined {
  if (!trail.sharing) return `${trail.person.name} doesn't share their location.`;
  if (!trail.points.length) return t("familyPlaces.noPlacesWereReportedThis");
  return undefined;
}

// --- Shared photos ---------------------------------------------------------------------------

export const isLocated = (photo: FamilyLibraryPhoto): photo is FamilyLibraryPhoto & { latitude: number; longitude: number } =>
  photo.latitude !== null && photo.longitude !== null && Number.isFinite(photo.latitude) && Number.isFinite(photo.longitude);

/** Thumbnails on a map at most; the grid shows every photo read. */
export const MAP_PHOTO_LIMIT = 100;

/** Who shares, in the order their newest photo appears (the list is newest first). */
export function photoPeople(photos: FamilyLibraryPhoto[]): FamilyPerson[] {
  const people: FamilyPerson[] = [];
  for (const photo of photos) if (!people.some((person) => person.userId === photo.person.userId)) people.push(photo.person);
  return people;
}

/** Everyone's photos, or one member's. */
export const photosOf = (photos: FamilyLibraryPhoto[], member: string | undefined) =>
  member ? photos.filter((photo) => photo.person.userId === member) : photos;

/** A chosen member who no longer shares anything: show everyone again. */
export const keptMember = (photos: FamilyLibraryPhoto[], member: string | undefined) =>
  member && photos.some((photo) => photo.person.userId === member) ? member : undefined;

const photoPerson = (person: FamilyPerson, start: boolean) => (person.self ? (start ? t("settings.you") : t("familyPlaces.youLowercase")) : person.name);

/** "Mia · Nov 17, 3:05 PM · Olympic Park, Chaoyang" */
export function photoCaption(photo: FamilyLibraryPhoto, locale?: string): string {
  const parts = [photoPerson(photo.person, true)];
  const taken = parseTime(photo.takenAt);
  if (taken !== undefined)
    parts.push(new Date(taken).toLocaleString(locale ?? interfaceLanguage(), { month: "short", day: "numeric", year: "numeric", hour: "numeric", minute: "2-digit" }));
  if (photo.place) parts.push(photo.place);
  return parts.join(" · ");
}

export function joined(names: string[]): string {
  return new Intl.ListFormat(interfaceLanguage()).format(names);
}

/** "Shared by Mia · Nov 15 – Nov 17": who shared them and when they were taken. */
export function photosSummary(photos: FamilyLibraryPhoto[], locale?: string): string {
  const names: string[] = [];
  for (const photo of photos) {
    const name = photoPerson(photo.person, false);
    if (!names.includes(name)) names.push(name);
  }
  const parts = [t("familyPlaces.sharedByValue", { value: joined(names) })];
  const dates = photos.flatMap((photo) => parseTime(photo.takenAt) ?? []).sort((a, b) => a - b);
  if (dates.length) {
    const day = (value: number) => new Date(value).toLocaleDateString(locale ?? interfaceLanguage(), { month: "short", day: "numeric", year: "numeric" });
    const first = dates[0], last = dates.at(-1)!;
    parts.push(sameDay(new Date(first), new Date(last)) ? day(first) : `${day(first)} – ${day(last)}`);
  }
  return parts.join(" · ");
}

/** The reader's own sharing, said the way the iPhone app sets it up; this computer only shows the Family's photos. */
export function sharingLine(range: FamilyPhotoSharing | undefined, family: string): { title: string; detail?: string } {
  if (range === "chosen") return {
    title: t("familyPlaces.sharedWithFamily", { family }),
    detail: t("familyPlaces.sharingChosen"),
  };
  const back = range === "recent" ? t("familyPlaces.threeMonths") : range === "year" ? t("familyPlaces.lastYear") : undefined;
  if (range === "all") return { title: t("familyPlaces.sharedWithFamily", { family }), detail: t("groupRules.sharingAll") };
  return back ? {
    title: t("familyPlaces.sharedWithFamily", { family }),
    detail: t("familyPlaces.sharingSince", { back }),
  } : { title: t("familyPlaces.shareYourPhotosWithFamily", { family }), detail: t("familyPlaces.manageSharing") };
}

export const libraryEmpty = (family: string) => t("familyPlaces.noOneFamilySharesPhotos", { family });
export const libraryTruncated = () => t("familyPlaces.newest500Photos");
