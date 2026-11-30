// The released upstream catalog is the source of truth. Web is deliberately
// separate from native cards. Chart promotes the upstream native example;
// Markdown and Lottie remain unregistered playground plugins.
export const nativeComponentNames = ['Text', 'Image', 'Icon', 'Video', 'AudioPlayer', 'Row', 'Column', 'List', 'Card', 'Tabs', 'Modal', 'Divider', 'Button', 'TextField', 'CheckBox', 'ChoicePicker', 'Slider', 'DateTimeInput', 'RichText', 'Table', 'Carousel', 'Chart'];
export const nativeCatalog = 'impo.native.v4';
export const nativeCatalogId = 'urn:impo:catalog:native:v4';
export type JSONValue = null | boolean | number | string | JSONValue[] | { [key: string]: JSONValue };
export type NativeComponent = Record<string, unknown> & { id: string; component: string };
export interface NativeInput {
  summary: string;
  components: NativeComponent[]; dataModel: Record<string, JSONValue>;
}
