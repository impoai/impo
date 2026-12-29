import { t } from "./i18n/runtime";
import { useContext, useEffect, useLayoutEffect, useMemo, useRef, useState, useSyncExternalStore, type ReactNode } from "react";
import type { AnimationItem } from "lottie-web";
import { Check, Circle, CircleCheck, Clock, ImageOff, Keyboard, Plus, Smile, Sparkles, Trash2 } from "lucide-react";
import { ClickableCard } from "@astryxdesign/core/ClickableCard";
import { ContextMenu } from "@astryxdesign/core/ContextMenu";
import { Popover } from "@astryxdesign/core/Popover";
import { Button, Dialog, DialogBody, DialogHeader, HStack, VStack } from "./ui";
import { stickerStore } from "./sticker-store";
import { ImageViewer } from "./DeliveredImageGallery";
import { SessionContext } from "./session";
import { onScreen, useNearScreen } from "./near-screen";
import { drawStickerSnapshot, hasStickerSnapshot, keepStickerSnapshot } from "./sticker-snapshots";
import {
  CELL_SIZE,
  MADE_SHELF,
  MESSAGE_SIZE,
  PANEL_HEIGHT,
  PANEL_WIDTH,
  RECENT_SHELF,
  catalogShelves,
  gridColumns,
  isMadeSticker,
  shelfAtOffset,
  stickerShelves,
  type Sticker,
  type StickerShelf,
} from "./sticker-rules";

type Lottie = typeof import("lottie-web/build/player/lottie_light").default;
let lottieLoad: Promise<Lottie> | undefined;
const loadLottie = () => (lottieLoad ??= import("lottie-web/build/player/lottie_light").then((module) => module.default));

const reducedMotion = () => typeof matchMedia === "function" && matchMedia("(prefers-reduced-motion: reduce)").matches;

