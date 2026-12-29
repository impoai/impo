import { people } from "./family";
import { lazy, Suspense, useEffect, useLayoutEffect, useMemo, useRef, useState, type PointerEvent } from "react";
import { useQueries, useQuery, useQueryClient } from "@tanstack/react-query";
import { useNavigate } from "react-router";
import { LocateFixed, Sparkles, X } from "lucide-react";
import { Avatar } from "@astryxdesign/core/Avatar";
import { Item } from "@astryxdesign/core/Item";
import { Spinner } from "@astryxdesign/core/Spinner";
import { useAppearance } from "./appearance";
import { useFamily, useOpenGroupWork, useSpaceLine } from "./FamilyContext";
import { FamilyHomeSheet } from "./FamilyHomeSheet";
import { GroupLocationAccessNotice, GroupLocationSwitch, useGroupLocationSharing } from "./GroupLocationSharing";
import { familyDayRoute, familyDayStops, familyStaySince, readFamilyDay } from "./family-day";
import { familyErrorMessage, type FamilyPerson } from "./family";
import { FamilyPlacesStyles } from "./family-places-styles";
import {
  ago,
  familyLocations,
  fitBounds,
  focusBounds,
  located,
  lngLat,
  memberDetail,
  parseTime,
  pinName,
  placesKeys,
  showsAccuracy,
  span,
  type Bounds,
  type FamilyMemberLocation,
} from "./family-places";
import { extensions } from "./extensions";
import { interfaceDate, interfaceTime, t } from "./i18n/runtime";
import { chapterTones } from "./palette";
import { useSession } from "./session";
import { Button, HStack, VStack } from "./ui";
import { useMinuteClock } from "./use-minute-clock";
import type { MapPin } from "./FamilyMap";

const FamilyMap = lazy(() => import("./FamilyMap"));
const detents = ["peek", "half", "full"] as const;
type Detent = typeof detents[number];
type DayRead = { locationAt: string; trail: Awaited<ReturnType<typeof readFamilyDay>> };

export function PersonPin({ person, size = 40, tone, callout }: {
  person: FamilyPerson; size?: 24 | 32 | 40; tone?: string; callout?: string;
}) {
  return (
    <VStack hAlign="center" gap={0} aria-label={pinName(person)} role="img" className="family-pin-content">
      <HStack className="family-map-person" style={tone ? { backgroundColor: tone } : undefined}>
        <HStack className="family-map-face">
          <Avatar name={person.name} src={person.imageUrl ?? undefined} size={size} />
        </HStack>
      </HStack>
      <VStack className="family-map-tail" style={tone ? { backgroundColor: tone } : undefined} aria-hidden />
      {callout && <small className="family-pin-callout">{callout}</small>}
    </VStack>
  );
}

function SheetGrip({ detent, change }: { detent: Detent; change: (next: Detent) => void }) {
  const press = useRef<{ id: number; y: number; height: number; home: HTMLElement }>(null);
  const suppressClick = useRef(false);
  const nudge = (direction: number) => change(detents[Math.max(0, Math.min(detents.length - 1, detents.indexOf(detent) + direction))]);
  const finish = (event: PointerEvent<HTMLElement>, cancelled: boolean) => {
    const drag = press.current;
    if (!drag || drag.id !== event.pointerId) return;
    press.current = null;
    drag.home.style.removeProperty("--home-sheet-drag-height");
    const delta = drag.y - event.clientY;
    suppressClick.current = cancelled || Math.abs(delta) > 8;
    if (!cancelled && Math.abs(delta) > 28) nudge(Math.sign(delta));
  };
  return (
    <Button
      className="family-home-grip"
      label={t(detent === "full" ? "familyHome.collapse" : "familyHome.expand")}
      icon={<span className="family-home-grip-bar" />}
      isIconOnly
      variant="ghost"
      aria-controls="family-home-content"
      aria-expanded={detent !== "peek"}
      onClick={(event) => { if (event.detail === 0 || !suppressClick.current) change(detent === "full" ? "peek" : detent === "peek" ? "half" : "full"); }}
      onKeyDown={(event) => {
        if (event.key !== "ArrowUp" && event.key !== "ArrowDown") return;
        event.preventDefault();
        nudge(event.key === "ArrowUp" ? 1 : -1);
      }}
      onPointerDown={(event) => {
        const home = event.currentTarget.closest<HTMLElement>(".family-location");
        const sheet = event.currentTarget.closest<HTMLElement>(".family-home-panel");
        if (!home || !sheet || event.button !== 0 || event.isPrimary === false) return;
        suppressClick.current = false;
        press.current = { id: event.pointerId, y: event.clientY, height: sheet.offsetHeight, home };
        event.currentTarget.setPointerCapture(event.pointerId);
      }}
      onPointerMove={(event) => {
        const drag = press.current;
        if (drag?.id !== event.pointerId) return;
        drag.home.style.setProperty("--home-sheet-drag-height", `${drag.height + drag.y - event.clientY}px`);
      }}
      onPointerUp={(event) => finish(event, false)}
      onPointerCancel={(event) => finish(event, true)}
      onLostPointerCapture={(event) => finish(event, true)}
    />
  );
}

