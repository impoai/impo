// Material roles from the October component study (docs/design/component-study/theme.ts):
// warm paper canvas, opaque reading surfaces and a forest accent.
// Keep explicit light/dark pairs so manual appearance overrides the OS theme.
export const materialColors = {
  canvas: ["#F3F1EC", "#191E1C"],
  surface: ["#FCFBF8", "#272E2A"],
  card: ["#FCFBF8", "#272E2A"],
  sidebar: ["#FCFBF8", "#272E2A"],
  secondary: ["#E8ECE5", "#303B34"],
  text: ["#21382F", "#ECF0E8"],
  muted: ["#606B63", "#ADB9AF"],
  tertiary: ["#637368", "#B1BEB3"],
  disabled: ["#A3ABA4", "#5E6A61"],
  icon: ["#264D3D", "#D1E0D2"],
  border: ["#263E301C", "#E1EBDD1F"],
  strongBorder: ["#526A574D", "#D5E3D14D"],
  primary: ["#264D3D", "#C3D8C6"],
  onPrimary: ["#F9FBF6", "#20382C"],
  accentMuted: ["#E2EAE0", "#35463A"],
  focus: ["#385F46", "#B1D6B9"],
  hover: ["#263E300D", "#E1EBDD0F"],
  pressed: ["#263E3014", "#E1EBDD17"],
  glass: ["#FDFCF6CC", "#364039DD"],
  edge: ["#FFFFFFD9", "#C9DCC02E"],
  status: ["#975424", "#F0B689"],
  record: ["#B44034", "#F19C8E"],
  link: ["#2F6B4E", "#9FD0B0"],
  error: ["#A13D32", "#F4ABA0"],
  success: ["#2F7A4E", "#8FD1A6"],
  warning: ["#975424", "#F0B689"],
} satisfies Record<string, [string, string]>;

export const interfaceFallbacks =
  'BlinkMacSystemFont, "Segoe UI Variable Display", "Segoe UI", Helvetica, "Apple Color Emoji", Arial, sans-serif, "Segoe UI Emoji", "Segoe UI Symbol"';
export const interfaceFont = `-apple-system, ${interfaceFallbacks}`;
