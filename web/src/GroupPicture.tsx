import { useEffect, useState, useSyncExternalStore } from "react";
import { t } from "./i18n/runtime";
import { Button, Dialog, DialogBody, DialogFooter, DialogHeader, HStack } from "./ui";
import { AvatarPhotoPicker } from "./AvatarPhotoPicker";
import { CircleSceneTile } from "./CircleSceneTile";
import { ownSceneOfPicture } from "./circle-scenes";
import { StickerPanel, StickerView } from "./Stickers";
import { stickerStore } from "./sticker-store";
import {
  DEFAULT_GROUP_PICTURE,
  GROUP_PICTURE_BACKGROUNDS,
  groupPictureGradient,
  groupPictureFromCrop,
  type GroupPicture,
} from "./group-picture";

export function GroupStickerPicture({ picture, size, animated = false }: { picture: GroupPicture; size: number; animated?: boolean }) {
  const snapshot = useSyncExternalStore(stickerStore.subscribe, stickerStore.get);
  const scene = picture.photo ? undefined : ownSceneOfPicture(picture);
  const drawsSticker = !picture.photo && !scene;
  useEffect(() => { if (drawsSticker) void stickerStore.loadCatalog(); }, [drawsSticker]);
  if (scene) return <CircleSceneTile scene={scene} size={size} />;
  const emoji = (snapshot.catalog ? stickerStore.emoji(picture.sticker) : undefined) ?? "";
  return (
    <span
      className="group-sticker-picture"
      style={{ width: size, height: size, borderRadius: size * 0.25, background: groupPictureGradient(picture.background) }}
      aria-hidden="true"
    >
      {picture.photo
        ? <img alt="" width={size} height={size} src={`data:image/jpeg;base64,${picture.photo}`} />
        : <StickerView key={picture.sticker} id={picture.sticker} emoji={emoji} size={Math.round(size * 0.7)} still={!animated} label="" />}
    </span>
  );
}

export function GroupPicturePicker({ current, account, busy = false, error, done, clear, close }: {
  current?: GroupPicture;
  account?: string;
  busy?: boolean;
  error?: string;
  done: (picture: GroupPicture) => void;
  clear: () => void;
  close: () => void;
}) {
  const [chosen, setChosen] = useState<GroupPicture>(current ?? DEFAULT_GROUP_PICTURE);
  const { sticker, background } = chosen;
  return (
    <Dialog isOpen onOpenChange={(open) => { if (!open && !busy) close(); }} purpose="form" data-testid="group-picture-picker">
      <DialogHeader title={t("groupPicture.title")} onOpenChange={(open) => { if (!open && !busy) close(); }} />
      <DialogBody gap={4}>
        <HStack hAlign="center">
          <GroupStickerPicture key={sticker + background} picture={chosen} size={120} animated />
        </HStack>
        <HStack hAlign="center">
          <AvatarPhotoPicker groupPicture disabled={busy} onSave={async (jpeg) => setChosen(await groupPictureFromCrop(jpeg))} />
        </HStack>
        {!chosen.photo && <HStack className="group-picture-colors" gap={2} hAlign="center" wrap="wrap" role="radiogroup" aria-label={t("groupPicture.title")}>
          {GROUP_PICTURE_BACKGROUNDS.map((key) => (
            <button
              key={key}
              type="button"
              role="radio"
              aria-checked={background === key}
              aria-label={key}
              className="group-picture-color"
              data-selected={background === key || undefined}
              data-testid={`group-picture-color-${key}`}
              style={{ background: groupPictureGradient(key) }}
              disabled={busy}
              onClick={() => setChosen({ sticker, background: key })}
            />
          ))}
        </HStack>}
        <StickerPanel account={account} catalogOnly onSend={(next) => {
          if (!busy) setChosen({ sticker: next.id, background });
          return !busy;
        }} onEscape={() => { if (!busy) close(); }} />
        {error && <small role="alert" className="reply-notice">{error}</small>}
      </DialogBody>
      <DialogFooter>
        <Button label={t("groupPicture.useMembersPhotos")} variant="ghost" isDisabled={busy} onClick={clear} data-testid="group-picture-faces" />
        <Button label={t("aboutYou.done")} variant="primary" isLoading={busy} onClick={() => done(chosen)} data-testid="group-picture-done" />
      </DialogFooter>
    </Dialog>
  );
}
