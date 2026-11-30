import upstream from './agenui-1.7.0.json' with { type: 'json' };
import { nativeComponentNames } from './types.js';
import { isAppearanceStyle } from './appearance.js';
import { chartDataSchema, chartTypes } from './chart.js';

type Schema = Record<string, any>;
const source = upstream as Schema;

// Upstream combines closed style objects with allOf, which JSON Schema treats
// as an intersection. Flatten these object mixins while keeping their fields,
// enums, required properties and bindings. No component is re-specified here.
function mixin(schema: Schema): Schema {
  if (schema.$ref) return mixin(source.$defs[schema.$ref.split('/').at(-1)!]);
  const result: Schema = { type: 'object', properties: {}, required: [] };
  for (const part of [...(schema.allOf ?? []), schema]) {
    const value = part === schema ? part : mixin(part);
    Object.assign(result.properties, value.properties);
    result.required.push(...(value.required ?? []));
  }
  result.required = [...new Set(result.required)];
  result.additionalProperties = false;
  return result;
}
const defs: Schema = structuredClone(source.$defs);
for (const [name, value] of Object.entries(source.functions)) defs[`function_${name}`] = value;
defs.function_calculate = {
  type: 'object', additionalProperties: false, required: ['call', 'args'],
  description: 'Local bounded arithmetic. Supports decimal numbers, +, -, *, / and parentheses. Returns result or error text; never contacts the agent.',
  properties: {
    call: { const: 'calculate' }, returnType: { const: 'string' },
    args: { type: 'object', additionalProperties: false, required: ['expression'], properties: {
      expression: { $ref: '#/$defs/common_types_DynamicString', description: 'At most 512 characters, 128 terms and 16 nested parentheses; absolute values at most 1e12.' },
    } },
  },
};
defs.function_setValue = {
  type: 'object', additionalProperties: false, required: ['call', 'args'],
  description: 'Button action only. Replaces an existing scalar in this card locally. Does not send a message. The value must keep its original string, number or boolean type.',
  properties: {
    call: { const: 'setValue' },
    args: { type: 'object', additionalProperties: false, required: ['targetPath', 'value'], properties: {
      targetPath: { type: 'string', pattern: '^/.+', maxLength: 512, description: 'Absolute JSON Pointer to an existing scalar in this card dataModel.' },
      value: { $ref: '#/$defs/common_types_DynamicValue' },
    } },
  },
};
defs.common_types_FunctionCall.oneOf.push({ $ref: '#/$defs/function_calculate' }, { $ref: '#/$defs/function_setValue' });
for (const [name, value] of Object.entries(defs)) {
  if (name.endsWith('Styles') && (value as Schema).allOf) defs[name] = mixin(value as Schema);
}
defs.common_types_ComponentId = { type: 'string', pattern: '^[A-Za-z][A-Za-z0-9_-]{0,63}$' };
const components = nativeComponentNames.map(name => {
  const schema = mixin(source.components[name]);
  // Text styles must extend the base styles, including when the common mixin
  // appears later in upstream's allOf list.
  const styles: Schema = { ...source.$defs.common_types_Styles.properties, ...mixin(source.$defs.common_types_TextStyles).properties };
  for (const part of source.components[name].allOf ?? []) {
    const value = part.$ref ? source.$defs[part.$ref.split('/').at(-1)!] : part;
    const ref = value.properties?.styles?.$ref;
    if (ref) Object.assign(styles, mixin(source.$defs[ref.split('/').at(-1)!]).properties);
  }
  defs.nativeStyles ??= { type: 'object', properties: {}, additionalProperties: false };
  Object.assign(defs.nativeStyles.properties, styles);
  schema.properties.styles = { $ref: '#/$defs/nativeStyles' };
  // Both released native renderers implement preset names and data bindings;
  // svgPath appears in the catalog but has no native implementation in 1.7.
  if (name === 'Text') schema.description = 'Plain text with typography variants. Markdown markers are literal text. Use RichText with supported HTML tags for emphasis.';
  if (name === 'Icon') schema.properties.name = { oneOf: schema.properties.name.oneOf.filter((choice: Schema) => !choice.properties?.svgPath) };
  if (name === 'Chart') {
    schema.description = 'Native line, grouped bar, pie or donut chart. Data is literal or a binding to a chart object. Up to 8 series and 64 points per series; line/bar series have equal lengths. Pie/donut use one nonnegative series. Empty data shows an empty state. Colors and appearance belong to the app.';
    schema.properties.chartType = { type: 'string', enum: chartTypes };
    schema.properties.data = { oneOf: [chartDataSchema, {
      type: 'object', additionalProperties: false, required: ['path'], properties: { path: { type: 'string', maxLength: 512 } },
    }] };
  }
  return schema;
});
for (const value of Object.values(defs.nativeStyles.properties)) delete (value as Schema).description;

function prepare(value: unknown): unknown {
  if (Array.isArray(value)) return value.map(prepare);
  if (!value || typeof value !== 'object') return value;
  const result: Schema = {};
  for (const [key, child] of Object.entries(value)) {
    if (key === '$ref' && typeof child === 'string') result[key] = child.replace('#/functions/', '#/$defs/function_');
    else if (key === 'unevaluatedProperties') result.additionalProperties = child;
    else result[key] = prepare(child);
  }
  // Every collection and text field has a bound before entering a native core.
  if (result.type === 'array') result.maxItems ??= 64;
  if (result.type === 'string') result.maxLength ??= 16000;
  return result;
}
const parameters = prepare({
  type: 'object', additionalProperties: false,
  required: ['summary', 'components'],
  properties: {
    summary: { type: 'string', minLength: 1, maxLength: 200, description: 'One line naming what the widget shows: the label of its link in the answer, its accessibility label and the text shown where it cannot render.' },
    dataModel: { type: 'object', description: 'Nested JSON data. Bind editable values with JSON Pointer paths. Arrays can drive list templates. Omit it when nothing is bound.' },
    components: { type: 'array', minItems: 1, maxItems: 128, items: { anyOf: components } },
  }, $defs: defs,
}) as Schema;
// Only referenced definitions belong in a model prompt. Sharing styles avoids
// repeating their vocabulary once for every component (over 500 KB otherwise).
const needed = new Set<string>();
function references(entry: unknown) {
  if (!entry || typeof entry !== 'object') return;
  for (const [key, value] of Object.entries(entry)) {
    if (key === '$defs') continue;
    if (key === '$ref' && typeof value === 'string' && value.startsWith('#/$defs/')) {
      const name = value.slice(8);
      if (!needed.has(name)) { needed.add(name); references(parameters.$defs[name]); }
    } else references(value);
  }
}
references(parameters);
parameters.$defs = Object.fromEntries([...needed].map(name => [name, parameters.$defs[name]]));
export const nativeUIParameters = parameters;
// Saved v2 documents still validate with their original colors. New authoring
// exposes layout only; every renderer applies the app's current appearance.
export const nativeUIAuthoringParameters = structuredClone(parameters);
for (const key of Object.keys(nativeUIAuthoringParameters.$defs.nativeStyles.properties)) {
  if (isAppearanceStyle(key)) delete nativeUIAuthoringParameters.$defs.nativeStyles.properties[key];
}
