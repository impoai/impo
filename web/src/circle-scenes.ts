import type { ImpoClient } from "./api/client";
import { getGroupTemplates, type GroupTemplate } from "./api/group-templates";
import type { Profile } from "./api/types";
import { validName, type Family } from "./family";
import { sameGroupPicture, setGroupPicture, type GroupPicture, type GroupPictureBackground } from "./group-picture";
import { t } from "./i18n/runtime";

const pictures = {
  blank: null,
  household: ["noto/1f3e0", "orange"],
  couple: ["noto/1f495", "purple"],
  "baby-log": ["noto/1f423", "pink"],
  "elder-care": ["noto/1fac2", "forest"],
  trip: ["noto/2708_fe0f", "blue"],
  "get-together": ["noto/1f389", "purple"],
  "game-night": ["noto/1f3b2", "pink"],
  "murder-mystery": ["noto/1f50e", "gray"],
  workout: ["noto/1f4aa", "forest"],
  "book-club": ["noto/1f4da", "teal"],
  renovation: ["noto/1f6e0_fe0f", "orange"],
  "study-group": ["noto/1f393", "yellow"],
  "team-weekly": ["noto/1f680", "blue"],
  "co-write": ["noto/270d_fe0f", "teal"],
} as const satisfies Record<string, readonly [string, GroupPictureBackground] | null>;

type OwnScene = keyof typeof pictures;
export type CircleScene = OwnScene | GroupTemplate;

const scenes = Object.keys(pictures) as OwnScene[];

export const sceneSections = [
  { id: "home", scenes: ["household", "couple", "baby-log", "elder-care"] },
  { id: "friends", scenes: ["trip", "get-together", "game-night", "murder-mystery", "workout", "book-club"] },
  { id: "projects", scenes: ["renovation", "study-group", "team-weekly", "co-write"] },
] as const satisfies readonly { id: string; scenes: readonly OwnScene[] }[];

export interface SceneSection {
  id: string;
  title: string;
  scenes: CircleScene[];
}

export function circleSections(templates: readonly GroupTemplate[]): SceneSection[] {
  const own = sceneSections.map(({ id, scenes }) => ({ id, title: t(`circleScene.section.${id}`), scenes: [...scenes] as CircleScene[] }));
  const more = { id: "more", name: t("app.more") };
  const usable = templates.filter(({ id, picture }) => id !== "blank" && (!!picture || ownScene(id)));
  const sections = new Map<string, SceneSection>();
  const add = (id: string, title: string, scene: CircleScene) => {
    const section = sections.get(id) ?? { id, title, scenes: [] };
    sections.set(id, section);
    section.scenes.push(scene);
  };
  if (usable.some(({ section }) => section)) for (const template of usable) {
    const known = ownScene(template.id);
    const home = known && own.find(({ scenes }) => scenes.includes(known));
    const { id, name } = template.section ?? (home ? { id: home.id, name: home.title } : more);
    add(id, name, known ?? template);
  }
  const listed = new Set([...sections.values()].flatMap(({ scenes }) => scenes.map(sceneId)));
  for (const { id, title, scenes } of own) for (const scene of scenes) if (!listed.has(sceneId(scene))) add(id, title, scene);
  if (!listed.size) for (const template of usable) if (!ownScene(template.id)) add(more.id, more.name, template);
  return [...sections.values()];
}

const ownScene = (id: string) => scenes.find((scene) => scene === id);

export const sceneId = (scene: CircleScene) => typeof scene === "string" ? scene : scene.id;

export function scenePicture(scene: CircleScene): GroupPicture | null {
  if (typeof scene !== "string") return scene.picture ?? null;
  const picture = pictures[scene];
  return picture && { sticker: picture[0], background: picture[1] };
}

export const ownSceneOfPicture = (picture: GroupPicture | null | undefined) =>
  picture ? scenes.find((scene) => sameGroupPicture(scenePicture(scene), picture)) : undefined;

export const sceneOfPicture = (picture: GroupPicture | null | undefined, templates: readonly GroupTemplate[] = []): CircleScene | undefined =>
  picture ? ownSceneOfPicture(picture) ?? templates.find((template) => !ownScene(template.id) && sameGroupPicture(template.picture, picture)) : undefined;

export const sceneName = (scene: CircleScene) => typeof scene === "string" ? t(`circleScene.${scene}.name`) : scene.name;
export const sceneDetail = (scene: CircleScene) => typeof scene === "string" ? t(`circleScene.${scene}.detail`) : scene.description;
export const sceneHelp = (scene: CircleScene) => typeof scene === "string" ? t(`circleScene.${scene}.help`) : scene.help || scene.description;

export const sceneOpeners = (scene: CircleScene): string[] => {
  if (typeof scene !== "string") return scene.openers?.length ? scene.openers : sceneOpeners("blank");
  return [t(`circleScene.${scene}.opener1`), t(`circleScene.${scene}.opener2`), t(`circleScene.${scene}.opener3`)];
};

function sceneRole(scene: CircleScene): string | undefined {
  switch (scene) {
    case "blank": case "couple": case "elder-care": case "game-night": return t(`circleScene.${scene}.role`);
    default: return undefined;
  }
}

export interface CircleDraft {
  scene: CircleScene;
  typedName: string;
}

export const usesSceneName = (draft: CircleDraft) => !draft.typedName.trim();

export const circleName = (draft: CircleDraft) =>
  usesSceneName(draft) ? sceneName(draft.scene) : validName(draft.typedName);

export async function applyScene(api: ImpoClient, owner: string, { scene, previous, name, requestId, signal }: {
  scene: CircleScene;
  previous?: CircleScene;
  name?: string;
  requestId: string;
  signal: AbortSignal;
}): Promise<Family> {
  const group = api.forOwner(owner);
  const personality = previous ? (await group.get<Profile>("/profile", signal)).customInstructions ?? "" : "";
  const ours = scenes.some((known) => sceneRole(known) === personality);
  const role = sceneRole(scene);
  const template = typeof scene !== "string" ? scene
    : role ? undefined : (await getGroupTemplates(api, signal)).templates.find(({ id }) => id === scene);
  const instructions = (customInstructions: string) =>
    group.mutate<Profile>("/profile", { customInstructions }, "PATCH", signal);
  if (template) {
    const { family } = await group.mutate<{ family: Family }>("/family/setup", {
      clientRequestId: requestId, template: template.id, personality: true,
      skills: template.skills.map(({ id }) => id), schedules: [], picture: scenePicture(scene),
      ...(name ? { name } : {}), timeZone: Intl.DateTimeFormat().resolvedOptions().timeZone,
    }, "POST", signal);
    if (ours) await instructions("");
    return family;
  }
  if (role && (previous || scene !== "blank") && (!personality || ours)) await instructions(role);
  const changed = await setGroupPicture(api, owner, scenePicture(scene), signal);
  return name ? (await group.mutate<{ family: Family }>("/family", { name }, "PATCH", signal)).family : changed;
}
