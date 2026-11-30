import { gadgetLocationLabel, gadgetMapLocation, gadgetMapRadius } from "./gadget-location";
import { FamilyGadgetRow } from "./FamilyGadgetRow";
import { FamilyHomeSheet } from "./FamilyHomeSheet";
import { Waypoints } from "lucide-react";
import { lazy, Suspense, useMemo, useState } from "react";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { Avatar } from "@astryxdesign/core/Avatar";
import { Item } from "@astryxdesign/core/Item";
import { Spinner } from "@astryxdesign/core/Spinner";
import { Button, HStack, Switch, TopBar, VStack } from "./ui";
import { useGadgets, useSession } from "./session";
import { useSpaceLine } from "./FamilyContext";
import { familyErrorMessage, type FamilyPerson } from "./family";
import { useMinuteClock } from "./use-minute-clock";
import {
  familyLocations,
  fitBounds,
  focusBounds,
  located,
  locationEmpty,
  lngLat,
  memberDetail,
  memberName,
  pinName,
  placesKeys,
  setLocationSharing,
  showsAccuracy,
  type Bounds,
  type FamilyMemberLocation,
} from "./family-places";
import { FamilyPlacesStyles } from "./family-places-styles";
import type { MapPin } from "./FamilyMap";

// maplibre-gl loads with the first map shown, never with the app.
const FamilyMap = lazy(() => import("./FamilyMap"));

/** A member on the map: their picture in a ring with a point under it. */
export function PersonPin({ person, size = 40 }: { person: FamilyPerson; size?: 24 | 32 | 40 }) {
  return (
    <VStack hAlign="center" gap={0} aria-label={pinName(person)} role="img">
      <HStack className="family-map-person">
        {/* An avatar without a photo has a see-through fill; the face keeps it readable on the accent ring. */}
        <HStack className="family-map-face">
          <Avatar name={person.name} src={person.imageUrl ?? undefined} size={size} />
        </HStack>
      </HStack>
      <VStack className="family-map-tail" aria-hidden />
    </VStack>
  );
}

/**
 * The person's own "Share my location" switch (contracts/family-everyday.md, Map): on their row of the Location
 * page. It shows the new value while the change is on its way, and the Family's points again after it.
 */
function ShareLocationSwitch({ sharing }: { sharing: boolean }) {
  const { api } = useSession();
  const cache = useQueryClient();
  const [pending, setPending] = useState<boolean>();
  const [error, setError] = useState<string>();
  async function change(on: boolean) {
    setPending(on);
    setError(undefined);
    try {
      const saved = await setLocationSharing(api, on);
      cache.setQueryData<FamilyMemberLocation[]>(placesKeys.locations, (members) =>
        members?.map((member) => (member.person.self ? { ...member, sharing: saved, location: saved ? member.location : null } : member)),
      );
      await Promise.all([
        cache.invalidateQueries({ queryKey: placesKeys.locations }),
        cache.invalidateQueries({ queryKey: ["family"] }),
      ]);
    } catch (failure) {
      setError(familyErrorMessage(failure));
    } finally {
      setPending(undefined);
    }
  }
  return (
    <VStack gap={1} hAlign="end">
      <Switch
        label="Share my location"
        isLabelHidden
        value={pending ?? sharing}
        isLoading={pending !== undefined}
        isDisabled={pending !== undefined}
        onChange={(on) => void change(on)}
        data-testid="family-location-share"
      />
      {error && (
        <small className="status attention" role="alert">
          {error}
        </small>
      )}
    </VStack>
  );
}

function MemberRow({ member, now, onFocus }: { member: FamilyMemberLocation; now: number; onFocus: () => void }) {
  const detail = memberDetail(member, now);
  const row = (
    <Item
      // Beside the switch the row takes the width that is left.
      className={member.person.self ? "family-row grow" : "family-row"}
      label={memberName(member.person)}
      description={detail.line}
      descriptionLines={1}
      startContent={<Avatar name={member.person.name} src={member.person.imageUrl ?? undefined} size="md" />}
      endContent={detail.trailing ? <small>{detail.trailing}</small> : undefined}
      onClick={member.location ? onFocus : undefined}
      data-testid="family-location-member"
    />
  );
  // The person's own switch sits beside their row, not inside its button.
  return member.person.self ? (
    <HStack gap={2} vAlign="center">
      {row}
      <ShareLocationSwitch sharing={member.sharing} />
    </HStack>
  ) : (
    row
  );
}

