import { t } from "./i18n/runtime";
import { useInterfaceLanguage } from "./i18n/react";
import { useEffect, useRef, useState, type ReactNode } from "react";
import { createPortal } from "react-dom";
import { AttributionControl, Map as MapLibre, Marker, NavigationControl, setWorkerUrl, type GeoJSONSource } from "maplibre-gl";
import "maplibre-gl/dist/maplibre-gl.css";
// Vite does not see the worker maplibre-gl names at run time, so the page hands it over (same origin, a module worker).
import workerUrl from "maplibre-gl/dist/maplibre-gl-worker.mjs?url";
import { VStack } from "./ui";
import { useAppearance } from "./appearance";
import { materialColors } from "./palette";
import { circleRing, type Bounds, type LngLat } from "./family-places";

// The one map of the Family's places on Web and Desktop: MapLibre with OpenFreeMap vector tiles (no key; the
// OpenStreetMap attribution comes with the tiles). Loaded only with the Location page, a trail card or a photos map.
// Points stay WGS-84: OpenStreetMap tiles need no China shift (that is for Apple's map on iOS only).

setWorkerUrl(workerUrl);

const STYLE = { light: "https://tiles.openfreemap.org/styles/positron", dark: "https://tiles.openfreemap.org/styles/dark" };

export interface MapPin {
  id: string;
  at: LngLat;
  /** What the pin draws, rendered into the map in place. */
  content: ReactNode;
  /** The pin's place over the point: a person stands on it, a photo stands above it. */
  anchor?: "bottom" | "center";
}
export interface FamilyMapProps {
  /** The map's accessible name. */
  label: string;
  pins: MapPin[];
  /** A trail: a line through the points in order and a ring at the start. */
  route?: LngLat[];
  routeColor?: string;
  reserveHomeSheet?: boolean;
  /** Rings of how unsure a point is, in metres. */
  rings?: { at: LngLat; radius: number }[];
  /** Where to look; the map moves there again whenever `fitKey` changes. */
  fit?: Bounds;
  fitKey?: string;
  /** Moves the map to a chosen place, animated; a new `key` moves it again. */
  focus?: { bounds: Bounds; key: number };
  /** False: no gestures and no controls (a card in a reply, which scrolls). */
  interactive?: boolean;
  /** Scrolling the page does not zoom the map; zooming needs a modifier key or two fingers. */
  cooperative?: boolean;
  className?: string;
  /** The map could not start (no WebGL): the caller says so in its own words. */
  onFailure?: () => void;
  onPick?: (point: LngLat) => void;
}

const EMPTY = { type: "FeatureCollection" as const, features: [] };

/** Draws the route and the rings into the current style; a style change (light, dark) clears them, so it runs again. */
function drawOverlays(map: MapLibre, route: LngLat[] | undefined, rings: FamilyMapProps["rings"], dark: boolean, routeColor?: string) {
  const color = materialColors.primary[dark ? 1 : 0];
  const stroke = routeColor ?? color;
  const routeData = route && route.length > 1
    ? { type: "FeatureCollection" as const, features: [{ type: "Feature" as const, properties: {}, geometry: { type: "LineString" as const, coordinates: route } }] }
    : EMPTY;
  const startData = route && route.length > 1
    ? { type: "FeatureCollection" as const, features: [{ type: "Feature" as const, properties: {}, geometry: { type: "Point" as const, coordinates: route[0] } }] }
    : EMPTY;
  const ringData = {
    type: "FeatureCollection" as const,
    features: (rings ?? []).map((ring) => ({
      type: "Feature" as const,
      properties: {},
      geometry: { type: "Polygon" as const, coordinates: [circleRing(ring.at, ring.radius)] },
    })),
  };
  const set = (id: string, data: unknown) => {
    const source = map.getSource(id) as GeoJSONSource | undefined;
    if (source) source.setData(data as never);
    else map.addSource(id, { type: "geojson", data: data as never });
  };
  set("impo-rings", ringData);
  set("impo-route", routeData);
  set("impo-start", startData);
  if (!map.getLayer("impo-rings"))
    map.addLayer({ id: "impo-rings", type: "fill", source: "impo-rings", paint: { "fill-color": color, "fill-opacity": 0.12 } });
  if (!map.getLayer("impo-route"))
    map.addLayer({
      id: "impo-route", type: "line", source: "impo-route",
      layout: { "line-cap": "round", "line-join": "round" },
      paint: { "line-color": stroke, "line-width": 4 },
    });
  if (!map.getLayer("impo-start"))
    map.addLayer({
      id: "impo-start", type: "circle", source: "impo-start",
      paint: { "circle-radius": 6, "circle-color": "#FFFFFF", "circle-stroke-color": stroke, "circle-stroke-width": 3 },
    });
  map.setPaintProperty("impo-route", "line-color", stroke);
  map.setPaintProperty("impo-start", "circle-stroke-color", stroke);
}

function mapPadding(host: HTMLElement | null, reserveHomeSheet: boolean) {
  if (!reserveHomeSheet || !host) return 48;
  const padding = Math.min(48, host.clientWidth / 8, host.clientHeight / 8);
  const peek = Math.min(200, Math.max(148, host.clientHeight * 0.28));
  return { top: padding, left: padding, right: padding, bottom: padding + Math.min(peek, host.clientHeight / 2) };
}

