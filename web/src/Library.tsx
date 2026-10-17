import { useState } from "react";
import { useNavigate } from "react-router";
import { useInfiniteQuery, useQueryClient } from "@tanstack/react-query";
import { Brain, MapPin, Trash2 } from "lucide-react";
import {
  VStack,
  HStack,
  Button,
  Empty,
  Loading,
  ErrorNotice,
  TextInput,
  Dialog,
  DialogHeader,
  DialogBody,
  Confirm,
  Select,
  CheckboxInput,
  dateTime,
  humanStatus,
} from "./ui";
import { useSession, useApiQuery, useProfile } from "./session";
import type { Memory, Recording, SpeakerReview } from "./api/types";
import { personalAgentName } from "./personal-agent";
import { Markdown, CopyText } from "./content";

export function AboutYou() {
  const { api } = useSession();
  const navigate = useNavigate();
  const [category, setCategory] = useState("");
  const [search, setSearch] = useState("");
  const cache = useQueryClient();
  const agent = personalAgentName(useProfile().data);
  const summary = useApiQuery<{
    total: number;
    categories: Record<string, number>;
  }>("/memories/summary");
  const query = useInfiniteQuery({
    queryKey: ["memories", category],
    initialPageParam: "",
    queryFn: ({ pageParam, signal }) =>
      api.get<{ memories: Memory[]; nextCursor: string | null }>(
        `/memories?limit=30${category ? `&category=${encodeURIComponent(category)}` : ""}${pageParam ? `&cursor=${encodeURIComponent(pageParam)}` : ""}`,
        signal,
      ),
    getNextPageParam: (p) => p.nextCursor || undefined,
  });
  const rows = query.data?.pages.flatMap((p) => p.memories) || [];
  return (
    <VStack gap={5}>
      <Button
        label={`Tell ${agent} more about you…`}
        icon={<Brain />}
        variant="secondary"
        width="100%"
        className="about-you-compose"
        onClick={() => navigate("/")}
      />
      <p className="eyebrow">All Memories</p>
      <HStack className="filter-row" gap={3} wrap="wrap" vAlign="end">
        <TextInput
          label="Search loaded memories"
          value={search}
          onChange={setSearch}
          hasClear
        />
        <Select
          label="Category"
          value={category}
          onChange={setCategory}
          options={[
            {
              value: "",
              label: `All memories${summary.data ? ` · ${summary.data.total}` : ""}`,
            },
            ...Object.keys(summary.data?.categories || {}).map((value) => ({
              value,
              label: humanStatus(value),
            })),
          ]}
        />
      </HStack>
      {query.isPending ? (
        <Loading />
      ) : query.error ? (
        <ErrorNotice error={query.error} retry={() => void query.refetch()} />
      ) : !rows.length ? (
        <Empty
          title="Nothing here yet."
          body={`${agent} adds memories after your conversations and Rewinds.`}
        />
      ) : (
        <VStack gap={0}>
          {rows
            .filter((m) =>
              m.content.toLowerCase().includes(search.toLowerCase()),
            )
            .map((m) => (
              <VStack key={m.id} className="memory-row" gap={3}>
                <Markdown text={m.content} />
                <HStack hAlign="between" vAlign="center" gap={3}>
                  <small className="muted">
                    {[
                      m.categories.map(humanStatus).join(" · "),
                      `Updated ${dateTime(m.updatedAt)}`,
                    ]
                      .filter(Boolean)
                      .join(" · ")}
                  </small>
                  <Confirm
                    title="Forget this memory?"
                    description={`${agent} will no longer remember this.`}
                    icon={<Trash2 />}
                    action={async () => {
                      await api.mutate(`/memories/${m.id}`, {}, "DELETE");
                      await cache.invalidateQueries({ queryKey: ["memories"] });
                      await cache.invalidateQueries({
                        queryKey: ["/memories/summary"],
                      });
                    }}
                  />
                </HStack>
              </VStack>
            ))}
          {search &&
            !rows.some((m) =>
              m.content.toLowerCase().includes(search.toLowerCase()),
            ) && (
              <p>
                No matches in the loaded memories. Load more to keep searching.
              </p>
            )}
        </VStack>
      )}
      {query.hasNextPage && (
        <Button
          label="Show more"
          isLoading={query.isFetchingNextPage}
          onClick={() => void query.fetchNextPage()}
        />
      )}
      <small className="muted about-you-footnote">
        {agent} updates these every hour from your conversations and Rewind.
      </small>
    </VStack>
  );
}
export function RecordingDetail({
  record: r,
  close,
  saved,
}: {
  record: Recording;
  close: () => void;
  saved: () => Promise<void>;
}) {
  const { api } = useSession();
  const [label, setLabel] = useState(r.location?.label || "");
  const [review, setReview] = useState<SpeakerReview>(
    r.speakerReview || {
      revision: 0,
      status: "unconfirmed",
      selfSpeakerIds: [],
      excludedUtteranceIds: [],
    },
  );
  const [error, setError] = useState<unknown>();
  const speakers = [
    ...new Set(
      r.utterances?.flatMap((u) => (u.speaker ? [u.speaker] : [])) || [],
    ),
  ];
  const [deleting, setDeleting] = useState(false);
  const sample = (speaker: string) =>
    r.utterances?.find((u) => u.speaker === speaker);
  const clock = (ms: number) =>
    `${Math.floor(ms / 60000)}:${String(Math.floor(ms / 1000) % 60).padStart(2, "0")}`;
  return (
    <Dialog
      isOpen
      onOpenChange={(v) => !v && close()}
      width={760}
      maxHeight="90dvh"
      purpose="form"
    >
      <DialogHeader
        title="Rewind"
        subtitle={dateTime(r.startedAt)}
        onOpenChange={(v) => !v && close()}
      />
      <DialogBody gap={5}>
        {!!error && <ErrorNotice error={error} />}
        <HStack gap={2}>
          <CopyText text={r.transcript || ""} />
          <Button
            label="Delete Rewind"
            variant="ghost"
            icon={<Trash2 />}
            onClick={() => setDeleting(!deleting)}
          />
        </HStack>
        {deleting && (
          <VStack className="surface rewind-confirm" gap={4}>
            <Trash2 className="rewind-confirm-icon" strokeWidth={1.65} />
            <h3>Delete this Rewind and its transcript?</h3>
            <Button
              label="Delete Rewind"
              variant="destructive"
              width="100%"
              clickAction={async () => {
                try {
                  await api.mutate(`/listening/segments/${r.id}`, {}, "DELETE");
                  await saved();
                } catch (e) {
                  setError(e);
                }
              }}
            />
            <Button
              label="Cancel"
              variant="ghost"
              width="100%"
              onClick={() => setDeleting(false)}
            />
          </VStack>
        )}
        <TextInput
          label="Place label"
          value={label}
          onChange={setLabel}
          description="Add a name such as Home or Office."
          width="100%"
        />
        <Button
          label="Save place"
          variant="secondary"
          icon={<MapPin />}
          clickAction={async () => {
            try {
              await api.mutate(
                `/listening/segments/${r.id}/location`,
                { label },
                "PATCH",
              );
              await saved();
            } catch (e) {
              setError(e);
            }
          }}
        />
        {speakers.length > 0 && (
          <VStack gap={3}>
            <h3>
              {review.status === "confirmed"
                ? "Your voice is selected"
                : review.status === "not_present"
                  ? "You are not in this Rewind"
                  : "Which voice is yours?"}
            </h3>
            <p className="muted">
              {review.status === "confirmed"
                ? "Only your selected speech can be used in memories and Brief. You can exclude individual passages below."
                : "This Rewind is not used in memories or Brief until you confirm your voice."}
            </p>
            <VStack gap={3}>
              {speakers.map((s) => (
                <VStack key={s} gap={2} className="surface rewind-voice">
                  <CheckboxInput
                    label={`Speaker ${speakers.indexOf(s) + 1}`}
                    value={review.selfSpeakerIds.includes(s)}
                    onChange={(checked) =>
                      setReview((v) => {
                        const ids = checked
                          ? [...v.selfSpeakerIds, s]
                          : v.selfSpeakerIds.filter((x) => x !== s);
                        return {
                          ...v,
                          selfSpeakerIds: ids,
                          status: ids.length ? "confirmed" : "unconfirmed",
                          excludedUtteranceIds: ids.length
                            ? v.excludedUtteranceIds
                            : [],
                        };
                      })
                    }
                  />
                  {sample(s) && <p>“{sample(s)!.text}”</p>}
                  {sample(s) && (
                    <small className="timestamp">
                      {clock(sample(s)!.startMs)}
                    </small>
                  )}
                </VStack>
              ))}
            </VStack>
            <Select
              label="Your voice"
              value={review.status}
              onChange={(v) =>
                setReview((x) => ({
                  ...x,
                  status: v as SpeakerReview["status"],
                  ...(v !== "confirmed"
                    ? { selfSpeakerIds: [], excludedUtteranceIds: [] }
                    : {}),
                }))
              }
              options={[
                { value: "unconfirmed", label: "Not sure" },
                { value: "confirmed", label: "This is me" },
                { value: "not_present", label: "None of these is me" },
              ]}
            />
          </VStack>
        )}
        {r.utterances?.length ? (
          <VStack gap={4}>
            <hr className="rule" />
            {r.utterances.map((u) => (
              <VStack className="transcript-passage" gap={2} key={u.id}>
                <HStack gap={3} vAlign="center" wrap="wrap">
                  <mark className="speaker-badge">
                    {u.speaker
                      ? `Speaker ${speakers.indexOf(u.speaker) + 1}`
                      : "Unknown speaker"}
                  </mark>
                  <small className="timestamp">{clock(u.startMs)}</small>
                </HStack>
                <p>{u.text}</p>
                {u.speaker && review.selfSpeakerIds.includes(u.speaker) && (
                  <CheckboxInput
                    label="Include in memories and Brief"
                    value={!review.excludedUtteranceIds.includes(u.id)}
                    onChange={(checked) =>
                      setReview((v) => ({
                        ...v,
                        excludedUtteranceIds: checked
                          ? v.excludedUtteranceIds.filter((x) => x !== u.id)
                          : [...v.excludedUtteranceIds, u.id],
                      }))
                    }
                  />
                )}
              </VStack>
            ))}
          </VStack>
        ) : (
          <Markdown
            text={
              r.transcript ||
              (r.status === "transcribed"
                ? "No speech was detected."
                : r.status === "failed"
                  ? "Couldn't transcribe this Rewind"
                  : r.status === "pending"
                    ? "Queued for transcription…"
                    : "Transcribing…")
            }
          />
        )}
        {speakers.length > 0 && (
          <Button
            label="Save"
            variant="primary"
            width="100%"
            clickAction={async () => {
              try {
                await api.mutate(
                  `/listening/segments/${r.id}/speakers`,
                  review,
                  "PATCH",
                );
                await saved();
              } catch (e) {
                setError(e);
              }
            }}
          />
        )}
      </DialogBody>
    </Dialog>
  );
}
