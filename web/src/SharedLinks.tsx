import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useState } from "react";
import { ArrowUpRight } from "lucide-react";
import { Button, ErrorNotice, HStack, Loading, VStack } from "./ui";
import { CopyText } from "./content";
import { useSession } from "./session";
import type { Share } from "./ShareDialog";

const kindLabel = { reply: "Reply", rewind: "Rewind", post: "Moments" } as const;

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
      setNotice("Couldn't stop sharing. Try again.");
    } finally {
      setStopping(undefined);
    }
  };
  if (query.isPending) return <Loading />;
  if (query.error)
    return (
      <ErrorNotice error={query.error} retry={() => void query.refetch()} />
    );
  if (!query.data.shares.length)
    return <p className="muted">Links you share appear here.</p>;
  return (
    <VStack gap={3}>
      {notice && (
        <p className="status attention" role="status">
          {notice}
        </p>
      )}
      {query.data.shares.map((share) => (
        <VStack key={share.id} gap={2} className="surface shared-link">
          <VStack gap={1}>
            <strong className="shared-link-title">{share.title}</strong>
            <small className="muted">
              {kindLabel[share.kind]} ·{" "}
              {new Date(share.createdAt).toLocaleDateString(undefined, {
                dateStyle: "medium",
              })}
            </small>
          </VStack>
          <HStack gap={1} vAlign="center" wrap="wrap">
            <CopyText text={share.url} label="Copy link" compact />
            <Button
              label="Open"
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
              label="Stop sharing"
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
  );
}
