import { GroupRulesList } from "./GroupRulesList";
import { t } from "./i18n/runtime";
import { featureNames } from "./feature-names";
import { lazy, Suspense, useEffect, useMemo, useRef, useState } from "react";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { Smartphone } from "lucide-react";
import { Thumbnail } from "@astryxdesign/core/Thumbnail";
import { Spinner } from "@astryxdesign/core/Spinner";
import { ToggleButton, ToggleButtonGroup } from "@astryxdesign/core/ToggleButton";
import { Button, Dialog, DialogHeader, ErrorNotice, Eyebrow, HStack, TopBar, VStack } from "./ui";
import { useSession } from "./session";
import { useFamily, useSpaceLine } from "./FamilyContext";
import { useThumbnail } from "./family-photo-files";
import {
  canRemoveSharedPhoto,
  familyLibrary,
  isLocated,
  keptMember,
  libraryEmpty,
  libraryTruncated,
  lngLat,
  MAP_PHOTO_LIMIT,
  photoBounds,
  photoCaption,
  photoPeople,
  photosOf,
  placesKeys,
  removeSharedPhoto,
  sharingLine,
  type FamilyLibraryPhoto,
} from "./family-places";
import { FamilyPlacesStyles } from "./family-places-styles";
import type { MapPin } from "./FamilyMap";

const FamilyMap = lazy(() => import("./FamilyMap"));

/** A shared photo's thumbnail as a tile: Astryx draws the frame, the loading shimmer and the placeholder. */
export function FamilyPhotoTile({ photo, onOpen, size }: { photo: FamilyLibraryPhoto; onOpen?: () => void; size?: number }) {
  const { src, failed } = useThumbnail(photo.thumbnail);
  const caption = photoCaption(photo);
  return (
    <Thumbnail
      src={failed ? undefined : src}
      alt={caption}
      label={caption}
      isLoading={!src && !failed}
      onClick={onOpen}
      style={size ? { width: size } : undefined}
      data-testid="family-photo"
    />
  );
}

/** Where photos were taken: each located photo as its thumbnail standing on its point. */
export function FamilyPhotosMap({ photos, onSelect, className, cooperative }: {
  photos: FamilyLibraryPhoto[]; onSelect: (id: string) => void; className: string; cooperative?: boolean;
}) {
  const [failed, setFailed] = useState(false);
  const shown = useMemo(() => photos.filter(isLocated).slice(0, MAP_PHOTO_LIMIT), [photos]);
  const pins = useMemo<MapPin[]>(
    () => shown.map((photo) => ({
      id: photo.id, at: lngLat(photo), anchor: "bottom",
      content: (
        <VStack className="family-map-photo">
          <FamilyPhotoTile photo={photo} onOpen={() => onSelect(photo.id)} />
        </VStack>
      ),
    })),
    [shown, onSelect],
  );
  const fit = useMemo(() => photoBounds(shown.map(lngLat)), [shown]);
  if (!shown.length || failed) return null;
  return (
    <VStack className={className} data-testid="family-photos-map">
      <Suspense fallback={<Spinner size="md" label={t("familyLocation.loadingMap")} />}>
        <FamilyMap label={t("familySharedPhotos.whereThesePhotosWereTaken")} pins={pins} fit={fit} fitKey={shown.map((photo) => photo.id).join(",")}
          cooperative={cooperative} onFailure={() => setFailed(true)} />
      </Suspense>
    </VStack>
  );
}

/**
 * The photos large: a map of where they were taken (when any has a place) and each photo with who, when and where.
 * Choosing a photo on the map scrolls to it (iOS FamilyPhotosSheet).
 */
