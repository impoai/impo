import { useEffect, useState } from "react";

export function useSlowRequest(key: string | undefined) {
  const [slow, setSlow] = useState<string>();
  useEffect(() => {
    setSlow(undefined);
    if (!key) return;
    const timer = window.setTimeout(() => setSlow(key), 4000);
    return () => window.clearTimeout(timer);
  }, [key]);
  return !!key && slow === key;
}
