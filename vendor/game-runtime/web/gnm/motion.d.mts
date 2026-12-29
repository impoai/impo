export function motionSession(action: 'tilt' | 'jaw', ask: (signal: AbortSignal) => Promise<boolean>,
  send: (value: object) => void, preview?: { container: HTMLElement; label: string }): {
    open(key: number): Promise<void>; close(key?: unknown): void; hit(key: number): void;
  };
