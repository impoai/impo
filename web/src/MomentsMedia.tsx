import { t } from "./i18n/runtime";
import { useRef, useState } from "react";
import { Dice5, ImageIcon, ImageOff } from "lucide-react";
import { Grid } from "@astryxdesign/core/Grid";
import type { FeedMedia } from "./api/types";
import {
  ImageViewer,
  useBlobURL,
  useDeliveredImage,
} from "./DeliveredImageGallery";
import { mediaDownloadName, mediaRatio } from "./moments";
import { useNearScreen } from "./near-screen";
import { Button, VStack } from "./ui";

const loadingRatio = 4 / 5;

export function MomentsPictureContent({
  url,
  alt,
  failed = false,
  loading = false,
  onError,
}: {
  url?: string;
  alt: string;
  failed?: boolean;
  loading?: boolean;
  onError?: () => void;
}) {
  if (url && !failed)
    return (
      <img
        src={url}
        alt={alt}
        className="moments-picture-image"
        draggable={false}
        onError={onError}
      />
    );
  return (
    <VStack
      vAlign="center"
      hAlign="center"
      gap={2}
      className="moments-picture-placeholder"
      role="img"
      aria-label={alt}
    >
      {failed ? (
        <ImageOff aria-hidden="true" />
      ) : (
        <ImageIcon aria-hidden="true" />
      )}
      <small>{failed ? t("momentsMedia.viewImage") : loading ? t("settings.loading") : t("momentsMedia.image")}</small>
    </VStack>
  );
}

function MomentsPicture({
  media,
  square,
  open,
}: {
  media: FeedMedia;
  square: boolean;
  open: () => void;
}) {
  const element = useRef<HTMLDivElement>(null);
  const near = useNearScreen(element, 400);
  const [failedURL, setFailedURL] = useState<string>();
  const image = useDeliveredImage(media, near);
  const url = useBlobURL(image.data);
  const failed = !!image.error || (!!url && url === failedURL);
  const shown = !!url && !failed;
  const ratio = square
    ? 1
    : (mediaRatio(media) ?? (shown ? undefined : loadingRatio));
  return (
    <VStack ref={element} gap={0} className="moments-picture">
      <Button
        label={t("momentsMedia.openPictureAlt", { alt: media.alt })}
        variant="ghost"
        width="100%"
        onClick={open}
        className={`moments-picture-button${ratio ? " has-ratio" : ""}`}
        style={ratio ? { aspectRatio: String(ratio) } : undefined}
        data-testid="moments-picture"
      >
        <MomentsPictureContent
          url={url}
          alt={media.alt}
          failed={failed}
          loading={image.isFetching}
          onError={() => setFailedURL(url)}
        />
      </Button>
    </VStack>
  );
}

export function MomentsGameCover({ media }: { media?: FeedMedia }) {
  const element = useRef<HTMLSpanElement>(null);
  const near = useNearScreen(element, 400);
  const [failedURL, setFailedURL] = useState<string>();
  const image = useDeliveredImage(media ?? { fileId: "" }, near && !!media);
  const url = useBlobURL(image.data);
  const shown = !!url && url !== failedURL && !image.error;
  return (
    <span ref={element} className="moments-game-cover" aria-hidden="true" data-testid="moments-game-cover">
      {shown ? <img src={url} alt="" draggable={false} onError={() => setFailedURL(url)} /> : <Dice5 />}
    </span>
  );
}

export function MomentsMedia({
  media,
  title,
}: {
  media: FeedMedia[];
  title: string;
}) {
  const [selected, setSelected] = useState<number | null>(null);
  if (!media.length) return null;
  const columns =
    media.length === 1 ? 1 : media.length === 2 || media.length === 4 ? 2 : 3;
  const files = media.map((item) => ({
    fileId: item.fileId,
    name: mediaDownloadName(item),
    alt: item.alt,
    title: title || t("momentsMedia.picture"),
  }));
  return (
    <>
      <Grid
        columns={columns}
        gap={2}
        className="moments-media"
        data-columns={columns}
        role="group"
        aria-label={media.length === 1 ? t("momentsMedia.picture") : t("momentsMedia.imageCount", { count: media.length })}
      >
        {media.map((item, index) => (
          <MomentsPicture
            key={item.fileId}
            media={item}
            square={columns > 1}
            open={() => setSelected(index)}
          />
        ))}
      </Grid>
      {selected !== null && (
        <ImageViewer
          files={files}
          initialIndex={selected}
          close={() => setSelected(null)}
        />
      )}
    </>
  );
}
