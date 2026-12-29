import { useCallback, useContext, useEffect, useLayoutEffect, useRef, useState } from "react";
import { Card } from "@astryxdesign/core/Card";
import { Carousel } from "@astryxdesign/core/Carousel";
import { Link } from "@astryxdesign/core/Link";
import { Spinner } from "@astryxdesign/core/Spinner";
import { ArrowUpRight, Maximize2 } from "lucide-react";
import { useAppearance } from "./appearance";
import { useBlobURL } from "./DeliveredImageGallery";
import { interfaceLanguage, t } from "./i18n/runtime";
import { useNearScreen } from "./near-screen";
import { googleMapsSearch } from "./reply-cards";
import { mapCaption, mapOrigin, mapProtocol, type MapLaunch } from "./reply-map-viewer";
import { SessionContext } from "./session";
import { Button, Dialog, DialogHeader, HStack, Text, VStack } from "./ui";

function MapDetail({ launch, close }: { launch: MapLaunch; close: () => void }) {
  const frame = useRef<HTMLIFrameElement>(null);
  const [state, setState] = useState<"loading" | "ready" | "failed">("loading");
  const title = mapCaption(launch.places, t("replyMap.title"));
  useLayoutEffect(() => {
    function receive(event: MessageEvent) {
      if (event.source !== frame.current?.contentWindow || event.origin !== mapOrigin || event.data?.type !== mapProtocol) return;
      if (event.data.action === "close") close();
      if (event.data.action === "ready") setState("ready");
    }
    window.addEventListener("message", receive);
    return () => window.removeEventListener("message", receive);
  }, [close]);
  useEffect(() => {
    if (state !== "loading") return;
    const retry = window.setInterval(() => frame.current?.contentWindow?.postMessage(launch, mapOrigin), 500);
    const timeout = window.setTimeout(() => setState("failed"), 18000);
    return () => {
      window.clearInterval(retry);
      window.clearTimeout(timeout);
    };
  }, [launch, state]);
  const onOpenChange = (open: boolean) => { if (!open) close(); };
  return (
    <Dialog isOpen variant="fullscreen" padding={0} maxHeight="100dvh" aria-label={title} onOpenChange={onOpenChange}>
      <VStack paddingInline={4} paddingBlock={3}>
        <DialogHeader title={title} onOpenChange={onOpenChange} />
      </VStack>
      {state === "failed" ? (
        <VStack gap={4} padding={4}>
          <Text>{t("replyMap.detailError")}</Text>
          {launch.places.map((place, i) => (
            <Link key={i} href={googleMapsSearch(place)} target="_blank" referrerPolicy="no-referrer">
              {i + 1}. {place} <ArrowUpRight size="1em" />
            </Link>
          ))}
        </VStack>
      ) : (
        <VStack style={{ position: "relative", flex: 1, minHeight: 0 }}>
          <iframe ref={frame} title={t("replyMap.title")} src={mapOrigin + "/"} referrerPolicy="no-referrer"
            sandbox="allow-scripts allow-same-origin allow-popups allow-popups-to-escape-sandbox"
            allow="geolocation 'none'; camera 'none'; microphone 'none'"
            onLoad={() => frame.current?.contentWindow?.postMessage(launch, mapOrigin)}
            onError={() => setState("failed")} style={{ width: "100%", border: 0, flex: 1 }} />
          {state === "loading" && (
            <VStack hAlign="center" vAlign="center" style={{ position: "absolute", inset: 0 }}>
              <Spinner label={t("familyLocation.loadingMap")} />
            </VStack>
          )}
        </VStack>
      )}
    </Dialog>
  );
}

