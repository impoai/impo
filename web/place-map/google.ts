import type { MapLaunch } from "../src/reply-map-viewer";

declare const __MAP_BROWSER_KEY__: string;
declare const __MAP_ID__: string;

export async function loadMaps(language: string, fail: () => void) {
  await new Promise<void>((resolve, reject) => {
    const script = document.createElement("script");
    const url = new URL("https://maps.googleapis.com/maps/api/js");
    url.search = new URLSearchParams({
      key: __MAP_BROWSER_KEY__, language, loading: "async", v: "weekly",
      auth_referrer_policy: "origin", callback: "impoMapsReady",
    }).toString();
    Object.assign(window, { impoMapsReady: resolve, gm_authFailure: fail });
    script.src = url.href;
    script.onerror = () => reject();
    document.head.append(script);
  });
  await Promise.all(["maps", "places", "marker"].map(name => google.maps.importLibrary(name)));
}

export async function placeDetails(host: HTMLElement, label: string) {
  const { places } = await google.maps.places.Place.searchByText({
    textQuery: label, fields: ["id"], maxResultCount: 1,
  });
  const id = places[0]?.id;
  if (!id) return;
  const details = new google.maps.places.PlaceDetailsCompactElement({
    orientation: "HORIZONTAL", truncationPreferred: true,
  });
  const loaded = new Promise<google.maps.LatLng | undefined>(resolve => {
    details.addEventListener("gmp-load", () => resolve(details.place?.location ?? undefined), { once: true });
    details.addEventListener("gmp-error", () => resolve(undefined), { once: true });
  });
  details.append(new google.maps.places.PlaceDetailsPlaceRequestElement({ place: id }));
  for (const field of ["media", "name", "rating", "type", "attribution"]) {
    details.append(document.createElement(`gmp-place-${field}`));
  }
  details.style.width = "100%";
  host.replaceChildren(details);
  const point = await Promise.race([loaded, new Promise<undefined>(resolve => setTimeout(resolve, 1200))]);
  if (point) return point;
  const { place } = await places[0].fetchFields({ fields: ["location"] });
  return place.location ?? undefined;
}

type Point = google.maps.LatLng | undefined;

export function showMap(host: HTMLElement, launch: MapLaunch, points: Point[], select: (index: number) => void) {
  const visible = points.filter((p): p is google.maps.LatLng => !!p);
  if (!visible.length) return;
  const map = new google.maps.Map(host, {
    center: visible[0], zoom: 16, mapId: __MAP_ID__,
    colorScheme: launch.appearance === "dark" ? google.maps.ColorScheme.DARK : google.maps.ColorScheme.LIGHT,
    gestureHandling: "greedy", fullscreenControl: false, mapTypeControl: false,
    streetViewControl: false, cameraControl: false, zoomControl: true,
  });
  const bounds = new google.maps.LatLngBounds();
  const markers = points.map((position, i) => {
    if (!position) return;
    bounds.extend(position);
    const marker = new google.maps.marker.AdvancedMarkerElement({
      map, position, title: `${i + 1}. ${launch.places[i]}`, gmpClickable: true,
    });
    marker.addEventListener("gmp-click", () => select(i));
    return marker;
  });
  function focus(index: number) {
    markers.forEach((marker, i) => {
      if (!marker) return;
      const active = i === index;
      marker.zIndex = active ? markers.length : i;
      marker.replaceChildren(new google.maps.marker.PinElement({
        glyphText: String(i + 1), scale: active ? 1.35 : 1.1,
        ...(active ? { background: "var(--color-background-inverted)", glyphColor: "var(--color-background-surface)",
          borderColor: "var(--color-background-surface)" } : {}),
      }));
    });
    const point = points[index];
    if (point) {
      map.panTo(point);
      if ((map.getZoom() ?? 0) < 16) map.setZoom(16);
    } else if (bounds.getNorthEast().equals(bounds.getSouthWest())) {
      map.setCenter(visible[0]);
      map.setZoom(16);
    } else {
      map.fitBounds(bounds, { top: 76, left: 38, right: 50, bottom: 46 });
    }
  }
  focus(launch.index);
  return { map, focus };
}