/**
 * A Family's Location page (contracts/family-everyday.md, Map): each member's latest point on a map and a list with
 * the place and how long ago, the person's own sharing switch, then the Family's gadgets, online or offline (they
 * show an approximate city when available). Choosing a row moves the map to it. This computer only shows the map: members' phones
 * report where they are.
 */
export function FamilyLocationPage() {
  const { api } = useSession();
  const space = useSpaceLine();
  const now = useMinuteClock();
  const read = useQuery({ queryKey: placesKeys.locations, queryFn: ({ signal }) => familyLocations(api, signal) });
  const gadgets = useGadgets().data?.gadgets ?? [];
  const [focus, setFocus] = useState<{ bounds: Bounds; key: number }>();
  const [mapFailed, setMapFailed] = useState(false);
  const members = read.data ?? [];
  const onMap = located(members);
  const gadgetPins = gadgets.flatMap((gadget) => {
    const point = gadgetMapLocation(gadget.location);
    return point ? [{ gadget, point }] : [];
  });
  const ids = gadgetPins.map(({ gadget }) => gadget.pairingId).join(",") + onMap.map((member) => member.person.userId).join(",");
  const pins = useMemo<MapPin[]>(
    () => [...onMap.map((member) => ({ id: member.person.userId, at: lngLat(member.location), content: <PersonPin person={member.person} /> })),
      ...gadgetPins.map(({ gadget, point }) => ({ id: `gadget-${gadget.pairingId}`, at: lngLat(point), anchor: "center" as const,
        content: <HStack className="family-gadget-city-pin" aria-label={`${gadget.name}, ${gadgetLocationLabel(point)}`} role="img"><Waypoints size={22} /></HStack> }))],
    // Pins change with the points, not with every render.
    [read.data, gadgets],
  );
  const rings = useMemo(
    () => [...onMap.filter((member) => showsAccuracy(member.location)).map((member) => ({ at: lngLat(member.location), radius: member.location.accuracy })),
      ...gadgetPins.map(({ point }) => ({ at: lngLat(point), radius: gadgetMapRadius }))],
    [read.data, gadgets],
  );
  const fit = useMemo(() => fitBounds([...onMap.map((member) => lngLat(member.location)), ...gadgetPins.map(({ point }) => lngLat(point))], gadgetPins.length ? 100_000 : 1500), [ids]);
  return (
    <VStack className="family-location-page" gap={0} data-testid="family-location">
      <FamilyPlacesStyles />
      <TopBar title="Home" space={space} />
      <VStack className="family-location" gap={0}>
        <VStack className="family-location-map" gap={0}>
          {mapFailed ? (
            <VStack className="family-map-overlay" role="status">
              <p>The map couldn't load on this device. The list shows where everyone is.</p>
            </VStack>
          ) : read.data || gadgetPins.length ? (
            <Suspense fallback={<Spinner size="md" label="Loading the map" />}>
              <FamilyMap
                label={space ? `Map of ${space}` : "Map of your group"}
                pins={pins}
                rings={rings}
                fit={fit}
                fitKey={ids}
                focus={focus}
                onFailure={() => setMapFailed(true)}
              />
            </Suspense>
          ) : (
            <VStack hAlign="center" vAlign="center" className="grow">
              {read.isPending && <Spinner size="md" label="Loading where everyone is" />}
            </VStack>
          )}
          {read.data && !onMap.length && !gadgetPins.length && !read.error && (
            <VStack className="family-map-overlay" role="status" data-testid="family-location-empty">
              <p>{locationEmpty}</p>
            </VStack>
          )}
        </VStack>
        <FamilyHomeSheet>
          {read.error && (
            <HStack className="notice error" gap={3} role="alert" wrap="wrap" vAlign="center" data-testid="family-location-error">
              <p>{familyErrorMessage(read.error)}</p>
              <Button label="Try again" variant="secondary" size="sm" isLoading={read.isFetching} onClick={() => void read.refetch()} />
            </HStack>
          )}
          {members.map((member) => (
            <MemberRow
              key={member.person.userId}
              member={member}
              now={now}
              onFocus={() => member.location && setFocus((last) => ({ bounds: focusBounds(member.location!), key: (last?.key ?? 0) + 1 }))}
            />
          ))}
          {!!gadgets.length && (
            <>
              <small className="family-location-section">Gadgets</small>
              {gadgets.map((gadget) => (
                <FamilyGadgetRow key={gadget.pairingId} gadget={gadget} />
              ))}
            </>
          )}
        </FamilyHomeSheet>
      </VStack>
    </VStack>
  );
}
