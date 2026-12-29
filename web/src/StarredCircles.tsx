import { useEffect, useLayoutEffect, useRef, useState, type KeyboardEvent, type MouseEvent as ReactMouseEvent, type ReactNode } from "react";
import { Bell, BellOff, Star, StarOff } from "lucide-react";
import { FamilyMark, GroupFaces, SpaceMarkView, type SpaceChoice } from "./FamilyContext";
import { GroupStickerPicture } from "./GroupPicture";
import { LazyContextMenu } from "./LazyContextMenu";
import { spaceRowLabel } from "./SpaceRowLines";
import { t } from "./i18n/runtime";
import { starCellWidth, starredChoices, useStarredCircles } from "./starred-circles";
import { Button, Dialog, DialogBody, DialogFooter, DialogHeader, HStack, VStack } from "./ui";

const FACE = 50;

export const starMenuItem = (starred: boolean, onClick: () => void) => ({
  label: starred ? t("starred.unstar") : t("starred.star"),
  icon: starred ? <StarOff /> : <Star />,
  onClick,
});

export const muteMenuItem = (muted: boolean, change: (muted: boolean) => void) => muted
  ? { label: t("groupMute.unmute"), icon: <Bell />, onClick: () => change(false) }
  : { label: t("groupMute.mute"), icon: <BellOff />, onClick: () => change(true) };

export function useCircleMenu() {
  const opened = useRef(0);
  return {
    onOpenChange(open: boolean) { if (open) opened.current = Date.now(); },
    onClickCapture(event: ReactMouseEvent) {
      if (Date.now() - opened.current > 700) return;
      event.preventDefault();
      event.stopPropagation();
    },
    onKeyDown(event: KeyboardEvent) {
      const { target } = event;
      if (!(target instanceof Element) || (event.key !== "ContextMenu" && !(event.shiftKey && event.key === "F10"))) return;
      event.preventDefault();
      target.dispatchEvent(new MouseEvent("contextmenu", { bubbles: true, cancelable: true }));
    },
  };
}

function RoundPicture({ look, size = FACE }: { look: SpaceChoice["look"]; size?: number }) {
  const people = look.kind === "family" ? look.people : [];
  const picture = look.kind === "family" ? look.picture : undefined;
  return (
    <span className="star-face" style={{ width: size, height: size }} aria-hidden="true">
      {picture ? <GroupStickerPicture picture={picture} size={size} />
        : people.length ? <GroupFaces people={people} size={people.length > 1 ? Math.round(size * 0.72) : size} />
        : <FamilyMark size={24} />}
    </span>
  );
}

export function StripCell({ label, children, dims = false }: { label: ReactNode; children: ReactNode; dims?: boolean }) {
  return <>
    <span className="star-cell-face">{children}</span>
    <span className="star-cell-label" data-dims={dims || undefined}>{label}</span>
  </>;
}

const Placeholder = () => <span className="star-face star-face-empty" style={{ width: FACE, height: FACE }} aria-hidden="true"><Star /></span>;

function useStripScroll(count: number, added: string | undefined) {
  const ref = useRef<HTMLDivElement>(null);
  const [width, setWidth] = useState(0);
  const [edges, setEdges] = useState({ leading: false, trailing: false });
  useLayoutEffect(() => {
    const element = ref.current;
    if (!element) return;
    const measure = () => {
      setWidth(element.clientWidth);
      const leading = element.scrollLeft > 1;
      const trailing = element.scrollWidth - element.clientWidth - element.scrollLeft > 1;
      setEdges((now) => now.leading === leading && now.trailing === trailing ? now : { leading, trailing });
    };
    const turn = (event: WheelEvent) => {
      if (event.ctrlKey || event.shiftKey || Math.abs(event.deltaY) <= Math.abs(event.deltaX)) return;
      const before = element.scrollLeft;
      element.scrollLeft += event.deltaY;
      if (element.scrollLeft !== before) event.preventDefault();
    };
    measure();
    const observer = new ResizeObserver(measure);
    observer.observe(element);
    element.addEventListener("scroll", measure, { passive: true });
    element.addEventListener("wheel", turn, { passive: false });
    return () => {
      observer.disconnect();
      element.removeEventListener("scroll", measure);
      element.removeEventListener("wheel", turn);
    };
  }, [count]);
  useEffect(() => {
    if (added) ref.current?.querySelector(`[data-star="${CSS.escape(added)}"]`)?.scrollIntoView({ block: "nearest", inline: "center", behavior: "smooth" });
  }, [added]);
  return { ref, width, edges };
}

