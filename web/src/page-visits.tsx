import { createContext, useContext, useState } from "react";

export const PageVisit = createContext({
  active: true,
  generation: 0,
  entry: 0,
  returning: false,
  preservesViewport: false,
  reveal: () => {},
});
export const usePageVisit = () => useContext(PageVisit);

/** Read/New presentation belongs to one visible visit; page state belongs to the retained instance. */
export function useVisitSnapshot<T>(value: T | undefined): T | undefined {
  const visit = usePageVisit();
  const [snapshot, setSnapshot] = useState({
    generation: visit.generation,
    value,
  });
  if (
    visit.active &&
    (snapshot.generation !== visit.generation ||
      (snapshot.value === undefined && value !== undefined))
  ) {
    setSnapshot({ generation: visit.generation, value });
    return value;
  }
  return snapshot.value;
}
