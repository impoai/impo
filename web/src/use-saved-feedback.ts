import { useEffect, useRef, useState } from "react";

export function useSavedFeedback() {
  const [saved, setSaved] = useState<number>();
  const next = useRef(0);
  useEffect(() => {
    if (!saved) return;
    const timer = setTimeout(() => setSaved((current) => current === saved ? undefined : current), 2000);
    return () => clearTimeout(timer);
  }, [saved]);
  return [saved, (show: boolean) => setSaved(show ? ++next.current : undefined)] as const;
}