export function StickerView({
  id,
  emoji,
  size,
  still = false,
  replays = false,
  fallback,
  label,
  lazy = false,
}: {
  id: string;
  emoji: string;
  size: number | "fit" | "zoom";
  still?: boolean;
  replays?: boolean;
  fallback?: string;
  label?: string;
  lazy?: boolean;
}) {
  const session = useContext(SessionContext);
  const api = session?.api;
  const [animation, setAnimation] = useState(() => stickerStore.cached(id, api));
  const [failed, setFailed] = useState(false);
  const [drawn, setDrawn] = useState(false);
  const [visible, setVisible] = useState(false);
  const [seen, setSeen] = useState(false);
  const snapped = !lazy && hasStickerSnapshot(id);
  const settle = useRef<{ id: string; still: boolean }>(undefined);
  if (settle.current?.id !== id) settle.current = { id, still: still && snapped };
  const settled = settle.current.still;
  const shouldLoad = (seen || !lazy) && !settled;
  const visibleNow = useRef(visible);
  visibleNow.current = visible;
  const outer = useRef<HTMLDivElement>(null);
  const box = useRef<HTMLDivElement>(null);
  const snapshot = useRef<HTMLDivElement>(null);
  const player = useRef<AnimationItem>(undefined);
  const completed = useRef(false);
  const once = useMemo(reducedMotion, []);
  const near = useNearScreen(outer, 200, !lazy);
  const draw = lazy ? seen : near;
  useEffect(() => {
    const element = outer.current;
    if (!element) return;
    const observing = typeof IntersectionObserver !== "undefined";
    let inView = !observing || (!lazy && onScreen(element));
    const update = () => {
      const visible = inView && document.visibilityState !== "hidden";
      setVisible(visible);
      if (visible) setSeen(true);
    };
    const measure = () => {
      if (observing && !lazy) inView = onScreen(element);
      update();
    };
    const observer = observing ? new IntersectionObserver(([entry]) => {
      inView = !!entry?.isIntersecting;
      update();
    }) : undefined;
    observer?.observe(element);
    document.addEventListener("visibilitychange", measure);
    window.addEventListener("focus", measure);
    update();
    return () => {
      observer?.disconnect();
      document.removeEventListener("visibilitychange", measure);
      window.removeEventListener("focus", measure);
    };
  }, [lazy]);
  useEffect(() => {
    setAnimation(stickerStore.cached(id, api));
    setFailed(false);
  }, [id, api]);
  useEffect(() => {
    if (!shouldLoad || animation || failed) return;
    let current = true;
    void stickerStore.animation(id, api).then((loaded) => {
      if (!current) return;
      setAnimation(loaded);
      setFailed(!loaded);
    });
    return () => { current = false; };
  }, [id, api, shouldLoad, animation, failed]);
  useEffect(() => {
    const container = box.current;
    if (!animation || !container || !draw || settled) return;
    let item: AnimationItem | undefined;
    let current = true;
    void loadLottie().then((lottie) => {
      if (!current) return;
      item = lottie.loadAnimation({
        container,
        renderer: "svg",
        loop: !once,
        autoplay: false,
        animationData: structuredClone(animation),
        rendererSettings: { preserveAspectRatio: "xMidYMid meet" },
      });
      player.current = item;
      completed.current = false;
      item.addEventListener("complete", () => { completed.current = true; });
      item.addEventListener("DOMLoaded", () => {
        if (!current || !item) return;
        if (!hasStickerSnapshot(id)) {
          const playing = !item.isPaused;
          item.goToAndStop(0, true);
          keepStickerSnapshot(id, container);
          if (playing) item.play();
        }
        setDrawn(true);
      });
      if (still) item.goToAndStop(0, true);
      else if (visibleNow.current) item.play();
    }).catch(() => {
      if (current) setFailed(true);
    });
    return () => {
      current = false;
      item?.destroy();
      player.current = undefined;
      setDrawn(false);
    };
  }, [animation, still, once, draw, settled, id]);
  useEffect(() => {
    if (still) return;
    if (visible && !completed.current) player.current?.play();
    else player.current?.pause();
  }, [visible, still]);
  const showSnapshot = snapped && !drawn && !failed;
  useLayoutEffect(() => {
    const container = snapshot.current;
    if (showSnapshot && container && !container.firstChild) drawStickerSnapshot(id, container);
  }, [showSnapshot, id]);
  const pixelSize = typeof size === "number" ? size : MESSAGE_SIZE;
  const replay = replays && once && animation && !failed ? () => {
    completed.current = false;
    player.current?.goToAndPlay(0, true);
  } : undefined;
  return (
    <div
      ref={outer}
      className={typeof size === "number" ? "sticker" : `sticker sticker-viewer sticker-viewer-${size}`}
      style={typeof size === "number" ? { width: size, height: size } : undefined}
      role="img"
      aria-label={label ?? t("stickers.emojiSticker", { emoji })}
      data-sticker={id}
      onClick={replay}
    >
      <div ref={box} className="sticker-player" hidden={!drawn || failed} />
      {showSnapshot && <div key={id} ref={snapshot} className="sticker-player" />}
      {(!drawn || failed) && !showSnapshot && (failed && fallback ? (
        <span className="sticker-fallback">
          <ImageOff aria-hidden="true" />
          <small>{fallback}</small>
          <small>{t("stickers.couldNotPreviewSticker")}</small>
        </span>
      ) : emoji ? (
        <span className="sticker-emoji" style={{ fontSize: pixelSize * 0.62 }} aria-hidden="true">{emoji}</span>
      ) : (
        <span className="sticker-placeholder" aria-hidden="true" />
      ))}
    </div>
  );
}

export function StickerMessage({ id, emoji }: { id: string; emoji: string }) {
  return <StickerView id={id} emoji={emoji} size={MESSAGE_SIZE} replays />;
}

export function StickerReply({ id, label }: { id: string; label: string }) {
  const session = useContext(SessionContext);
  const [open, setOpen] = useState(false);
  const replays = useMemo(reducedMotion, []);
  if (!session) return <em>{label}</em>;
  const emoji = stickerStore.emoji(id) ?? "";
  if (replays) return <StickerMenu id={id} label={label}><StickerView id={id} emoji={emoji} label={label} fallback={label} size={MESSAGE_SIZE} replays /></StickerMenu>;
  return <>
    <StickerMenu id={id} label={label}>
      <ClickableCard label={label} variant="transparent" padding={0} width={MESSAGE_SIZE} height={MESSAGE_SIZE} onClick={() => setOpen(true)}>
        <StickerView id={id} emoji={emoji} label={label} fallback={label} size={MESSAGE_SIZE} />
      </ClickableCard>
    </StickerMenu>
    {open && <ImageViewer files={[{ name: label, render: (zoomed) =>
      <StickerView id={id} emoji={emoji} label={label} fallback={label} size={zoomed ? "zoom" : "fit"} />,
    }]} initialIndex={0} close={() => setOpen(false)} />}
  </>;
}