const firstName = (person: FamilyPerson) => person.name.split(" ")[0] || person.name;
const capitalized = (text: string) => text.charAt(0).toLocaleUpperCase() + text.slice(1);

function Unavailable({ error, loading, retry }: { error: Error | null; loading: boolean; retry: () => void }) {
  return (
    <HStack className="family-home-notice" gap={2} wrap="wrap" vAlign="center" role="status">
      <small>{error ? familyErrorMessage(error) : t("familyHome.unavailable")}</small>
      <Button label={t("app.tryAgain")} variant="secondary" size="sm" isLoading={loading} onClick={retry} />
    </HStack>
  );
}

function sinceLine(since: number, now: number) {
  const time = interfaceTime(since, { hour: "numeric", minute: "2-digit" });
  const sameDay = new Date(since).toDateString() === new Date(now).toDateString();
  return t("familyHome.since", { time: sameDay ? time : interfaceDate(since, {
    weekday: "short", hour: "numeric", minute: "2-digit",
  }) });
}

function visitTime(start: number, end: number, now: number) {
  return now - end < 30 * 60_000 ? sinceLine(start, now) : span(start, end);
}

function stayDuration(stay: number) {
  const hours = Math.floor(stay / 60), minutes = stay % 60;
  if (!hours) return t("familyHome.minutes", { minutes });
  if (!minutes || hours >= 10) return t("familyHome.hours", { hours });
  return t("familyHome.hoursMinutes", { hours, minutes });
}

