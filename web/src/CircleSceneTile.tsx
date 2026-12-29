import { scenePicture, type CircleScene } from "./circle-scenes";
import { GroupStickerPicture } from "./GroupPicture";
import { DEFAULT_GROUP_PICTURE } from "./group-picture";

export function CircleSceneTile({ scene, size }: { scene: CircleScene; size: number }) {
  const picture = scenePicture(scene);
  return (
    <span className="circle-scene-tile" data-tone={picture?.background ?? "forest"} aria-hidden="true"
      style={{ width: size, height: size, borderRadius: size * 0.26 }}>
      {typeof scene === "string" ? <img alt="" src={`/app/assets/circle-scenes/${scene}.svg`} draggable={false} />
        : <GroupStickerPicture picture={picture ?? DEFAULT_GROUP_PICTURE} size={size} />}
    </span>
  );
}
