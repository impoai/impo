// One budget per page, including transitions between mounted players.
const pulses: number[] = [];
let nextPulse = 0;
let owner: symbol | undefined;
let until = 0;

export function gameHaptics() {
  const id = Symbol();
  return {
    play(type: unknown) {
      const ms = type === 'light' ? 12 : type === 'medium' ? 24 : type === 'heavy' ? 40 : type === 'long' ? 120 : 0;
      if (!ms || document.visibilityState !== 'visible' || !document.hasFocus() ||
          navigator.userActivation?.hasBeenActive === false || typeof navigator.vibrate !== 'function') return;
      const now = performance.now();
      if (now < nextPulse) return;
      while (pulses.length && now - pulses[0] >= 2000) pulses.shift();
      if (pulses.length >= 6) return;
      pulses.push(now);
      nextPulse = now + (type === 'long' ? 600 : 100);
      try {
        if (navigator.vibrate(ms)) {
          owner = id;
          until = now + ms;
        }
      } catch { /* Browser policy or hardware can decline any pulse. */ }
    },
    stop() {
      if (owner !== id) return;
      owner = undefined;
      if (performance.now() < until) {
        try { navigator.vibrate(0); } catch { /* Already inactive. */ }
      }
    },
  };
}