export function FamilyLocationPage() {
  const { api } = useSession();
  const navigate = useNavigate();
  const cache = useQueryClient();
  const { resolved } = useAppearance();
  const space = useSpaceLine();
  const family = useFamily().data?.family ?? undefined;
  const { locked } = useOpenGroupWork();
  const now = useMinuteClock();
  const read = useQuery({ queryKey: placesKeys.locations, queryFn: ({ signal }) => familyLocations(api, signal) });
  const [detent, setDetent] = useState<Detent>("peek");
  const [memberId, setMemberId] = useState<string>();
  const [focus, setFocus] = useState<{ bounds: Bounds; key: number }>();
  const [mapFailed, setMapFailed] = useState(false);
  const list = useRef<HTMLElement>(null);
  const members = read.data ?? [];
  const self = members.find((member) => member.person.self);
  const LocationAction = extensions.locationAction;
  const sharing = useGroupLocationSharing(family, self?.sharing ?? family?.sharesLocation, true);
  const onMap = located(members);
  const previousLocations = useRef(new Map<string, string>());
  const days = useQueries({ queries: onMap.map(({ person, location }) => ({
    queryKey: placesKeys.day(person.userId),
    queryFn: async ({ signal }): Promise<DayRead> => ({
      locationAt: location.at, trail: await readFamilyDay(api, person.userId, signal),
    }),
    staleTime: Infinity,
  })) });
  useEffect(() => {
    const latestLocations = new Map<string, string>();
    for (const { person, location } of located(read.data ?? [])) {
      latestLocations.set(person.userId, location.at);
      const queryKey = placesKeys.day(person.userId);
      const cached = cache.getQueryData<DayRead>(queryKey);
      const previousAt = previousLocations.current.get(person.userId);
      if ((previousAt && previousAt !== location.at) || (cached && cached.locationAt !== location.at)) {
        void cache.cancelQueries({ queryKey, exact: true }).then(() => cache.invalidateQueries({ queryKey, exact: true }));
      }
    }
    for (const id of previousLocations.current.keys()) {
      if (!latestLocations.has(id)) cache.removeQueries({ queryKey: placesKeys.day(id), exact: true });
    }
    previousLocations.current = latestLocations;
  }, [cache, read.data]);
  const dayByMember = new Map(onMap.map(({ person }, index) => [person.userId, days[index]]));
  const current = members.find(({ person }) => person.userId === memberId);
  const currentDay = current?.sharing ? dayByMember.get(current.person.userId) : undefined;
  const currentTrail = currentDay?.data?.trail;
  const tone = (member: FamilyMemberLocation) =>
    chapterTones[members.indexOf(member) % chapterTones.length][resolved === "dark" ? 1 : 0];
  const since = (member: FamilyMemberLocation) => member.location
    ? familyStaySince(dayByMember.get(member.person.userId)?.data?.trail, member.location) : undefined;
  function ask(text: string) {
    if (api.owner && !locked) navigate("/", { state: { homeQuestion: { scope: api.scope, text } } });
  }
  function focusMap(bounds: Bounds) {
    setFocus((last) => ({ bounds, key: (last?.key ?? 0) + 1 }));
    setDetent("peek");
  }
  function selectMember(member: FamilyMemberLocation) {
    setFocus(undefined);
    setMemberId(member.person.userId);
    setDetent(member.location ? "peek" : "half");
  }
  function showMembers() {
    setMemberId(undefined);
    setFocus(undefined);
    setDetent("half");
  }
  useLayoutEffect(() => {
    if (list.current) list.current.scrollTop = 0;
  }, [current?.person.userId]);
  const route = useMemo(() => familyDayRoute(currentTrail, now), [currentTrail, now]);
  const stops = familyDayStops(currentTrail, now).reverse();
  const pins: MapPin[] = onMap.filter((member) => !current || member === current).map((member) => {
    const name = pinName(member.person);
    const arrived = since(member);
    const at = parseTime(member.location.at);
    const stay = arrived === undefined ? 0 : Math.floor((now - arrived) / 60_000);
    const callout = (current || onMap.length === 1) && at !== undefined
      ? now - at < 30 * 60_000 && stay >= 10
        ? t("familyHome.hereFor", { duration: stayDuration(stay) })
        : ago(member.location.at, now) : undefined;
    return { id: member.person.userId, at: lngLat(member.location), content:
      <Button className="family-member-pin" label={[name, callout].filter(Boolean).join(", ")} isIconOnly variant="ghost"
        icon={<PersonPin person={member.person} tone={tone(member)} callout={callout} />} onClick={() => selectMember(member)} />,
    };
  });
  const rings = [
    ...onMap.filter((member) => (!current || member === current) && showsAccuracy(member.location))
      .map((member) => ({ at: lngLat(member.location), radius: member.location.accuracy })),
  ];
  const fit = fitBounds([...pins.map((pin) => pin.at), ...route], current?.location
    ? Math.max(800, current.location.accuracy * 4) : 1500);
  const fitKey = JSON.stringify([current?.person.userId, pins.map(({ id }) => id), route.length > 1]);
  const canAsk = !!api.owner && !locked;

  function memberRow(member: FamilyMemberLocation, selected = false) {
    const detail = memberDetail(member, now);
    const arrived = since(member);
    const line = member.location?.place ? t("familyHome.near", { place: member.location.place }) : detail.line;
    const age = member.location ? ago(member.location.at, now) : undefined;
    return (
      <Item className="family-row family-home-member" label={member.person.self ? t("familyHome.you", { name: member.person.name }) : member.person.name}
        description={[line, arrived === undefined ? undefined : sinceLine(arrived, now)].filter(Boolean).join(" · ")} descriptionLines={2}
        startContent={<HStack className="family-home-face" style={{ borderColor: tone(member) }}>
          <Avatar name={member.person.name} src={member.person.imageUrl ?? undefined} size="md" />
        </HStack>}
        endContent={age ? <small>{age}</small> : undefined}
        onClick={selected ? undefined : () => selectMember(member)}
        data-testid="family-location-member" />
    );
  }

  return (
    <VStack className="family-location-page" gap={0} data-testid="family-location">
      <FamilyPlacesStyles />
      <VStack className="family-location" data-height={detent} gap={0}>
        <VStack className="family-location-map" gap={0}>
          {mapFailed ? (
            <VStack className="family-map-overlay" role="status"><p>{t("familyLocation.mapCouldnTLoadThis")}</p></VStack>
          ) : (
            <Suspense fallback={<VStack className="family-map-overlay"><Spinner size="md" label={t("familyLocation.loadingMap")} /></VStack>}>
              <FamilyMap label={space ? t("familyLocation.mapSpace", { space }) : t("familyLocation.mapYourGroup")}
                pins={pins} route={route} routeColor={current && tone(current)} rings={rings}
                fit={fit} fitKey={fitKey} focus={focus} reserveHomeSheet onFailure={() => setMapFailed(true)} />
            </Suspense>
          )}
          {read.data && !current && !onMap.length && !read.error && (
            <VStack className="family-map-overlay" role="status" data-testid="family-location-empty"><p>{t("circle.locationHint")}</p></VStack>
          )}
        </VStack>
        <HStack className="family-home-map-actions" hAlign="between" gap={2}>
          {canAsk && <Button className="family-home-map-button" label={t("familyHome.ask")} icon={<Sparkles />} variant="secondary"
            onClick={() => ask(t("familyHome.askEveryone"))} />}
          {self?.location && <Button className="family-home-map-button family-home-locate" label={t("familyHome.locate")} icon={<LocateFixed />}
            isIconOnly variant="secondary" onClick={() => {
              if (!self.location) return;
              setMemberId(undefined);
              focusMap(focusBounds(self.location));
            }} />}
        </HStack>
        <VStack className="family-home-panel" gap={0}>
          <HStack className="family-home-grip-row" hAlign="center"><SheetGrip detent={detent} change={setDetent} /></HStack>
          <VStack id="family-home-content" className="family-home-content" gap={0}>
            {current ? (
              <HStack className="family-home-heading family-home-day-heading" gap={2} vAlign="center">
                {memberRow(current, true)}
                <Button label={t("familyHome.backToEveryone")} icon={<X />} isIconOnly variant="secondary"
                  className="family-home-close" onClick={showMembers} />
              </HStack>
            ) : (
              <HStack className="family-home-heading" hAlign="between" vAlign="center" gap={2}>
                <h2>{t("circle.location")}</h2>
                {members.length > 0 && <small className="muted">{people(members.length)}</small>}
              </HStack>
            )}
            <FamilyHomeSheet listRef={list}>
              {current ? (
                <section className="family-home-section" data-home-section="day" aria-label={t("familyHome.today")}>
                  <h2>{t("familyHome.today")}</h2>
                  <VStack className="family-home-card" gap={2}>
                    {(currentDay?.isError || currentDay?.isPaused) && <Unavailable error={currentDay.error}
                      loading={currentDay.isFetching} retry={() => void currentDay.refetch()} />}
                    {currentDay?.isLoading && <Spinner size="sm" label={t("familyHome.loadingDay")} />}
                    {(!currentDay || currentDay.data) && !stops.length &&
                      <p>{current.sharing ? t("familyHome.noPlacesToday") : t("familyPlaces.notSharingLocation")}</p>}
                    {!!stops.length && <VStack className="family-stops" gap={0} style={{ ["--tone" as string]: tone(current) }}>
                      {stops.map((stop, index) =>
                        <button type="button" key={`${stop.place}-${stop.start}`} className="family-stop"
                          data-first={index === 0 || undefined} data-last={index === stops.length - 1 || undefined}
                          onClick={() => focusMap(focusBounds(stop.location))} data-testid="family-day-stop">
                          <span className="family-stop-rail" aria-hidden="true"><span className="family-stop-dot" /></span>
                          <span className="family-stop-text">
                            <b>{stop.place}</b>
                            <small>{capitalized(visitTime(stop.start, stop.end, now))}</small>
                          </span>
                        </button>)}
                    </VStack>}
                    {current.person.self && family && <GroupLocationSwitch control={sharing} testId="family-location-day-share" />}
                    {!current.person.self && canAsk && <Button label={t("familyHome.askAbout", { name: firstName(current.person) })}
                      icon={<Sparkles />} variant="secondary" onClick={() => ask(t("familyHome.askMember", { name: current.person.name }))} />}
                  </VStack>
                </section>
              ) : (
                <VStack as="section" className="family-home-section" gap={3} data-home-section="people" aria-label={t("circle.location")}>
                  {family && <VStack className="family-home-card" gap={2}>
                    <GroupLocationSwitch control={sharing} testId="family-location-share" />
                    <GroupLocationAccessNotice control={sharing} />
                  </VStack>}
                  {LocationAction && self?.locationControl && <LocationAction key={api.scope} member={self} focus={focusMap} />}
                  {(read.isError || read.isPaused) && <Unavailable error={read.error} loading={read.isFetching} retry={() => void read.refetch()} />}
                  {read.isLoading && <Spinner size="sm" label={t("familyLocation.loadingWhereEveryone")} />}
                  {!!members.length && <VStack className="family-home-card" gap={2}>
                    {members.map((member) => <VStack key={member.person.userId} gap={1}>{memberRow(member)}</VStack>)}
                  </VStack>}
                </VStack>
              )}
            </FamilyHomeSheet>
          </VStack>
        </VStack>
      </VStack>
    </VStack>
  );
}
