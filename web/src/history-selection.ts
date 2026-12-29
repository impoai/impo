export function hasHistorySelection(scroller: HTMLElement | null, selection: Selection | null): boolean {
  if (!scroller || !selection || selection.isCollapsed) return false;
  const inMessage = (node: Node | null) => {
    const element = node?.nodeType === 1 ? node as Element : node?.parentElement;
    const body = element?.closest(".message-body, .gadget-live-transcript");
    return !!body && scroller.contains(body);
  };
  return inMessage(selection.anchorNode) || inMessage(selection.focusNode);
}

export function pauseProgrammaticScroll(scroller: Pick<HTMLElement, "scrollTo" | "scrollBy">): () => void {
  const { scrollTo, scrollBy } = scroller;
  const paused = () => {};
  scroller.scrollTo = paused;
  scroller.scrollBy = paused;
  return () => {
    if (scroller.scrollTo === paused) scroller.scrollTo = scrollTo;
    if (scroller.scrollBy === paused) scroller.scrollBy = scrollBy;
  };
}

export class HistorySelection<T extends object> {
  private frozen?: T;
  private resume = false;

  get held() { return this.frozen !== undefined; }

  view(latest: T): T { return this.frozen ?? latest; }

  change(active: boolean, presented: T): "held" | "released" | undefined {
    if (active === this.held) return;
    if (active) {
      this.frozen = presented;
      this.resume = false;
      return "held";
    }
    this.frozen = undefined;
    this.resume = true;
    return "released";
  }

  takeResume(): boolean {
    const pending = this.resume;
    this.resume = false;
    return pending;
  }
}