export function StarredStrip({ choices, choose, changeMute, leading, compact = false }: {
  choices: readonly SpaceChoice[];
  choose: (choice: SpaceChoice) => void;
  changeMute: (owner: string, muted: boolean) => void;
  leading?: ReactNode;
  compact?: boolean;
}) {
  const stars = useStarredCircles();
  const [choosing, setChoosing] = useState(false);
  const groups = choices.filter((choice) => choice.owner);
  const starred = starredChoices(stars.owners, groups);
  const undoAt = stars.removed ? Math.min(stars.removed.index, starred.length) : -1;
  const count = starred.length + 1 + Number(undoAt >= 0);
  const known = useRef<string[]>(undefined);
  const keys = starred.map((choice) => choice.owner!);
  const added = known.current && keys.length > known.current.length ? keys.find((key) => !known.current!.includes(key)) : undefined;
  useEffect(() => { known.current = keys; });
  const { ref, width, edges } = useStripScroll(count, added);
  if (!leading && !groups.length) return null;
  const cell = starCellWidth(width - 6, count);
  const undo = undoAt < 0 ? null : (
    <button key="undo" type="button" className="star-cell" style={{ width: cell }} onClick={stars.undo} data-testid="groups.strip.undo">
      <StripCell label={<b>{t("starred.undo")}</b>} dims><Placeholder /></StripCell>
    </button>
  );
  const pick = () => setChoosing(true);
  return (
    <HStack className="star-strip" gap={0} vAlign="start" role="group" aria-label={t("starred.title")} data-testid="groups.strip">
      {leading}
      {leading && groups.length > 0 && <span className="star-strip-divider" aria-hidden="true" />}
      {!groups.length ? null : !compact && !starred.length && !undo ? (
        <button type="button" className="star-strip-empty" onClick={pick} data-testid="groups.strip.empty">
          <Placeholder />
          <VStack as="span" gap={0}>
            <b>{t("starred.emptyTitle")}</b>
            <small>{t("starred.emptyDetail")}</small>
          </VStack>
        </button>
      ) : (
        <div ref={ref} className="star-strip-scroll" data-leading={edges.leading || undefined} data-trailing={edges.trailing || undefined}>
          {starred.flatMap((choice, index) => [
            ...(index === undoAt ? [undo] : []),
            <StarredCell key={choice.owner} choice={choice} width={cell} open={() => choose(choice)}
              unstar={() => stars.toggle(choice.owner!)} changeMute={(muted) => changeMute(choice.owner!, muted)} />,
          ])}
          {undoAt === starred.length && undo}
          <button type="button" className="star-cell" style={{ width: cell }} aria-label={t("starred.title")} onClick={pick} data-testid="groups.strip.star">
            <StripCell label={t("starred.star")} dims><Placeholder /></StripCell>
          </button>
        </div>
      )}
      {choosing && <StarredPicker groups={groups} isStarred={stars.isStarred} toggle={stars.toggle} close={() => setChoosing(false)} />}
    </HStack>
  );
}

function StarredCell({ choice, width, open, unstar, changeMute }: {
  choice: SpaceChoice;
  width: number;
  open: () => void;
  unstar: () => void;
  changeMute: (muted: boolean) => void;
}) {
  const menu = useCircleMenu();
  return (
    <LazyContextMenu presentation="adaptive" label={choice.title} {...menu}
      items={() => [starMenuItem(true, unstar), muteMenuItem(choice.muted === true, changeMute)]}>
      <button type="button" className="star-cell" style={{ width }} onClick={open} aria-label={spaceRowLabel(choice, true)}
        aria-current={choice.open || undefined} title={choice.title} data-star={choice.owner} data-testid="groups.strip.circle">
        <StripCell label={choice.mark ? <b>{choice.title}</b> : choice.title}>
          <RoundPicture look={choice.look} />
          <SpaceMarkView mark={choice.mark} muted={choice.muted} />
        </StripCell>
      </button>
    </LazyContextMenu>
  );
}

function StarredPicker({ groups, isStarred, toggle, close }: {
  groups: readonly SpaceChoice[];
  isStarred: (owner: string) => boolean;
  toggle: (owner: string) => void;
  close: () => void;
}) {
  return (
    <Dialog isOpen purpose="info" width="min(100%, 26rem)" onOpenChange={(open) => !open && close()} data-testid="groups.strip.picker">
      <DialogHeader title={t("starred.title")} onOpenChange={(open) => !open && close()} />
      <DialogBody gap={2}>
        <p className="muted">{t("starred.detail")}</p>
        <VStack gap={0}>
          {groups.map((choice) => {
            const starred = isStarred(choice.owner!);
            return (
              <button key={choice.owner} type="button" className="star-pick" aria-pressed={starred} aria-label={choice.title}
                onClick={() => toggle(choice.owner!)} data-testid="groups.strip.pick">
                <RoundPicture look={choice.look} size={44} />
                <span className="star-pick-name">{choice.title}</span>
                <Star className="star-pick-mark" aria-hidden="true" />
              </button>
            );
          })}
        </VStack>
      </DialogBody>
      <DialogFooter>
        <Button label={t("aboutYou.done")} variant="primary" onClick={close} data-testid="groups.strip.done" />
      </DialogFooter>
    </Dialog>
  );
}
