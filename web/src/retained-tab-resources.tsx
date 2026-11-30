import {
  createContext,
  useContext,
  useEffect,
  useLayoutEffect,
  useState,
  type ReactNode,
} from "react";

/** Idle native/model resources survive Activity's effect disconnect, not account disposal. */
export class TabResources {
  visible = true;
  private entries = new Map<
    object,
    { dispose: () => void; attached: boolean }
  >();

  attach(key: object, dispose: () => void) {
    this.entries.set(key, { dispose, attached: true });
  }

  detach(key: object) {
    const entry = this.entries.get(key);
    if (!entry) return;
    entry.attached = false;
    if (this.visible) this.remove(key);
  }

  prune() {
    for (const [key, entry] of this.entries)
      if (!entry.attached) this.remove(key);
  }

  dispose() {
    for (const key of this.entries.keys()) this.remove(key);
  }

  private remove(key: object) {
    const entry = this.entries.get(key);
    this.entries.delete(key);
    entry?.dispose();
  }
}

const Resources = createContext<TabResources | null>(null);
export const useTabResources = () => useContext(Resources);

/** This owner is outside Activity. Child passive effects attach before pruning. */
export function TabResourceOwner({
  visible,
  children,
}: {
  visible: boolean;
  children: ReactNode;
}) {
  const [resources] = useState(() => new TabResources());
  useLayoutEffect(() => {
    resources.visible = visible;
  }, [resources, visible]);
  useEffect(() => {
    if (visible) resources.prune();
  }, [resources, visible]);
  useEffect(() => () => resources.dispose(), [resources]);
  return <Resources.Provider value={resources}>{children}</Resources.Provider>;
}