export function FamilyPhotosSheet({ label, photos, selected, onClose }: {
  label: string; photos: FamilyLibraryPhoto[]; selected: string; onClose: () => void;
}) {
  const { api } = useSession();
  const cache = useQueryClient();
  const sharing = useFamily(!!api.owner).data?.family?.photoSharing;
  const list = useRef<HTMLElement | null>(null);
  // Only the list scrolls (it is the photos' offset parent); the map stays in view above it.
  const reveal = (id: string, smooth: boolean) => {
    const scroller = list.current, photo = scroller?.querySelector<HTMLElement>(`[data-photo-id="${CSS.escape(id)}"]`);
    if (scroller && photo) scroller.scrollTo({ top: photo.offsetTop, behavior: smooth ? "smooth" : "instant" });
  };
  useEffect(() => {
    const frame = requestAnimationFrame(() => reveal(selected, false));
    return () => cancelAnimationFrame(frame);
  }, [selected]);
  async function remove(photo: FamilyLibraryPhoto) {
    if (!api.owner || !canRemoveSharedPhoto(photo, sharing)) return;
    await removeSharedPhoto(api, photo.id);
    await cache.cancelQueries({ queryKey: placesKeys.library });
    if (api.controller.signal.aborted) return;
    const withoutPhoto = (photos: FamilyLibraryPhoto[]) => photos.filter((item) => item.id !== photo.id);
    cache.setQueryData<Awaited<ReturnType<typeof familyLibrary>>>(placesKeys.library, (data) =>
      data && { ...data, photos: withoutPhoto(data.photos) });
    cache.setQueriesData<FamilyLibraryPhoto[]>({ queryKey: [...placesKeys.library, "ids"] }, (data) => data && withoutPhoto(data));
    void cache.invalidateQueries({ queryKey: placesKeys.library });
  }
  return (
    <Dialog isOpen onOpenChange={(open) => !open && onClose()} width={720} maxHeight="90dvh" aria-label={featureNames.photoRecap}>
      <DialogHeader title={featureNames.photoRecap} subtitle={label} onOpenChange={(open) => !open && onClose()} />
      <VStack gap={4} padding={4} className="family-sheet" data-testid="family-photos-sheet">
        <FamilyPhotosMap photos={photos} onSelect={(id) => reveal(id, true)} className="family-sheet-map" />
        <VStack ref={list} gap={5} className="family-sheet-list">
          {photos.map((photo) => (
            <SheetPhoto key={photo.id} photo={photo} remove={api.owner && canRemoveSharedPhoto(photo, sharing) ? () => remove(photo) : undefined} />
          ))}
        </VStack>
      </VStack>
    </Dialog>
  );
}

function SheetPhoto({ photo, remove }: { photo: FamilyLibraryPhoto; remove?: () => Promise<void> }) {
  const { src, failed } = useThumbnail(photo.thumbnail);
  const caption = photoCaption(photo);
  const { width, height } = photo.thumbnail;
  const [confirming, setConfirming] = useState(false);
  const [removing, setRemoving] = useState(false);
  const [error, setError] = useState<unknown>();
  return (
    <VStack gap={1} data-photo-id={photo.id}>
      {/* The frame keeps the photo's shape: as wide as the sheet, or narrower when 60% of the window height stops it. */}
      <VStack className="family-sheet-photo" style={{ aspectRatio: `${Math.max(1, width)} / ${Math.max(1, height)}`, ["--photo-ratio" as string]: Math.max(1, width) / Math.max(1, height) }}>
        {src && !failed ? <img src={src} alt={caption} width={width} height={height} /> : failed ? null : <Spinner size="md" label={t("familySharedPhotos.loadingPhoto")} />}
      </VStack>
      <HStack gap={2} vAlign="center" hAlign="between" wrap="wrap">
        <small>{caption}</small>
        {remove && !confirming && <Button label={t("familySharedPhotos.removeFromGroup")} variant="ghost" size="sm"
          onClick={() => { setError(undefined); setConfirming(true); }} />}
      </HStack>
      {remove && confirming && <VStack gap={2} className="notice">
        <p>{t("familySharedPhotos.removeSharedCopy")}</p>
        {!!error && <ErrorNotice error={error} />}
        <HStack gap={2} wrap="wrap">
          <Button label={t("settings.cancel")} variant="ghost" size="sm" isDisabled={removing} onClick={() => setConfirming(false)} />
          <Button label={t("familySharedPhotos.removeFromGroup")} variant="destructive" size="sm" isLoading={removing}
            onClick={async () => {
              setRemoving(true);
              setError(undefined);
              try { await remove(); setConfirming(false); }
              catch (failure) { setError(failure); }
              finally { setRemoving(false); }
            }} />
        </HStack>
      </VStack>}
    </VStack>
  );
}

