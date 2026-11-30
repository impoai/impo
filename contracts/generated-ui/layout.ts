type Styles = Record<string, unknown>;

/** Resolve absolute constraints before Yoga computes a container's flex basis.
 * AGenUI 1.7 can otherwise size the parent from height while rendering the child
 * at min-height, shrinking unrelated text to zero. Keep percentages/auto intact.
 */
export function resolvedDimensions(input: Styles): Styles {
  const styles = { ...input };
  const length = (value: unknown): number | undefined => {
    if (typeof value === 'number') return Number.isFinite(value) && value >= 0 ? value : undefined;
    if (typeof value !== 'string' || !/^\d+(\.\d+)?(px)?$/.test(value)) return undefined;
    return Number.parseFloat(value);
  };
  for (const axis of ['width', 'height']) {
    const value = length(styles[axis]);
    if (value === undefined) continue;
    const minimum = length(styles[`min-${axis}`]) ?? 0;
    const maximum = length(styles[`max-${axis}`]) ?? Infinity;
    // CSS gives the minimum precedence when the constraints contradict.
    const resolved = Math.max(minimum, Math.min(maximum, value));
    if (resolved !== value) styles[axis] = `${resolved}px`;
  }
  return styles;
}

/** Fill only missing component needs; never decorate every layout container. */
export function authoredStyles(component: Record<string, unknown>): Styles {
  const styles: Styles = { ...(component.styles as Styles | undefined) };
  const kind = component.component;
  const hasHeight = styles.height !== undefined || styles['min-height'] !== undefined || styles['max-height'] !== undefined || styles['aspect-ratio'] !== undefined;
  if (kind === 'Text') {
    styles['line-clamp'] ??= 0;
    styles['text-overflow'] ??= 'clip';
  }
  // Native measured controls already own their intrinsic sizes. Only these
  // adapters lack an intrinsic height; an authored size or aspect ratio wins.
  const fallbacks: Record<string, number> = { Chart: 640, Video: 360, Carousel: 360, AudioPlayer: 120, DateTimeInput: 160 };
  const fallback = fallbacks[String(kind)];
  if (fallback !== undefined) {
    if (styles['aspect-ratio'] === undefined) styles.width ??= '100%';
    if ((styles.height === undefined || styles.height === 'auto') && styles['aspect-ratio'] === undefined) styles.height = `${fallback}px`;
  }
  if (kind === 'Icon') {
    if (styles['aspect-ratio'] === undefined) styles.width ??= '48px';
    if ((styles.height === undefined || styles.height === 'auto') && styles['aspect-ratio'] === undefined) styles.height = '48px';
  }
  // Touch targets need a fallback, but not a second competing height.
  if (['Button', 'CheckBox'].includes(String(kind)) && !hasHeight) styles['min-height'] = '96px';
  if (kind === 'Button' && !hasHeight && !Object.keys(styles).some(key => key === 'padding' || key.startsWith('padding-'))) styles.padding = '24px';
  return resolvedDimensions(styles);
}