export function ReplyMapCard({ messageID, places }: { messageID?: string; places: string[] }) {
  const api = useContext(SessionContext)?.api;
  const { resolved } = useAppearance();
  const card = useRef<HTMLDivElement>(null);
  const visible = useNearScreen(card, 0, !!messageID && !!api);
  const [image, setImage] = useState<Blob | null>();
  const url = useBlobURL(image ?? undefined);
  const [launch, setLaunch] = useState<MapLaunch>();
  const close = useCallback(() => setLaunch(undefined), []);
  useEffect(() => {
    setImage(undefined);
    if (!visible || !messageID || !api) return;
    const controller = new AbortController();
    const { signal } = controller;
    void api.replyMap(messageID, places, signal, resolved).then(
      (blob) => { if (!signal.aborted) setImage(blob); },
      () => { if (!signal.aborted) setImage(null); },
    );
    return () => controller.abort();
  }, [api, messageID, places, visible, resolved]);

  const title = mapCaption(places, t("replyMap.title"));
  const external = t("replyMap.open");
  function expand(index: number) {
    if (api && messageID && image && url) setLaunch({ type: mapProtocol, index, places, appearance: resolved, language: interfaceLanguage() });
  }
  return (
    <Card ref={card} variant="muted" padding={0} aria-label={title} style={{ overflow: "hidden", width: "100%", minWidth: 0 }}>
      <VStack gap={0} style={{ minWidth: 0 }}>
        <VStack gap={1} paddingInline={4} paddingBlock={3}>
          <Text type="label" weight="semibold" maxLines={2}>{title}</Text>
          <Text type="supporting" color="secondary">{t("replyMap.count", { count: places.length })}</Text>
        </VStack>
        {image && url ? (
          <VStack style={{ position: "relative" }}>
            <img src={url} alt={t("replyMap.title")} style={{ width: "100%", height: "auto", display: "block" }}
              onError={() => setImage(null)} />
            <Button label={t("replyMap.expand")} variant="ghost" onClick={() => expand(-1)}
              style={{ position: "absolute", inset: 0, width: "100%", height: "100%", borderRadius: 0 }}>
              <HStack padding={2} style={{ position: "absolute", insetInlineEnd: "var(--spacing-3)", top: "var(--spacing-3)",
                backgroundColor: "var(--color-background-surface)", color: "var(--color-text-primary)", borderRadius: "var(--radius-full)", boxShadow: "var(--shadow-med)" }}>
                <Maximize2 size="1.2em" aria-hidden="true" />
              </HStack>
            </Button>
          </VStack>
        ) : image === null ? (
          <VStack paddingInline={4}>
            <Text type="supporting" color="secondary">{t("replyMap.unavailable")}</Text>
          </VStack>
        ) : api && messageID && (
          <VStack vAlign="center" hAlign="center" style={{ aspectRatio: "400 / 304" }}>
            <Spinner label={t("familyLocation.loadingMap")} />
          </VStack>
        )}
        <VStack padding={3} style={{ containerType: "inline-size", minWidth: 0 }}>
          <Carousel gap={2} hasSnap hasEdgeFade={false} aria-label={t("replyMap.count", { count: places.length })}>
            {places.map((place, i) => {
              const [name, ...area] = place.split(/[,，]/).map(s => s.trim()).filter(Boolean);
              const search = googleMapsSearch(place);
              return (
                <Card key={i} padding={1} width={places.length === 1 ? "100cqi" : "min(88cqi, 24rem)"}>
                  <HStack gap={1} vAlign="center">
                    <Button label={`${image ? t("replyMap.focus") : external} · ${i + 1}. ${place}`} variant="ghost"
                      {...(image && url ? { onClick: () => expand(i) } : { href: search, target: "_blank", rel: "noopener noreferrer" })}
                      style={{ minWidth: 0, height: "auto", padding: "var(--spacing-2)", borderRadius: "var(--radius-md)", flex: 1, justifyContent: "flex-start" }}>
                      <HStack gap={3} vAlign="center" style={{ minWidth: 0, width: "100%" }}>
                        <VStack hAlign="center" vAlign="center" style={{ width: "var(--spacing-8)", aspectRatio: "1",
                          borderRadius: "var(--radius-full)", backgroundColor: "var(--color-background-inverted)", flexShrink: 0 }}>
                          <Text weight="semibold" style={{ color: "var(--color-background-surface)" }}>{i + 1}</Text>
                        </VStack>
                        <VStack gap={1} style={{ textAlign: "start", minWidth: 0, whiteSpace: "normal", overflowWrap: "anywhere" }}>
                          <Text weight="semibold" type="label" maxLines={2}>{name || place}</Text>
                          {area.length > 0 && <Text type="supporting" color="secondary" maxLines={2}>{area.join(", ")}</Text>}
                        </VStack>
                      </HStack>
                    </Button>
                    <Button isIconOnly icon={<ArrowUpRight />} variant="ghost" size="lg" label={`${external} · ${place}`}
                      tooltip={external} href={search} target="_blank" rel="noopener noreferrer" />
                  </HStack>
                </Card>
              );
            })}
          </Carousel>
        </VStack>
      </VStack>
      {launch && <MapDetail launch={launch} close={close} />}
    </Card>
  );
}
