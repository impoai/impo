import { t, interfaceLanguage } from "./i18n/runtime";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useState } from "react";
import { ArrowUpRight } from "lucide-react";
import { Button, ErrorNotice, HStack, Loading, VStack } from "./ui";
import { CopyText } from "./content";
import { useSession } from "./session";
import type { Share } from "./ShareDialog";

const kindLabel = { get reply() { return t("messageActionSurface.reply"); }, get rewind() { return t("app.rewind"); }, get post() { return t("featureNames.moments"); } } as const;

/** Settings → Shared links: every public link of the account, newest first (contracts/shares.md). */
export function SharedLinks({ active }: { active: boolean }) {
  const { api } = useSession();
  const cache = useQueryClient();
  const key = ["shares"];
  const query = useQuery({
    queryKey: key,
    queryFn: ({ signal }) => api.get<{ shares: Share[] }>("/shares", signal),
    enabled: active,
  });
  const [stopping, setStopping] = useState<string>();
  const [notice, setNotice] = useState<string>();
  const stop = async (share: Share) => {
    setStopping(share.id);
    setNotice(undefined);
    try {
      await api.response(`/shares/${share.id}`, { method: "DELETE" });
      cache.setQueryData<{ shares: Share[] }>(key, (data) =>
        data ? { shares: data.shares.filter((s) => s.id !== share.id) } : data,
      );
    } catch {
      setNotice(t("shareDialog.couldnTStopSharingTry"));
    } finally {
      setStopping(undefined);
    }
  };
  return (
    <VStack gap={3}>
      <p className="muted">{t("sharedLinks.explanation")}</p>
      {notice && (
        <p className="status attention" role="status">
          {notice}
        </p>
      )}
      {query.isPending ? <Loading /> : query.error ? (
        <ErrorNotice error={query.error} retry={() => void query.refetch()} />
      ) : !query.data.shares.length ? (
        <p className="muted">{t("sharedLinks.linksYouShareAppearHere")}</p>
      ) : (
        <VStack as="ul" role="list" gap={0} className="shared-links-list">
          {query.data.shares.map((share) => (
            <VStack as="li" key={share.id} gap={2} className="shared-link">
              <VStack gap={1}>
                <strong className="shared-link-title">{share.title}</strong>
                <small className="muted">
                  {kindLabel[share.kind]} ·{" "}
                  {new Date(share.createdAt).toLocaleDateString(interfaceLanguage(), {
                    dateStyle: "medium",
                  })}
                </small>
              </VStack>
              <HStack gap={1} vAlign="center" wrap="wrap">
                <CopyText text={share.url} label={t("groupInvite.copyLink")} compact />
                <Button
                  label={t("sharedLinks.open")}
                  variant="ghost"
                  size="sm"
                  endContent={<ArrowUpRight />}
                  onClick={() =>
                    window.impoDesktop
                      ? void window.impoDesktop
                          .openExternal(share.url)
                          .catch(() => {})
                      : void window.open(share.url, "_blank", "noopener,noreferrer")
                  }
                />
                <Button
                  label={t("shareDialog.stopSharing")}
                  variant="ghost"
                  size="sm"
                  isLoading={stopping === share.id}
                  isDisabled={!!stopping}
                  onClick={() => void stop(share)}
                />
              </HStack>
            </VStack>
          ))}
        </VStack>
      )}
    </VStack>
  );
}