export function StickerToggle({ open, disabled, onClick }: { open: boolean; disabled?: boolean; onClick: () => void }) {
  return (
    <Button
      className="composer-sticker-toggle"
      label={open ? t("stickers.showKeyboard") : t("stickers.stickers")}
      tooltip={open ? t("stickers.showKeyboard") : t("stickers.stickers")}
      isIconOnly
      icon={open ? <Keyboard className="composer-icon" strokeWidth={1.5} /> : <Smile className="composer-icon" strokeWidth={1.5} />}
      variant="composer-attach"
      aria-expanded={open}
      isDisabled={disabled}
      onClick={onClick}
    />
  );
}

export function StickerPopover({ account, open, disabled, onOpenChange, onSend }: {
  account?: string;
  open: boolean;
  disabled?: boolean;
  onOpenChange: (open: boolean) => void;
  onSend: (sticker: Sticker) => boolean;
}) {
  const [shown, setShown] = useState({ open, generation: open ? 1 : 0 });
  if (shown.open !== open) setShown({ open, generation: open ? shown.generation + 1 : shown.generation });
  return (
    <Popover
      isOpen={open}
      onOpenChange={onOpenChange}
      isEnabled={!disabled}
      placement="above"
      alignment="end"
      width={PANEL_WIDTH}
      padding={0}
      label={t("stickers.stickers")}
      className="sticker-popover"
      content={shown.generation ? <StickerPanel key={shown.generation} account={account} onSend={onSend} onEscape={() => onOpenChange(false)} /> : null}
    >
      <Button
        className="composer-sticker-toggle"
        label={t("stickers.stickers")}
        isIconOnly
        icon={<Smile className="composer-icon" strokeWidth={1.5} />}
        variant="composer-attach"
        isDisabled={disabled}
      />
    </Popover>
  );
}

export function StickerPanel({ account, onSend, onEscape, catalogOnly = false }: {
  account?: string;
  onSend: (sticker: Sticker) => boolean;
  onEscape: () => void;
  catalogOnly?: boolean;
}) {
  const snapshot = useSyncExternalStore(stickerStore.subscribe, stickerStore.get);
  const [recent, setRecent] = useState(() => stickerStore.recent(account));
  useEffect(() => {
    if (!catalogOnly) void stickerStore.loadSaved();
    void stickerStore.loadCatalog();
  }, [catalogOnly]);
  return (
    <VStack
      className="sticker-panel"
      gap={0}
      role="group"
      aria-label={t("stickers.stickers")}
      style={{ height: PANEL_HEIGHT }}
      data-testid="sticker-panel"
      onKeyDown={(event) => { if (event.key === "Escape") onEscape(); }}
    >
      {snapshot.catalog ? (
        <StickerGrid
          shelves={catalogOnly ? catalogShelves(snapshot.catalog) : stickerShelves(snapshot.catalog, recent, snapshot.saved)}
          credit={snapshot.catalog.credit}
          choosing={catalogOnly}
          count={`${snapshot.saved.length} / ${snapshot.limit}`}
          onSend={onSend}
          onRemove={async (id) => { if (await stickerStore.remove([id])) setRecent((list) => list.filter((value) => value !== id)); }}
        />
      ) : snapshot.failed ? (
        <VStack className="sticker-panel-state" gap={2} hAlign="center" vAlign="center">
          <small>{t("stickers.stickersCouldnTLoad")}</small>
          <Button label={t("app.tryAgain")} variant="ghost" size="sm" onClick={() => void stickerStore.loadCatalog(true)} />
        </VStack>
      ) : (
        <VStack className="sticker-panel-state" hAlign="center" vAlign="center" role="status">
          <small>{t("stickers.loadingStickers")}</small>
        </VStack>
      )}
    </VStack>
  );
}

