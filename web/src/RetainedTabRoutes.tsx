import {
  Activity,
  useCallback,
  useLayoutEffect,
  useMemo,
  useRef,
  useState,
  type ReactNode,
} from "react";
import { Route, Routes, useLocation } from "react-router";
import { TabResourceOwner } from "./retained-tab-resources";
import { PageVisit } from "./page-visits";

export type PrimaryTabRoute = { path: string; element: ReactNode; freshFrom?: string };

/** Tab buttons restore that page's query/hash, but never replay a consumed navigation-state action. */
export function useRetainedTabDestination(
  tabs: readonly PrimaryTabRoute[],
  scope: string,
) {
  const location = useLocation();
  const destinations = useMemo(() => new Map<string, string>(), [scope]);
  useLayoutEffect(() => {
    if (tabs.some((tab) => tab.path === location.pathname))
      destinations.set(
        location.pathname,
        location.pathname + location.search + location.hash,
      );
  }, [tabs, location, destinations]);
  return useCallback(
    (path: string) => destinations.get(path) ?? path,
    [destinations],
  );
}

/** Each retained page borrows the shell's scroll container only while visible. */
function TabScrollPosition() {
  const position = useRef({ top: 0, left: 0 });
  useLayoutEffect(() => {
    const scroller = document.getElementById("astryx-app-shell-main");
    if (!scroller) return;
    scroller.scrollTop = position.current.top;
    scroller.scrollLeft = position.current.left;
    const save = () => {
      position.current = { top: scroller.scrollTop, left: scroller.scrollLeft };
    };
    scroller.addEventListener("scroll", save, { passive: true });
    // Activity disconnects layout effects on hide. Keep the last visible scroll event:
    // measuring after display:none could capture a position clamped by the next page.
    return () => scroller.removeEventListener("scroll", save);
  }, []);
  return null;
}

function RetainedTabRoute({ path, element, freshFrom }: PrimaryTabRoute) {
  const location = useLocation();
  const active = location.pathname === path;
  const [lastLocation, setLastLocation] = useState(active ? location : null);
  const [previousPath, setPreviousPath] = useState(location.pathname);
  if (previousPath !== location.pathname) setPreviousPath(location.pathname);
  const entering = active && previousPath === freshFrom;
  const [visit, setVisit] = useState({
    active,
    generation: 0,
    entry: 0,
    returning: false,
    preservesViewport: false,
  });
  if (visit.active !== active)
    setVisit({
      active,
      generation: visit.generation + Number(active),
      entry: visit.entry + Number(entering),
      returning: active ? lastLocation !== null && !entering : visit.returning,
      preservesViewport: active
        ? lastLocation !== null && !entering
        : visit.preservesViewport,
    });
  const reveal = useCallback(
    () =>
      setVisit((current) =>
        current.preservesViewport
          ? { ...current, preservesViewport: false }
          : current,
      ),
    [],
  );
  const pageVisit = useMemo(() => ({ ...visit, reveal }), [visit, reveal]);
  // Adjust this component's state before rendering its children. Hidden children may
  // render, but must never observe another tab's params, search or navigation state.
  if (active && location !== lastLocation) setLastLocation(location);
  const shownLocation = active ? location : lastLocation;
  const page = useMemo(() => shownLocation && (
    <Routes location={shownLocation}>
      <Route path={path} element={element} />
    </Routes>
  ), [shownLocation, path, element]);
  if (!page) return null;
  return (
    <TabResourceOwner visible={active}>
      <PageVisit.Provider value={pageVisit}>
        <Activity mode={active ? "visible" : "hidden"}>
          <TabScrollPosition />
          {page}
        </Activity>
      </PageVisit.Provider>
    </TabResourceOwner>
  );
}

/** Lazy page instances live for this account scope; hidden effects are disconnected. */
export function RetainedTabRoutes({
  tabs,
  children,
}: {
  tabs: readonly PrimaryTabRoute[];
  children?: ReactNode;
}) {
  const location = useLocation();
  return (
    <>
      {tabs.map((tab) => (
        <RetainedTabRoute key={tab.path} {...tab} />
      ))}
      {!tabs.some((tab) => tab.path === location.pathname) && (
        <Routes>{children}</Routes>
      )}
    </>
  );
}
