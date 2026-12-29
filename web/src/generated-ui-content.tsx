import { t } from "./i18n/runtime";
import {
  createElement,
  useEffect,
  useMemo,
  useRef,
  useState,
  type ReactNode,
} from "react";
import { parseDocument } from "htmlparser2";
import type { ComponentSnapshot } from "@impoai/agenui-web";
import { Table } from "@astryxdesign/core/Table";
import { Carousel, type CarouselHandle } from "@astryxdesign/core/Carousel";
import { Slider } from "@astryxdesign/core/Slider";
import { Button, HStack, VStack } from "./ui";
import {
  richTextTags,
  safeMediaURL,
} from "../../contracts/generated-ui/catalog";
import { Play, Pause, Maximize } from "lucide-react";

export function RichContent({ text, links }: { text: string; links: boolean }) {
  const content = useMemo(() => {
    function render(
      nodes: ReturnType<typeof parseDocument>["children"],
    ): ReactNode[] {
      return nodes.map((node, index) => {
        if (node.type === "text") return node.data;
        if (node.type !== "tag" || !richTextTags.has(node.name)) return null;
        const tag = ["font", "color"].includes(node.name) ? "span" : node.name;
        const props: Record<string, unknown> = { key: index };
        if (tag === "a" && links && safeMediaURL(node.attribs.href))
          Object.assign(props, {
            href: node.attribs.href,
            target: "_blank",
            rel: "noopener noreferrer",
          });
        if (tag === "img") {
          if (!safeMediaURL(node.attribs.src)) return null;
          return (
            <img
              key={index}
              src={node.attribs.src}
              alt={node.attribs.alt ?? ""}
              decoding="async"
              referrerPolicy="no-referrer"
              style={{ maxWidth: "100%" }}
            />
          );
        }
        return createElement(
          tag,
          props,
          tag === "br" ? undefined : render(node.children),
        );
      });
    }
    return render(parseDocument(text).children);
  }, [text, links]);
  return (
    <VStack gap={0} className="generated-rich-text">
      {content}
    </VStack>
  );
}

export function GeneratedTable({ node }: { node: ComponentSnapshot }) {
  const columns = ((node.columns as string[]) ?? []).map((header, index) => ({
    key: String(index),
    header,
  }));
  const data = ((node.rows as string[][]) ?? []).map((row) =>
    Object.fromEntries(row.map((cell, index) => [String(index), cell])),
  );
  return (
    <Table columns={columns} data={data} dividers="grid" textOverflow="wrap" />
  );
}

export function GeneratedCarousel({
  node,
  measuring,
}: {
  node: ComponentSnapshot;
  measuring: boolean;
}) {
  const handle = useRef<CarouselHandle>(null);
  const host = useRef<HTMLDivElement>(null);
  const [paused, setPaused] = useState(false);
  useEffect(() => {
    if (
      measuring ||
      !node.autoplay ||
      paused ||
      window.matchMedia("(prefers-reduced-motion: reduce)").matches
    )
      return;
    const timer = setInterval(() => {
      if (document.visibilityState === "visible") handle.current?.scrollNext();
    }, 5000);
    return () => clearInterval(timer);
  }, [node.autoplay, paused, measuring]);
  return (
    <VStack
      gap={1}
      style={{ width: "100%", height: "100%" }}
      onPointerEnter={() => setPaused(true)}
      onPointerLeave={() => setPaused(false)}
      onFocusCapture={() => setPaused(true)}
    >
      <Carousel
        ref={host}
        handleRef={handle}
        hasLoop
        hasSnap
        gap={0}
        hasEdgeFade={false}
        style={{ width: "100%", flex: 1, minHeight: 0 }}
      >
        {((node.content as string[]) ?? [])
          .filter(safeMediaURL)
          .map((url, index) => (
            <img
              key={index}
              src={measuring ? undefined : url}
              alt={t("generatedUiContent.imageValue", { value: index + 1 })}
              draggable={node.draggable !== false}
              referrerPolicy="no-referrer"
              style={{
                width: "100%",
                height: "100%",
                flex: "0 0 100%",
                objectFit: "cover",
              }}
            />
          ))}
      </Carousel>
      {node.autoplay === true && (
        <Button
          label={paused ? t("generatedUiContent.resumeSlideshow") : t("generatedUiContent.pauseSlideshow")}
          variant="ghost"
          onClick={() => setPaused((value) => !value)}
        />
      )}
    </VStack>
  );
}

/** Native media decoding with Astryx transport controls; no embedded webpage. */
export function GeneratedMedia({
  node,
  measuring,
}: {
  node: ComponentSnapshot;
  measuring: boolean;
}) {
  const media = useRef<HTMLVideoElement & HTMLAudioElement>(null);
  const host = useRef<HTMLElement>(null);
  const [playing, setPlaying] = useState(false),
    [position, setPosition] = useState(0),
    [duration, setDuration] = useState(0),
    [error, setError] = useState(false);
  const isVideo = node.component === "Video";
  const props = {
    ref: media,
    src: !measuring && safeMediaURL(node.url) ? node.url : undefined,
    preload: measuring ? "none" : "metadata",
    onPlay: () => setPlaying(true),
    onPause: () => setPlaying(false),
    onEnded: () => setPlaying(false),
    onTimeUpdate: () => setPosition(media.current?.currentTime ?? 0),
    onLoadedMetadata: () =>
      setDuration(
        Number.isFinite(media.current?.duration) ? media.current!.duration : 0,
      ),
    onError: () => setError(true),
  };
  return (
    <VStack
      ref={host}
      gap={1}
      style={{ width: "100%", height: "100%", overflow: "auto" }}
    >
      {isVideo ? (
        <video
          {...props}
          playsInline
          style={{ width: "100%", flex: 1, minHeight: 0, objectFit: "contain" }}
        />
      ) : (
        <audio {...props} />
      )}
      {typeof node.description === "string" && (
        <small>{node.description}</small>
      )}
      {error ? (
        <small role="status">{t("generatedUiContent.thisMediaCouldNotBe")}</small>
      ) : (
        <HStack gap={2}>
          <Button
            label={playing ? t("rewindPlayer.pause") : t("rewindPlayer.play")}
            icon={playing ? <Pause /> : <Play />}
            isIconOnly
            variant="ghost"
            onClick={() => {
              if (playing) media.current?.pause();
              else void media.current?.play().catch(() => setError(true));
            }}
          />
          <Slider
            label={t("generatedUiContent.playbackPosition")}
            value={position}
            min={0}
            max={duration || 1}
            step={1}
            isDisabled={!duration}
            width="100%"
            onChange={(value: number) => {
              if (media.current) media.current.currentTime = value;
              setPosition(value);
            }}
          />
          {isVideo && (
            <Button
              label={t("generatedUiContent.fullscreenVideo")}
              icon={<Maximize />}
              isIconOnly
              variant="ghost"
              onClick={() => {
                void host.current?.requestFullscreen().catch(() => {});
              }}
            />
          )}
        </HStack>
      )}
    </VStack>
  );
}