function StickerGrid({ shelves, credit, choosing = false, count, onSend, onRemove }: {
  shelves: StickerShelf[];
  credit: string;
  choosing?: boolean;
  count: string;
  onSend: (sticker: Sticker) => boolean;
  onRemove: (id: string) => void;
}) {
  const grid = useRef<HTMLDivElement>(null);
  const tabs = useRef<HTMLDivElement>(null);
  const [width, setWidth] = useState(0);
  const [following, setFollowing] = useState<string>();
  const jump = useRef<{ shelf: string; until: number }>(undefined);
  const selected = following ?? shelves[0]?.id;
  useLayoutEffect(() => {
    const element = grid.current;
    if (!element) return;
    const observer = new ResizeObserver(() => setWidth(element.clientWidth));
    observer.observe(element);
    setWidth(element.clientWidth);
    return () => observer.disconnect();
  }, []);
  const follow = () => {
    const element = grid.current;
    if (!element) return;
    const pending = jump.current;
    if (pending && Date.now() < pending.until) return;
    jump.current = undefined;
    const starts = [...element.querySelectorAll<HTMLElement>("[data-shelf]")].map((title) => ({ id: title.dataset.shelf!, top: title.offsetTop }));
    setFollowing(shelfAtOffset(starts, element.scrollTop));
  };
  useEffect(() => {
    tabs.current?.querySelector<HTMLElement>(`[data-tab="${CSS.escape(selected ?? "")}"]`)?.scrollIntoView({ block: "nearest", inline: "nearest" });
  }, [selected]);
  const columns = gridColumns(width || 360);
  const cell = Math.max(44, Math.floor(((width || 360) - 16) / columns));
  const open = (shelf: string) => {
    const element = grid.current;
    const title = element?.querySelector<HTMLElement>(`[data-shelf="${CSS.escape(shelf)}"]`);
    if (!element || !title) return;
    jump.current = { shelf, until: Date.now() + 600 };
    setFollowing(shelf);
    element.scrollTo({ top: title.offsetTop, behavior: Math.abs(title.offsetTop - element.scrollTop) > 4000 ? "auto" : "smooth" });
  };
  return (
    <>
      <div className="sticker-tabs" role="tablist" aria-label={t("stickers.stickerPacks")} ref={tabs}>
        {shelves.map((shelf) => (
          <span key={shelf.id} data-tab={shelf.id} className="sticker-tab" data-selected={selected === shelf.id || undefined}>
            <Button
              label={shelf.title}
              tooltip={shelf.title}
              isIconOnly
              variant={selected === shelf.id ? "secondary" : "toolbar"}
              role="tab"
              aria-selected={selected === shelf.id}
              data-testid={`sticker-tab-${shelf.id}`}
              icon={shelf.id === RECENT_SHELF ? <Clock /> : shelf.id === MADE_SHELF ? <Sparkles /> : shelf.stickers[0]
                ? <StickerView id={shelf.stickers[0].id} emoji={shelf.stickers[0].emoji} size={28} still lazy label={shelf.title} /> : undefined}
              onClick={() => open(shelf.id)}
            />
          </span>
        ))}
      </div>
      <div className="sticker-grid" ref={grid} onScroll={follow} data-testid="sticker-grid">
        {shelves.map((shelf) => (
          <section key={shelf.id} aria-label={shelf.title}>
            <div className="sticker-shelf-title" data-shelf={shelf.id}>
              <HStack gap={2} vAlign="center">
                <small className="sticker-shelf-name">{shelf.title}</small>
                {shelf.id === MADE_SHELF && <>
                  <small className="sticker-made-empty" data-testid="sticker-saved-count">{count}</small>
                  <Button label={t("stickers.manage")} variant="ghost" size="sm" data-testid="sticker-manage" onClick={() => stickerStore.manage()} />
                </>}
              </HStack>
              {shelf.id === MADE_SHELF && !shelf.stickers.length && (
                <small className="sticker-made-empty">{t("stickers.emptySaved")}</small>
              )}
            </div>
            <div className="sticker-cells" style={{ gridTemplateColumns: `repeat(${columns}, ${cell}px)` }}>
              {shelf.stickers.map((sticker) => {
                const label = isMadeSticker(sticker.id) ? sticker.name : `${sticker.emoji} sticker`;
                const button = (
                  <ClickableCard
                    className="sticker-cell"
                    label={choosing ? label : t("stickers.sendLabel", { label })}
                    variant="transparent"
                    padding={0}
                    width={cell}
                    height={cell}
                    data-testid={`sticker-${sticker.id}`}
                    onClick={() => onSend(sticker)}
                  >
                    <StickerView id={sticker.id} emoji={sticker.emoji} size={Math.min(cell - 8, CELL_SIZE)} label={label} lazy />
                  </ClickableCard>
                );
                return shelf.id === MADE_SHELF ? (
                  <ContextMenu key={sticker.id} label={label} items={[{ label: t("familySettings.remove"), icon: <Trash2 />, onClick: () => onRemove(sticker.id) }]}>
                    {button}
                  </ContextMenu>
                ) : choosing ? <span key={sticker.id}>{button}</span> : (
                  <StickerMenu key={sticker.id} id={sticker.id} label={label}>{button}</StickerMenu>
                );
              })}
            </div>
          </section>
        ))}
        <small className="sticker-credit">{credit}</small>
      </div>
    </>
  );
}