export default function FamilyMap({
  label, pins, route, routeColor, reserveHomeSheet = false, rings, fit, fitKey, focus,
  interactive = true, cooperative = false, className = "", onFailure, onPick,
}: FamilyMapProps) {
  const { language } = useInterfaceLanguage();
  const host = useRef<HTMLElement | null>(null);
  const [map, setMap] = useState<MapLibre>();
  const [loaded, setLoaded] = useState(false);
  const { resolved } = useAppearance();
  const dark = resolved === "dark";
  const styleShown = useRef<string>(undefined);
  const savedCamera = useRef<{ center: LngLat; zoom: number }>(undefined);
  const lastFit = useRef<string>(undefined);
  const lastFocus = useRef<FamilyMapProps["focus"]>(undefined);
  const failed = useRef(onFailure);
  failed.current = onFailure;
  // Pins live in elements the map positions; React draws into them.
  const elements = useRef(new Map<string, { element: HTMLElement; marker: Marker }>());
  const [, setPinsVersion] = useState(0);

  // One map per mount. The first fit is the start position, so the map never shows the whole world first.
  useEffect(() => {
    if (!host.current) return;
    let created: MapLibre;
    try {
      created = new MapLibre({
        container: host.current as HTMLElement,
        style: STYLE[dark ? "dark" : "light"],
        ...(savedCamera.current ?? (fit ? { bounds: fit, fitBoundsOptions: { padding: mapPadding(host.current, reserveHomeSheet) } } : { center: [0, 20], zoom: 1 })),
        interactive,
        cooperativeGestures: cooperative,
        attributionControl: false,
        locale: {
          "NavigationControl.ZoomIn": t("map.zoomIn"),
          "NavigationControl.ZoomOut": t("map.zoomOut"),
          "AttributionControl.ToggleAttribution": t("map.disclaimer"),
          "AttributionControl.MapFeedback": t("map.feedback"),
          "CooperativeGesturesHandler.WindowsHelpText": t("map.cooperativeWheel", { modifier: "Ctrl" }),
          "CooperativeGesturesHandler.MacHelpText": t("map.cooperativeWheel", { modifier: "⌘" }),
          "CooperativeGesturesHandler.MobileHelpText": t("map.cooperativeTouch"),
        },
        dragRotate: false,
        pitchWithRotate: false,
        touchPitch: false,
      });
    } catch {
      failed.current?.();
      return;
    }
    styleShown.current = STYLE[dark ? "dark" : "light"];
    created.touchZoomRotate.disableRotation();
    created.addControl(new AttributionControl({ compact: true }), "bottom-right");
    if (interactive) created.addControl(new NavigationControl({ showCompass: false }), "top-right");
    created.on("style.load", () => setLoaded(true));
    created.on("error", (event) => {
      // A tile or a glyph that fails is retried by the map; only a context that cannot start is a failure.
      if (String(event.error?.message ?? "").includes("WebGL")) failed.current?.();
    });
    setMap(created);
    const markers = elements.current;
    return () => {
      if (reserveHomeSheet) savedCamera.current = { center: created.getCenter().toArray(), zoom: created.getZoom() };
      for (const { marker } of markers.values()) marker.remove();
      markers.clear();
      created.remove();
      setMap(undefined);
      setLoaded(false);
    };
  }, [language]);

  // Light or dark follows the app's appearance.
  useEffect(() => {
    const style = STYLE[dark ? "dark" : "light"];
    if (!map || styleShown.current === style) return;
    styleShown.current = style;
    setLoaded(false);
    map.setStyle(style);
  }, [map, dark]);

  useEffect(() => {
    if (map && loaded) drawOverlays(map, route, rings, dark, routeColor);
  }, [map, loaded, route, rings, dark, routeColor]);

  useEffect(() => {
    if (!map || !onPick) return;
    const pick = ({ lngLat }: { lngLat: { wrap(): { lng: number; lat: number } } }) => {
      const { lng, lat } = lngLat.wrap();
      onPick([lng, lat]);
    };
    map.on("click", pick);
    return () => { map.off("click", pick); };
  }, [map, onPick]);

  // Pins: one element and marker per id, moved in place when a point changes.
  useEffect(() => {
    if (!map) return;
    const current = elements.current;
    const ids = new Set(pins.map((pin) => pin.id));
    let changed = false;
    for (const [id, entry] of current)
      if (!ids.has(id)) {
        entry.marker.remove();
        current.delete(id);
        changed = true;
      }
    for (const pin of pins) {
      const entry = current.get(pin.id);
      if (entry) entry.marker.setLngLat(pin.at);
      else {
        const element = document.createElement("span");
        element.className = "family-map-pin";
        const marker = new Marker({ element, anchor: pin.anchor ?? "bottom" }).setLngLat(pin.at).addTo(map);
        current.set(pin.id, { element, marker });
        changed = true;
      }
    }
    if (changed) setPinsVersion((version) => version + 1);
  }, [map, pins]);

  // A new set of places: show them all.
  useEffect(() => {
    if (map && fit && (!reserveHomeSheet || lastFit.current !== fitKey))
      map.fitBounds(fit, { padding: mapPadding(host.current, reserveHomeSheet), animate: false });
    if (map) lastFit.current = fitKey;
    // `fitKey` names the set; the bounds of the same set can change without moving the map away from the person.
  }, [map, fitKey]);

  useEffect(() => {
    if (map && focus && (!reserveHomeSheet || lastFocus.current !== focus))
      map.fitBounds(focus.bounds, { padding: mapPadding(host.current, reserveHomeSheet), duration: 350 });
    if (map) lastFocus.current = focus;
  }, [map, focus, reserveHomeSheet]);

  return (
    <VStack ref={host} className={`family-map ${className}`} role="region" aria-label={label}>
      {pins.map((pin) => {
        const entry = elements.current.get(pin.id);
        return entry ? createPortal(pin.content, entry.element, pin.id) : null;
      })}
    </VStack>
  );
}
