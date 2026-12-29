import { t } from "./i18n/runtime";
import { lazy, Suspense, useContext, useMemo, useState } from "react";
import { useQuery } from "@tanstack/react-query";
import { Maximize2 } from "lucide-react";
import { Skeleton } from "@astryxdesign/core/Skeleton";
import { Button, Dialog, DialogHeader, HStack, VStack } from "./ui";
import { SessionContext } from "./session";
import {
  familyLibraryPhotos,
  familyTrail,
  fitBounds,
  lngLat,
  parseFamilyLink,
  photosSummary,
  placesKeys,
  span,
  trailNote,
  trailStops,
  trailSummary,
  type FamilyTrail,
  type PhotosLink,
  type TrailLink,
} from "./family-places";
import { FamilyPlacesStyles } from "./family-places-styles";
import { PersonPin } from "./FamilyLocation";
import { FamilyPhotoTile, FamilyPhotosSheet } from "./FamilySharedPhotos";
import type { MapPin } from "./FamilyMap";

// Trail and Family photo links in a Family's reply drawn in place (contracts/reply-parts.md, Trail links and Family
// photo links): each reads with the viewer's own access, as iOS FamilyTrailCard and FamilyPhotosCard do.

const FamilyMap = lazy(() => import("./FamilyMap"));

function Note({ children }: { children: string }) {
  return <p className="family-card-note">{children}</p>;
}

/** A member's route: a line through the points in order, the start as a ring and the end as their pin. */
function TrailMap({ trail, interactive }: { trail: FamilyTrail; interactive: boolean }) {
  const route = useMemo(() => trail.points.map(lngLat), [trail]);
  const pins = useMemo<MapPin[]>(
    () => (route.length ? [{ id: "end", at: route.at(-1)!, content: <PersonPin person={trail.person} size={32} /> }] : []),
    [route, trail.person],
  );
  const fit = useMemo(() => fitBounds(route), [route]);
  const [failed, setFailed] = useState(false);
  if (failed) return <Note>{t("familyReplyCards.mapCouldnTLoadThis")}</Note>;
  return (
    <Suspense fallback={<Skeleton className="family-card-skeleton" />}>
      <FamilyMap label={t("familyReplyCards.routeName", { name: trail.person.name })} pins={pins} route={route} fit={fit} fitKey="trail"
        interactive={interactive} onFailure={() => setFailed(true)} />
    </Suspense>
  );
}

/** The route large: the map to move and zoom, and the places in order with their times. */
function TrailSheet({ label, trail, onClose }: { label: string; trail: FamilyTrail; onClose: () => void }) {
  const stops = trailStops(trail);
  return (
    <Dialog isOpen onOpenChange={(open) => !open && onClose()} width={720} maxHeight="90dvh" aria-label={t("familyReplyCards.route")}>
      <DialogHeader title={t("familyReplyCards.route")} subtitle={label} onOpenChange={(open) => !open && onClose()} />
      <VStack gap={4} padding={4} data-testid="family-trail-sheet">
        <VStack className="family-sheet-map">
          <TrailMap trail={trail} interactive />
        </VStack>
        <VStack gap={2} className="family-sheet-stops" aria-label={t("familyReplyCards.placesOrder")}>
          {stops.map((stop) => (
            <HStack key={stop.start} gap={3} vAlign="start">
              <small className="family-stop-time">{span(stop.start, stop.end)}</small>
              <small className="family-stop-place grow">{stop.place}</small>
            </HStack>
          ))}
        </VStack>
      </VStack>
    </Dialog>
  );
}

function TrailCard({ label, link }: { label: string; link: TrailLink }) {
  const api = useContext(SessionContext)?.api;
  const read = useQuery({
    queryKey: placesKeys.trail(link),
    queryFn: ({ signal }) => familyTrail(api!, link, signal),
    enabled: !!api,
    staleTime: Infinity,
  });
  const [open, setOpen] = useState(false);
  const trail = read.data;
  const note = !api || read.isError ? t("familyReplyCards.couldnTLoadThisRoute") : trail ? trailNote(trail) : undefined;
  return (
    <VStack className="family-card" data-testid="family-trail-card">
      <FamilyPlacesStyles />
      <p className="family-card-title">{label}</p>
      {note ? (
        <Note>{note}</Note>
      ) : !trail ? (
        <Skeleton className="family-card-skeleton" />
      ) : (
        <>
          {/* The small map takes no gestures (the reply scrolls); a click or the button opens it large. */}
          <VStack className="family-card-map" onClick={() => setOpen(true)}>
            <TrailMap trail={trail} interactive={false} />
            <HStack className="family-card-open">
              <Button label={t("familyReplyCards.openRouteMap")} icon={<Maximize2 />} isIconOnly variant="secondary" size="sm" onClick={() => setOpen(true)} />
            </HStack>
          </VStack>
          <small>{trailSummary(trail)}</small>
          {open && <TrailSheet label={label} trail={trail} onClose={() => setOpen(false)} />}
        </>
      )}
    </VStack>
  );
}

function PhotosCard({ label, link }: { label: string; link: PhotosLink }) {
  const api = useContext(SessionContext)?.api;
  const read = useQuery({
    queryKey: placesKeys.libraryPhotos(link.ids),
    queryFn: ({ signal }) => familyLibraryPhotos(api!, link.ids, signal),
    enabled: !!api,
  });
  const [opened, setOpened] = useState<string>();
  const photos = read.data;
  return (
    <VStack className="family-card" data-testid="family-photos-card">
      <FamilyPlacesStyles />
      <p className="family-card-title">{label}</p>
      {!api || (read.isError && !photos) ? (
        <Note>{t("familyReplyCards.couldnTLoadThesePhotos")}</Note>
      ) : !photos ? (
        <Skeleton className="family-card-photos-skeleton" />
      ) : !photos.length ? (
        <Note>{t("familyReplyCards.thesePhotosAreNoLonger")}</Note>
      ) : (
        <>
          <HStack className="family-photo-row">
            {photos.map((photo) => (
              <FamilyPhotoTile key={photo.id} photo={photo} size={96} onOpen={() => setOpened(photo.id)} />
            ))}
          </HStack>
          <small>{photosSummary(photos)}</small>
          {opened && <FamilyPhotosSheet label={label} photos={photos} selected={opened} onClose={() => setOpened(undefined)} />}
        </>
      )}
    </VStack>
  );
}

/** A reply line that is only a trail or Family photo link; anything else shows its label as text. */
export function FamilyReplyCard({ address, label }: { address: string; label: string }) {
  const link = parseFamilyLink(address);
  if (!link) return <p>{label}</p>;
  return link.kind === "trail" ? <TrailCard label={label} link={link.link} /> : <PhotosCard label={label} link={link.link} />;
}
