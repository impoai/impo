import validate from './validator.mjs';
import { parseDocument } from 'htmlparser2';
import { nativeComponentNames, type JSONValue, type NativeComponent, type NativeInput } from './types.js';
import { chartData } from './chart.js';
export * from './types.js';

const fail = (message: string): never => { throw new Error(message); };
export function object(value: unknown): Record<string, unknown> | undefined {
  return value !== null && typeof value === 'object' && !Array.isArray(value) ? value as Record<string, unknown> : undefined;
}
export function boundedJSON(value: unknown, depth = 0): value is JSONValue {
  if (depth > 16) return false;
  if (value === null || typeof value === 'boolean') return true;
  if (typeof value === 'number') return Number.isFinite(value) && Math.abs(value) <= 1e12;
  if (typeof value === 'string') return value.length <= 16000;
  if (Array.isArray(value)) return value.length <= 128 && value.every(v => boundedJSON(v, depth + 1));
  const record = object(value);
  return !!record && Object.keys(record).length <= 128 && Object.entries(record).every(([k, v]) =>
    !['__proto__', 'prototype', 'constructor'].includes(k) && k.length <= 120 && boundedJSON(v, depth + 1));
}
export function resolvePath(data: unknown, path: string, scope = ''): unknown {
  const full = path.startsWith('/') ? path : `${scope}/${path}`;
  return full.split('/').slice(1).reduce<unknown>((value, raw) => {
    const key = raw.replaceAll('~1', '/').replaceAll('~0', '~');
    if (['__proto__', 'prototype', 'constructor'].includes(key)) return undefined;
    return value && typeof value === 'object' && Object.hasOwn(value, key) ? (value as Record<string, unknown>)[key] : undefined;
  }, data);
}
export function safeMediaURL(value: unknown): value is string {
  if (typeof value !== 'string' || value.length > 4000) return false;
  try { const url = new URL(value); return url.protocol === 'https:' && !url.username && !url.password; } catch { return false; }
}
export const richTextTags = new Set(['b', 'strong', 'i', 'em', 'u', 'strike', 'del', 's', 'font', 'color', 'a', 'img', 'p', 'br', 'ul', 'ol', 'li', 'h1', 'h2', 'h3', 'h4', 'h5', 'h6', 'blockquote', 'sub', 'sup', 'small']);
export function validateRichText(value: unknown): asserts value is string {
  if (typeof value !== 'string' || value.length > 16000) fail('RichText text must be literal text or a binding to text of at most 16000 characters, not a function call; use Text for computed text');
  function walk(nodes: ReturnType<typeof parseDocument>['children']) {
    for (const node of nodes) {
      if (node.type === 'text') continue;
      if (node.type !== 'tag' || !richTextTags.has(node.name)) fail('Unsupported RichText tag');
      if (node.type !== 'tag') continue;
      for (const [name, entry] of Object.entries(node.attribs)) {
        if (['href', 'src'].includes(name)) { if (!safeMediaURL(entry)) fail('RichText links and images require HTTPS'); }
        else if (name === 'color') { if (!/^#[\da-f]{3,8}$/i.test(entry)) fail('Invalid RichText color'); }
        else if (!['alt', 'title'].includes(name)) fail('Unsupported RichText attribute');
      }
      walk(node.children);
    }
  }
  walk(parseDocument(value as string).children);
}
export function childIds(component: NativeComponent): string[] {
  if (Array.isArray(component.children)) return component.children as string[];
  if (object(component.children)) return [String(object(component.children)!.componentId)];
  if (component.component === 'Tabs') return (component.tabs as { child: string }[]).map(tab => tab.child);
  if (component.component === 'Modal') return [String(component.trigger), String(component.content)];
  if (typeof component.child === 'string') return [component.child];
  return [];
}
type SchemaError = { instancePath?: string; schemaPath?: string; message?: string; params?: Record<string, unknown> };
/** The schema error a model can act on: the component by id and type, judged by its own component's rules. */
function schemaError(input: unknown, errors: SchemaError[]): string {
  const first = errors[0];
  const match = /^\/components\/(\d+)(\/.*)?$/.exec(first?.instancePath ?? '');
  const detail = (error: SchemaError | undefined) => {
    const params = error?.params ?? {};
    const extra = params.additionalProperty !== undefined ? `: ${JSON.stringify(params.additionalProperty)}`
      : params.allowedValues !== undefined ? `: ${JSON.stringify(params.allowedValues)}` : params.allowedValue !== undefined ? `: ${JSON.stringify(params.allowedValue)}` : '';
    return `${error?.message ?? 'is invalid'}${extra}`;
  };
  if (!match) return `${first?.instancePath || '(input)'} ${detail(first)}`;
  const component = object(object(input)?.components && (object(input)!.components as unknown[])[Number(match[1])]);
  const name = `component ${JSON.stringify(component?.id)} (${typeof component?.component === 'string' ? component.component : 'no type'})`;
  const kind = nativeComponentNames.indexOf(String(component?.component));
  if (kind < 0) return `${name}: "component" must be one of ${nativeComponentNames.join(', ')}`;
  const own = errors.find(error => error.schemaPath?.startsWith(`#/properties/components/items/anyOf/${kind}/`));
  const inner = (own?.instancePath ?? '').replace(/^\/components\/\d+/, '');
  return `${name}${inner ? ` at ${inner}` : ''} ${detail(own ?? first)}`;
}

/** One tree rooted at "root", named precisely: which id is missing, shared or unreachable. */
function treeErrors(map: Map<string, NativeComponent>) {
  if (!map.has('root')) fail('No component has id "root"; the tree starts at "root"');
  const parents = new Map<string, string>();
  for (const [id, component] of map) {
    for (const child of childIds(component)) {
      if (!map.has(child)) fail(`${JSON.stringify(id)} names child ${JSON.stringify(child)}, but no component has that id`);
      if (child === 'root') fail(`"root" cannot be a child (of ${JSON.stringify(id)})`);
      const other = parents.get(child);
      if (other !== undefined) fail(`${JSON.stringify(child)} has two parents, ${JSON.stringify(other)} and ${JSON.stringify(id)}; every component has exactly one parent. children, child, Tabs tabs, Modal trigger and content, and List templates all count as parents, so do not also list a Modal's trigger or content in children`);
      parents.set(child, id);
    }
  }
  const reachable = new Set<string>(), queue = ['root'];
  while (queue.length) { const id = queue.pop()!; if (reachable.has(id)) continue; reachable.add(id); queue.push(...childIds(map.get(id)!)); }
  const lost = [...map.keys()].filter(id => !reachable.has(id));
  if (lost.length) fail(`Not reachable from root: ${lost.map(id => JSON.stringify(id)).join(', ')}; give each a parent or remove it`);
}

export function validateNativeUI(input: unknown, maximumBytes = 96000): NativeInput {
  if (!boundedJSON(input) || new TextEncoder().encode(JSON.stringify(input)).length > maximumBytes) fail(`UI must be bounded JSON of at most ${maximumBytes / 1000} KB`);
  if (!validate(input)) fail(`Invalid native UI: ${schemaError(input, validate.errors ?? [])}`);
  // A widget with nothing bound may omit dataModel; every later step sees an empty one.
  const value = { ...(input as NativeInput), dataModel: (input as Partial<NativeInput>).dataModel ?? {} };
  const map = new Map(value.components.map(component => [component.id, component]));
  if (map.size !== value.components.length) fail(`Duplicate component ID: ${JSON.stringify(value.components.map(c => c.id).find((id, i, ids) => ids.indexOf(id) !== i))}`);
  treeErrors(map);
  const visited = new Set<string>();
  let instances = 0;
  function visit(id: string, depth: number, scopes: string[]) {
    const component = map.get(id);
    if (depth > 12) fail(`Components nest more than 12 levels deep at ${JSON.stringify(id)}`);
    if (!component || visited.has(id)) fail('Components must form one tree rooted at root');
    visited.add(id); instances += Math.max(1, scopes.length);
    if (instances > 512) fail('At most 512 expanded components');
    try {
      for (const [key, entry] of Object.entries(object(component!.styles) ?? {})) {
        if (typeof entry === 'string' && entry.length > 512) fail('Style value exceeds 512 characters');
        if (/width|height|padding|margin|gap|radius|^(top|bottom|left|right)$/.test(key) && typeof entry === 'string' && (entry.match(/\d+(?:\.\d+)?/g) ?? []).some(n => Number(n) > 10000)) fail('Style dimensions must not exceed 10000');
        if (key === 'background-image' && typeof entry === 'string' && !safeMediaURL(entry.slice(4, -1).replace(/^['"]|['"]$/g, ''))) fail('Background images require HTTPS');
      }
      // Resource URLs are data, never executable markup or local file paths.
      for (const scope of scopes) {
        const resolved = (entry: unknown) => typeof object(entry)?.path === 'string'
          ? resolvePath(value.dataModel, String(object(entry)!.path), scope) : entry;
        function bindings(entry: unknown) {
          if (Array.isArray(entry)) { entry.forEach(bindings); return; }
          const record = object(entry);
          if (!record) return;
          if (Object.keys(record).length === 1 && typeof record.path === 'string' && resolved(record) === undefined) fail('Binding must reference existing data');
          Object.values(record).forEach(bindings);
        }
        bindings(component);
        if (['Image', 'Video', 'AudioPlayer'].includes(component!.component) && !safeMediaURL(resolved(component!.url))) fail('Media requires an HTTPS URL or a binding to one');
        if (component!.component === 'Carousel' && !(component!.content as unknown[]).every(safeMediaURL)) fail('Carousel requires HTTPS image URLs');
        if (component!.component === 'RichText') validateRichText(resolved(component!.text));
        if (component!.component === 'Chart' && !chartData(component!.chartType, resolved(component!.data))) fail('Chart requires matching bounded series and labels; pie/donut require one nonnegative series');
        const inputType = { TextField: 'string', CheckBox: 'boolean', Slider: 'number', DateTimeInput: 'string', ChoicePicker: 'array' }[component!.component];
        if (inputType && component!.value !== undefined) {
          const current = resolved(component!.value);
          if (!object(component!.value)?.call && (inputType === 'array' ? !Array.isArray(current) || !current.every(v => typeof v === 'string') : typeof current !== inputType)) fail('Input binding must resolve to the correct type');
        }
        const action = object(component!.action), event = object(action?.event), context = object(event?.context);
        if (context) {
          if (Object.keys(context).length > 16) fail('At most 16 action context values');
          const entries = Object.fromEntries(Object.entries(context).map(([key, entry]) => [key, resolved(entry)]));
          if (Object.values(entries).some(entry => entry === undefined) || new TextEncoder().encode(JSON.stringify(entries)).length > 6000) fail('Action context must resolve and fit in 6 KB');
        }
        if (event && (typeof event.name !== 'string' || !event.name.trim() || event.name.length > 120)) fail('Invalid action name');
        const call = object(action?.functionCall);
        if (call?.call === 'openUrl' && !safeMediaURL(object(call.args)?.url)) fail('openUrl requires HTTPS');
        if (call?.call === 'setValue') {
          const args = object(call.args)!;
          const target = resolvePath(value.dataModel, String(args.targetPath));
          if (!['string', 'number', 'boolean'].includes(typeof target)) fail('setValue must target an existing scalar');
          const replacement = resolved(args.value);
          if (!object(args.value)?.call && typeof replacement !== typeof target) fail('setValue must preserve the target type');
        }
        if (component!.component === 'Slider') {
          const min = Number(component!.min ?? 0), max = Number(component!.max), current = resolved(component!.value);
          if (!(min < max) || (typeof current === 'number' && (current < min || current > max))) fail('Invalid slider range or value');
        }
      }
      function checkExecution(entry: unknown, path: string[]) {
        if (Array.isArray(entry)) { entry.forEach((v, i) => checkExecution(v, [...path, String(i)])); return; }
        const record = object(entry);
        if (!record) return;
        if (record.call === 'openUrl' && path.join('.') !== 'action.functionCall') fail('openUrl is only available as a tapped button action');
        if (record.call === 'setValue' && path.join('.') !== 'action.functionCall') fail('setValue is only available as a tapped button action');
        Object.entries(record).forEach(([key, v]) => checkExecution(v, [...path, key]));
      }
      checkExecution(component, []);
    } catch (error) { fail(`component ${JSON.stringify(id)} (${component!.component}): ${(error as Error).message}`); }
    const template = object(component!.children);
    const nestedScopes = template ? scopes.flatMap(scope => {
      const path = String(template.path), full = path.startsWith('/') ? path : `${scope}/${path}`;
      const items = resolvePath(value.dataModel, path, scope);
      if (!Array.isArray(items)) fail('List templates require an array');
      return (items as unknown[]).map((_, index) => `${full}/${index}`);
    }) : scopes;
    childIds(component!).forEach(child => visit(child, depth + 1, nestedScopes));
  }
  visit('root', 0, ['']);
  if (visited.size !== map.size) fail('Every component must be reachable from root');
  return value;
}
