import type { ImpoClient } from "./api/client";
import type { Family } from "./family";

export const GROUP_PICTURE_BACKGROUNDS = ["forest", "orange", "blue", "purple", "pink", "yellow", "teal", "gray"] as const;
export type GroupPictureBackground = (typeof GROUP_PICTURE_BACKGROUNDS)[number];

export interface GroupPicture {
  sticker: string;
  background: string;
  photo?: string;
}

export const DEFAULT_GROUP_PICTURE: GroupPicture = { sticker: "impo/hello", background: "forest" };

const stops: Record<GroupPictureBackground, [string, string]> = {
  forest: ["#3F7D5E", "#2A5A43"],
  orange: ["#F4A259", "#E07B39"],
  blue: ["#6FA8F5", "#3F78D9"],
  purple: ["#A58BF0", "#7A5AD6"],
  pink: ["#F59AC0", "#E0619A"],
  yellow: ["#F8D66D", "#E9B530"],
  teal: ["#5CC7C0", "#2A9C97"],
  gray: ["#AEB5BE", "#7E8691"],
};

export const isGroupPictureBackground = (value: unknown): value is GroupPictureBackground =>
  typeof value === "string" && (GROUP_PICTURE_BACKGROUNDS as readonly string[]).includes(value);

export function groupPictureGradient(background: string): string {
  const [top, bottom] = isGroupPictureBackground(background) ? stops[background] : stops.forest;
  return `linear-gradient(to bottom, ${top}, ${bottom})`;
}

export function parseGroupPicture(value: unknown): GroupPicture | null | undefined {
  if (value === null) return null;
  if (!value || typeof value !== "object" || Array.isArray(value)) return undefined;
  const { sticker, background, photo } = value as Record<string, unknown>;
  if (typeof sticker !== "string" || !sticker || sticker.length > 200 || typeof background !== "string" || !background) return undefined;
  if (typeof photo === "string" && photo.length <= 43_692 && /^\/9j\/[A-Za-z0-9+/]*={0,2}$/.test(photo)) {
    return { sticker, background, photo };
  }
  return { sticker, background };
}

export const sameGroupPicture = (a: GroupPicture | null | undefined, b: GroupPicture | null | undefined) =>
  (a?.sticker ?? null) === (b?.sticker ?? null) && (a?.background ?? null) === (b?.background ?? null) && a?.photo === b?.photo;

export async function groupPictureFromCrop(jpeg: Blob): Promise<GroupPicture> {
  if (jpeg.type !== "image/jpeg" || !jpeg.size || jpeg.size > 32_768) throw new Error("Invalid group picture");
  const photo = btoa(String.fromCharCode(...new Uint8Array(await jpeg.arrayBuffer())));
  if (!photo.startsWith("/9j/")) throw new Error("Invalid JPEG");
  return { ...DEFAULT_GROUP_PICTURE, photo };
}

export async function setGroupPicture(api: ImpoClient, owner: string, picture: GroupPicture | null, signal?: AbortSignal): Promise<Family> {
  const { family } = await api.forOwner(owner).mutate<{ family: Family }>("/family", { picture }, "PATCH", signal);
  return family;
}
