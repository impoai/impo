import type { CSSProperties } from 'react';

/** The measure view and live text must use the same SDK units and wrapping. */
export function textStyle(styles: Record<string, unknown>): CSSProperties {
  const size = (value: unknown) => typeof value === 'number' ? value / 2
    : typeof value === 'string' && /^\d+(\.\d+)?(px)?$/.test(value) ? Number.parseFloat(value) / 2 : undefined;
  const line = styles['line-height'];
  const clamp = typeof styles['line-clamp'] === 'number' ? Math.max(0, Math.floor(styles['line-clamp'])) : 0;
  const weight = styles['font-weight'];
  return {
    margin: 0,
    fontSize: size(styles['font-size']),
    fontFamily: styles['font-family'] === 'system' ? 'system-ui' : typeof styles['font-family'] === 'string' ? styles['font-family'] : undefined,
    fontWeight: weight === 'medium' ? 500 : weight as CSSProperties['fontWeight'],
    color: typeof styles.color === 'string' ? styles.color : undefined,
    textAlign: typeof styles['text-align'] === 'string' ? styles['text-align'].split(' ')[0] as CSSProperties['textAlign'] : undefined,
    // Native SDKs treat numeric and unitless string line heights as multipliers.
    lineHeight: typeof line === 'number' ? line : typeof line === 'string' ? line.endsWith('px') ? `${Number.parseFloat(line) / 2}px` : Number(line) : undefined,
    ...(clamp > 0 ? { display: '-webkit-box', WebkitBoxOrient: 'vertical', WebkitLineClamp: clamp, overflow: 'hidden' } as CSSProperties : {}),
  };
}
