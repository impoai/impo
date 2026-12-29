import { useEffect, useRef, useState } from "react";
import { createRoot } from "react-dom/client";
import { Button } from "@astryxdesign/core/Button";
import { HStack, VStack } from "@astryxdesign/core/Layout";
import { Link } from "@astryxdesign/core/Link";
import { Text } from "@astryxdesign/core/Text";
import { Spinner } from "@astryxdesign/core/Spinner";
import { ArrowUpRight, Scan } from "lucide-react";
import { googleMapsSearch } from "../src/reply-cards";
import { isMapLaunch, mapLanguage, mapProtocol, validMapSender, type MapLaunch } from "../src/reply-map-viewer";
import { loadMaps, placeDetails, showMap } from "./google";
import "@astryxdesign/core/reset.css";
import "@astryxdesign/core/astryx.css";
import "../src/generated/impo.css";

declare const __MAP_LABELS__: Record<string, {
  fit: string; open: string; loading: string; unavailable: string; focus: string; title: string;
}>;

function Viewer({ launch }: { launch: MapLaunch }) {
  const { places, language } = launch;
  const labels = __MAP_LABELS__[language];
  const canvas = useRef<HTMLDivElement>(null);
  const cards = useRef<HTMLDivElement>(null);
  const hosts = useRef<(HTMLElement | null)[]>([]);
  const controller = useRef<ReturnType<typeof showMap>>(undefined);
  const [state, setState] = useState<"loading" | "ready" | "failed">("loading");
  const [missing, setMissing] = useState<number[]>([]);
  const [selected, setSelected] = useState(launch.index);
  const selection = useRef(launch.index);

  function focus(index: number) {
    selection.current = index;
    setSelected(index);
    controller.current?.focus(index);
  }

  function choose(index: number) {
    focus(index);
    cards.current?.children[index]?.scrollIntoView({ inline: "center", block: "nearest" });
  }

  useEffect(() => {
    const rail = cards.current!;
    let started = false;
    let settle: number;
    function onScroll() {
      if (!started) return;
      clearTimeout(settle);
      settle = window.setTimeout(() => {
        if (!started) return;
        const center = rail.scrollLeft + rail.clientWidth / 2;
        const distances = Array.from(rail.children, card => Math.abs((card as HTMLElement).offsetLeft + card.clientWidth / 2 - center));
        const nearest = distances.indexOf(Math.min(...distances));
        if (nearest !== selection.current && controller.current) focus(nearest);
      }, 140);
    }
    rail.addEventListener("scroll", onScroll);
    const fail = () => setState("failed");
    const timer = window.setTimeout(fail, 20000);
    async function load() {
      await loadMaps(language, fail);
      const points = await Promise.all(places.map(async (place, i) => {
        const host = hosts.current[i]!;
        const point = await Promise.race([
          placeDetails(host, place).catch(() => undefined),
          new Promise<undefined>(resolve => setTimeout(resolve, 10000)),
        ]);
        if (!point) setMissing(old => [...old, i]);
        return point;
      }));
      const view = showMap(canvas.current!, launch, points, choose);
      if (!view) return fail();
      controller.current = view;
      google.maps.event.addListenerOnce(view.map, "idle", () => {
        window.clearTimeout(timer);
        setState(previous => previous === "failed" ? previous : "ready");
        if (launch.index >= 0) rail.children[launch.index]?.scrollIntoView({ inline: "center", block: "nearest" });
        requestAnimationFrame(() => { started = true; });
      });
    }
    void load().catch(fail);
    return () => {
      clearTimeout(timer);
      clearTimeout(settle);
      rail.removeEventListener("scroll", onScroll);
    };
  }, [launch, language, places]);

  return (
    <VStack gap={0} style={{ position: "fixed", inset: 0, backgroundColor: "var(--color-background-muted)" }}>
      <VStack style={{ position: "relative", flex: 1, minHeight: 0 }}>
        <VStack ref={canvas} style={{ position: "absolute", inset: 0 }} aria-label={labels.title} />
        {state === "ready" ? (
          <Button isIconOnly label={labels.fit} tooltip={labels.fit} icon={<Scan />} size="lg"
            style={{ position: "absolute", top: "var(--spacing-3)", left: "var(--spacing-3)", borderRadius: "var(--radius-full)",
              backgroundColor: "var(--color-background-surface)", boxShadow: "var(--shadow-med)" }}
            onClick={() => focus(-1)} />
        ) : (
          <VStack hAlign="center" vAlign="center" role="status" padding={4}
            style={{ position: "absolute", inset: 0, backgroundColor: "var(--color-background-muted)" }}>
            {state === "loading" ? <Spinner label={labels.loading} /> : <Text>{labels.unavailable}</Text>}
          </VStack>
        )}
      </VStack>
      <HStack ref={cards} gap={3} paddingBlock={3} vAlign="start" aria-label={labels.title}
        style={{ overflowX: "auto", scrollSnapType: "x mandatory", overscrollBehaviorX: "contain", position: "relative",
          paddingInline: "max(var(--spacing-3), calc((100% - 28rem) / 2))", maxHeight: "46dvh", flexShrink: 0 }}>
        {places.map((label, i) => {
          const available = state === "ready" && !missing.includes(i);
          return (
            <VStack key={i} gap={2} style={{ flex: "0 0 min(91vw, 28rem)", minWidth: 0, scrollSnapAlign: "center" }}>
              <HStack gap={2} vAlign="center">
                <Button label={`${labels.focus} · ${i + 1}. ${label}`}
                  variant={selected === i ? "primary" : "ghost"} isDisabled={!available}
                  style={{ flex: 1, minWidth: 0, justifyContent: "flex-start" }}
                  onClick={() => choose(i)}>
                  <Text type="label" color="inherit" style={{ overflow: "hidden", textOverflow: "ellipsis", whiteSpace: "nowrap" }}>
                    {i + 1}. {label}
                  </Text>
                </Button>
                <Link href={googleMapsSearch(label)} tooltip={labels.open} target="_blank" referrerPolicy="no-referrer"
                  aria-label={`${labels.open} · ${label}`} style={{ padding: "var(--spacing-2)" }}>
                  <ArrowUpRight size="1.15em" />
                </Link>
              </HStack>
              <VStack ref={node => { hosts.current[i] = node; }} />
            </VStack>
          );
        })}
      </HStack>
    </VStack>
  );
}

function receive(event: MessageEvent) {
  const embedded = window.parent !== window;
  if (event.source !== window.parent || !validMapSender(event.origin, embedded) || !isMapLaunch(event.data)) return;
  window.removeEventListener("message", receive);
  const launch = { ...event.data, language: mapLanguage(event.data.language) };
  document.documentElement.lang = launch.language;
  document.documentElement.style.colorScheme = launch.appearance;
  if (embedded) {
    const send = (action: string) => window.parent.postMessage({ type: mapProtocol, action }, event.origin);
    send("ready");
    window.addEventListener("keydown", event => {
      if (event.key === "Escape" && !event.defaultPrevented) send("close");
    });
  }
  createRoot(document.getElementById("root")!).render(<Viewer launch={launch} />);
}
window.addEventListener("message", receive);
document.documentElement.dataset.placeMap = mapProtocol;