/** A choice of everyone or one member who shares (iOS chips). */
function PeopleChips({ photos, member, onChange }: { photos: FamilyLibraryPhoto[]; member?: string; onChange: (member?: string) => void }) {
  const people = photoPeople(photos);
  if (people.length < 2) return null;
  return (
    <HStack className="family-people">
      <ToggleButtonGroup label={t("familySharedPhotos.whosePhotos")} value={member ?? "everyone"} onChange={(value) => onChange(typeof value === "string" && value !== "everyone" ? value : undefined)}>
        <ToggleButton value="everyone" label={t("familySharedPhotos.everyone")} />
        {people.map((person) => (
          <ToggleButton key={person.userId} value={person.userId} label={person.self ? t("settings.you") : person.name} />
        ))}
      </ToggleButtonGroup>
    </HStack>
  );
}

/**
 * What everyone in the Family shares, newest first: a map of where the photos were taken and a grid, for everyone or
 * one member (`GET /family/library`). Choosing a photo opens the photos large.
 */
export function FamilyLibraryGallery({ family }: { family: string }) {
  const { api } = useSession();
  const read = useQuery({ queryKey: placesKeys.library, queryFn: ({ signal }) => familyLibrary(api, signal) });
  const [chosen, setChosen] = useState<string>();
  const [opened, setOpened] = useState<string>();
  const all = read.data?.photos ?? [];
  const member = keptMember(all, chosen);
  const photos = useMemo(() => photosOf(all, member), [all, member]);
  const sheetLabel = t("familySharedPhotos.sharedFamily", { family });
  return (
    <VStack gap={3} data-testid="family-library">
      <Eyebrow>{sheetLabel}</Eyebrow>
      {read.isPending ? (
        <VStack padding={6} hAlign="center">
          <Spinner size="md" label={t("familySharedPhotos.loadingGroupSPhotos")} />
        </VStack>
      ) : !read.data ? (
        <HStack className="notice error" gap={3} role="alert" wrap="wrap" vAlign="center">
          <p>{t("familySharedPhotos.couldnTLoadGroupS")}</p>
          <Button label={t("app.tryAgain")} variant="secondary" size="sm" isLoading={read.isFetching} onClick={() => void read.refetch()} />
        </HStack>
      ) : !all.length ? (
        <p className="muted" data-testid="family-library-empty">{libraryEmpty(family)}</p>
      ) : (
        <>
          <PeopleChips photos={all} member={member} onChange={setChosen} />
          <FamilyPhotosMap photos={photos} onSelect={setOpened} className="family-photos-map" cooperative />
          <VStack className="family-photo-grid" aria-label={sheetLabel}>
            {photos.map((photo) => (
              <FamilyPhotoTile key={photo.id} photo={photo} onOpen={() => setOpened(photo.id)} />
            ))}
          </VStack>
          {read.data.truncated && <small className="muted">{libraryTruncated()}</small>}
        </>
      )}
      {opened && photos.some((photo) => photo.id === opened) && (
        <FamilyPhotosSheet label={sheetLabel} photos={photos} selected={opened} onClose={() => setOpened(undefined)} />
      )}
    </VStack>
  );
}

/**
 * A Family's Photos page, opened from the sidebar row where Personal lists Photo Recap
 * (contracts/family-everyday.md, Shared photos): the photos its people share. Sharing one's own photos needs a photo
 * library, so it starts in Impo on iPhone; this page says how, and what the person's iPhone shares now.
 */
export function FamilySharedPhotosPage() {
  const space = useSpaceLine();
  const family = space ?? t("common.yourGroup");
  const sharing = sharingLine(useFamily().data?.family?.photoSharing, family);
  return (
    <VStack className="family-photos-page" gap={0} data-testid="family-photos">
      <FamilyPlacesStyles />
      <TopBar title={featureNames.photoRecap} space={space} />
      <VStack className="page" gap={6}>
        <VStack className="surface tinted" gap={2} data-testid="family-photos-sharing">
          <HStack gap={3} vAlign="start">
            <Smartphone className="row-icon" strokeWidth={1.5} aria-hidden />
            <VStack gap={2} className="grow">
              <h3>{sharing.title}</h3>
              <GroupRulesList kind="photo" />
              {sharing.detail && <small className="muted">{sharing.detail}</small>}
            </VStack>
          </HStack>
        </VStack>
        <FamilyLibraryGallery family={family} />
      </VStack>
    </VStack>
  );
}