export function stickerMenuItem(id: string, saved: boolean) {
  return saved
    ? { label: t("stickers.inMyStickers"), icon: <Check />, isDisabled: true }
    : { label: t("stickers.add"), icon: <Plus />, onClick: () => void stickerStore.add(id) };
}

function StickerMenu({ id, label, children }: { id: string; label: string; children: ReactNode }) {
  const snapshot = useSyncExternalStore(stickerStore.subscribe, stickerStore.get);
  const saved = snapshot.saved.some((sticker) => sticker.id === id);
  return <ContextMenu label={label} items={[stickerMenuItem(id, saved)]}>{children}</ContextMenu>;
}

export function StickerPrompts() {
  const snapshot = useSyncExternalStore(stickerStore.subscribe, stickerStore.get);
  return <>
    {snapshot.notice && <div className="sticker-notice" role="status" data-testid="sticker-notice">{snapshot.notice}</div>}
    {snapshot.prompt === "full" && <Dialog isOpen onOpenChange={(open) => { if (!open) stickerStore.dismiss(); }} purpose="form">
      <DialogHeader title={t("stickers.myStickers")} onOpenChange={(open) => { if (!open) stickerStore.dismiss(); }} />
      <DialogBody>
        <p>{t("stickers.full", { limit: snapshot.limit })}</p>
        <HStack hAlign="end" gap={2}>
          <Button label={t("settings.cancel")} onClick={() => stickerStore.dismiss()} />
          <Button label={t("stickers.manage")} variant="primary" data-testid="sticker-full-manage" onClick={() => stickerStore.manage()} />
        </HStack>
      </DialogBody>
    </Dialog>}
    {snapshot.prompt === "manage" && <StickerManager saved={snapshot.saved} limit={snapshot.limit} />}
  </>;
}

function StickerManager({ saved, limit }: { saved: Sticker[]; limit: number }) {
  const [selected, setSelected] = useState<Set<string>>(() => new Set());
  const [removing, setRemoving] = useState(false);
  useEffect(() => { void stickerStore.loadSaved(); }, []);
  const close = (open: boolean) => { if (!open) stickerStore.dismiss(); };
  const toggle = (id: string) => setSelected((current) => {
    const next = new Set(current);
    if (next.has(id)) next.delete(id); else next.add(id);
    return next;
  });
  return (
    <Dialog isOpen onOpenChange={close} purpose="form">
      <DialogHeader title={t("stickers.myStickers")} onOpenChange={close} />
      <DialogBody>
        <small className="sticker-made-empty" data-testid="sticker-manage-count">{`${saved.length} / ${limit}`}</small>
        {!saved.length && <p className="sticker-made-empty">{t("stickers.emptySaved")}</p>}
        <div className="sticker-manage-grid" data-testid="sticker-manage-grid">
          {saved.map((sticker) => {
            const on = selected.has(sticker.id);
            const label = isMadeSticker(sticker.id) ? sticker.name : `${sticker.emoji} sticker`;
            return (
              <ClickableCard key={sticker.id} className="sticker-manage-cell" label={label} variant="transparent" padding={0}
                width={76} height={76} aria-pressed={on} data-selected={on || undefined} data-testid={`sticker-manage-${sticker.id}`}
                onClick={() => toggle(sticker.id)}>
                <StickerView id={sticker.id} emoji={sticker.emoji} size={60} still lazy label={label} />
                <span className="sticker-manage-mark" aria-hidden="true">{on ? <CircleCheck /> : <Circle />}</span>
              </ClickableCard>
            );
          })}
        </div>
        <HStack hAlign="end" gap={2}>
          <Button label={t("stickers.done")} onClick={() => stickerStore.dismiss()} />
          <Button label={t("stickers.removeCount", { count: selected.size })} variant="destructive" isDisabled={!selected.size || removing}
            isLoading={removing} data-testid="sticker-manage-remove"
            onClick={async () => {
              setRemoving(true);
              try {
                await stickerStore.remove([...selected]);
                setSelected((current) => new Set([...current].filter((id) => stickerStore.isSaved(id))));
              } finally { setRemoving(false); }
            }} />
        </HStack>
      </DialogBody>
    </Dialog>
  );
}
