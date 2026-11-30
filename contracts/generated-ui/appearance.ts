import appearance from './appearance.json' with { type: 'json' };
import { resolvedDimensions } from './layout.js';
import type { NativeComponent } from './types.js';

/** Color belongs to the host. Keep old documents readable without trusting their paint. */
export const isAppearanceStyle = (key: string) => /color/i.test(key) || ['background-image', 'filter'].includes(key);
export const layoutStyles = (styles: Record<string, unknown> = {}) => Object.fromEntries(Object.entries(styles).filter(([key]) => !isAppearanceStyle(key)));
export const themeToken = (name: string) => ({ call: 'token', args: { name: `Impo_${name}` } });
export const nativeTheme = Object.fromEntries(Object.entries(appearance.styles).map(([name, styles]) => [name, { styles: { default: Object.fromEntries(Object.entries(styles).map(([key, value]) => [key, themeToken(value)])) } }]));
export const nativeTokens = { designTokens: Object.fromEntries(Object.entries(appearance.tokens).map(([key, value]) => [`Impo_${key}`, value])) };

export function themedComponents(components: NativeComponent[]): NativeComponent[] {
  const labels = new Map<string, string>();
  const byId = new Map(components.map(c => [c.id, c]));
  for (const button of components.filter(c => c.component === 'Button')) {
    const queue = [button.child];
    const seen = new Set();
    while (queue.length) {
      const id = queue.pop();
      if (typeof id !== 'string' || seen.has(id)) continue;
      seen.add(id); labels.set(id, button.variant === 'borderless' ? 'link' : 'onPrimary');
      const child = byId.get(id);
      if (child?.child) queue.push(child.child);
      if (Array.isArray(child?.children)) queue.push(...child.children);
    }
  }
  return components.map(component => {
    const styles = resolvedDimensions(layoutStyles(component.styles as Record<string, unknown>));
    if (['Text', 'RichText', 'Icon'].includes(component.component)) styles.color = themeToken(labels.get(component.id) ?? (component.variant === 'caption' ? 'muted' : 'text'));
    if (component.component === 'Button' && component.variant === 'borderless') styles['background-color'] = themeToken('clear');
    return { ...component, styles };
  });
}
