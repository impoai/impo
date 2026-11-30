import { useEffect, useRef, useState } from "react";
import { ImageIcon, ImageOff } from "lucide-react";
import type { FeedMedia } from "./api/types";
import {
  ImageViewer,
  useBlobURL,
  useDeliveredImage,
} from "./DeliveredImageGallery";
import { mediaDownloadName, mediaRatio } from "./moments";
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
      <small>{failed ? "View image" : loading ? "Loading…" : "Image"}</small>
    </VStack>
  );
}

function MomentsPicture({
  media,
  open,
}: {
  media: FeedMedia;
  open: () => void;
}) {
  const element = useRef<HTMLDivElement>(null);
  const [visible, setVisible] = useState(false);
  const [failedURL, setFailedURL] = useState<string>();
  useEffect(() => {
    const node = element.current;
    if (!node || typeof IntersectionObserver === "undefined") {
      setVisible(true);
      return;
    }
    const observer = new IntersectionObserver(
      ([entry]) => {
        if (entry?.isIntersecting) {
          setVisible(true);
          observer.disconnect();
        }
      },
      { rootMargin: "400px" },
    );
    observer.observe(node);
    return () => observer.disconnect();
  }, []);
  const image = useDeliveredImage(media, visible);
  const url = useBlobURL(image.data);
  const failed = !!image.error || (!!url && url === failedURL);
  const shown = !!url && !failed;
  const ratio = mediaRatio(media) ?? (shown ? undefined : loadingRatio);
  return (
    <VStack ref={element} gap={0} className="moments-picture">
      <Button
        label={`Open picture: ${media.alt}`}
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

export function MomentsMedia({
  media,
  title,
}: {
  media: FeedMedia[];
  title: string;
}) {
  const [selected, setSelected] = useState<number | null>(null);
  if (!media.length) return null;
  const files = media.map((item) => ({
    fileId: item.fileId,
    name: mediaDownloadName(item),
    alt: item.alt,
    title: title || "Picture",
  }));
  return (
    <>
      <VStack
        gap={2}
        className="moments-media"
        role="group"
        aria-label={media.length === 1 ? "Picture" : `${media.length} pictures`}
      >
        {media.map((item, index) => (
          <MomentsPicture
            key={item.fileId}
            media={item}
            open={() => setSelected(index)}
          />
        ))}
      </VStack>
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
