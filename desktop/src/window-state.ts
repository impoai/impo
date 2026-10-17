export interface WindowWorkArea { x: number; y: number; width: number; height: number }
export interface RestoredWindowBounds {
  x?: number;
  y?: number;
  width: number;
  height: number;
  maximized: boolean;
}

const defaults = { width: 1220, height: 860 };
const minimum = { width: 760, height: 600 };

function rectangle(value: unknown): WindowWorkArea | undefined {
  if (!value || typeof value !== 'object' || Array.isArray(value)) return undefined;
  const candidate = value as Record<string, unknown>;
  const { x, y, width, height } = candidate;
  if ([x, y, width, height].some(part => typeof part !== 'number' || !Number.isFinite(part))) return undefined;
  const bounds = { x, y, width, height } as WindowWorkArea;
  if (bounds.width <= 0 || bounds.height <= 0 || !Number.isFinite(bounds.x + bounds.width) || !Number.isFinite(bounds.y + bounds.height)) return undefined;
  return bounds;
}

function overlap(bounds: WindowWorkArea, area: WindowWorkArea): number {
  const width = Math.max(0, Math.min(bounds.x + bounds.width, area.x + area.width) - Math.max(bounds.x, area.x));
  const height = Math.max(0, Math.min(bounds.y + bounds.height, area.y + area.height) - Math.max(bounds.y, area.y));
  return width * height;
}

/** Restore normal bounds onto a current display; fullscreen is never persisted. */
export function restoreWindowBounds(value: unknown, workAreas: WindowWorkArea[], primary: WindowWorkArea): RestoredWindowBounds {
  const areas = workAreas.map(rectangle).filter((area): area is WindowWorkArea => !!area);
  const primaryArea = rectangle(primary) || areas[0] || { x: 0, y: 0, ...defaults };
  const saved = rectangle(value);
  let area = primaryArea;
  let visible = false;
  if (saved) {
    let largestOverlap = 0;
    for (const candidate of areas.length ? areas : [primaryArea]) {
      const intersection = overlap(saved, candidate);
      if (intersection > largestOverlap) {
        largestOverlap = intersection;
        area = candidate;
        visible = true;
      }
    }
  }
  const width = Math.min(area.width, Math.max(minimum.width, saved?.width ?? defaults.width));
  const height = Math.min(area.height, Math.max(minimum.height, saved?.height ?? defaults.height));
  const x = saved && visible ? Math.min(Math.max(saved.x, area.x), area.x + area.width - width) : area.x + (area.width - width) / 2;
  const y = saved && visible ? Math.min(Math.max(saved.y, area.y), area.y + area.height - height) : area.y + (area.height - height) / 2;
  return { x: Math.round(x), y: Math.round(y), width: Math.round(width), height: Math.round(height),
    maximized: !!saved && (value as Record<string, unknown>).maximized === true };
}
