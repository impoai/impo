import { t } from "./i18n/runtime";
import { useEffect, useRef, useState, type ReactNode } from "react";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useNavigate } from "react-router";
import { GitBranch, Quote, Share, Square, Volume2 } from "lucide-react";
import { VStack, HStack, Button } from "./ui";
import { CopyText } from "./content";
import { ReplyMoreMenu } from "./ReplyMoreMenu";
import { ShareDialog, replySource } from "./ShareDialog";
import { useSession } from "./session";
import {
  cancelAutoReadRetries,
  onReadAloudFailed,
  startReading,
  stopReading,
  unlockAudio,
  useReadAloud,
} from "./read-aloud";
import { traceLine, usageLine } from "./reply-text";
import { replyLinksAsLabels } from "./reply-parts";
import type { FeedbackRating, Message } from "./api/types";
import { useDebugMode } from "./debug-mode";

/** Copy, Read aloud, Reply, Share and More under a finished reply (contracts/message-actions.md). */
export function ReplyActions({
  message,
  onReply,
  branch = false,
  children,
}: {
  message: Message;
  onReply?: (text: string) => void;
  /** Main Chat: Branch in More starts a new conversation from this reply (contracts/branches.md). */
  branch?: boolean;
  children?: ReactNode;
}) {
  const navigate = useNavigate();
  const { api, account } = useSession();
  const debug = useDebugMode();
  const queryClient = useQueryClient();
  const speech = useReadAloud(message.id);
  const speaking = speech !== "idle";
  const [notice, setNotice] = useState<string>();
  const feedbackKey = ["message-feedback", account, message.id];
  const [moreOpened, setMoreOpened] = useState(false);
  const saved = useQuery({
    queryKey: feedbackKey,
    enabled: moreOpened,
    queryFn: ({ signal }) => api.feedback(message.id, signal),
    staleTime: Infinity,
    retry: false,
  });
  const [choice, setChoice] = useState<FeedbackRating>();
  const rating = choice ?? saved.data?.rating;
  // A failed save keeps its request ID so retrying the same choice is one assessment.
  const pending = useRef<{ rating: FeedbackRating; id: string }>(undefined);
  const [branching, setBranching] = useState(false);
  const [sharing, setSharing] = useState(false);
  // A failed tap keeps its request ID, so trying again cannot make a second branch.
  const branchRequest = useRef<string>(undefined);
  useEffect(() => () => stopReading(message.id), [message.id]);
  // A tap or Auto read (contracts/message-actions.md) that could not read this reply says so here.
  useEffect(
    () =>
      onReadAloudFailed((id) => {
        if (id === message.id) setNotice(t("replyActions.couldnTReadThisReply"));
      }),
    [message.id],
  );
  useEffect(() => {
    if (!notice) return;
    const timer = setTimeout(() => setNotice(undefined), 3000);
    return () => clearTimeout(timer);
  }, [notice]);
  const rate = async (next: FeedbackRating) => {
    if (rating === next) return;
    const previous = choice;
    const id =
      pending.current?.rating === next
        ? pending.current.id
        : crypto.randomUUID();
    pending.current = { rating: next, id };
    setChoice(next);
    try {
      const feedback = await api.sendFeedback(message.id, next, id);
      pending.current = undefined;
      queryClient.setQueryData(feedbackKey, feedback);
    } catch {
      setChoice(previous);
      setNotice(t("replyActions.couldNotSaveFeedback"));
    }
  };
  const startBranch = async () => {
    if (branching) return;
    branchRequest.current ??= crypto.randomUUID();
    setBranching(true);
    try {
      const { taskId } = await api.branch(message.id, branchRequest.current);
      branchRequest.current = undefined;
      navigate(`/tasks/${taskId}`);
    } catch {
      setNotice(t("replyActions.couldnTBranchThisReply"));
    } finally {
      setBranching(false);
    }
  };
  // Copy keeps each reply link's label and drops its URL.
  const text = replyLinksAsLabels(message.text);
  const more = branch
    ? [{
        label: branching ? t("replyActions.branching") : t("replyActions.branch"),
        icon: <GitBranch />,
        onClick: () => void startBranch(),
      }]
    : [];
  return (
    <VStack className="reply-actions" gap={1}>
      <HStack
        className="message-actions"
        gap={0}
        vAlign="center"
        // Any tap in the row ends Auto read's pending retries.
        onClickCapture={cancelAutoReadRetries}
      >
        <CopyText text={text} label={t("messageActionSurface.copy")} compact />
        <Button
          // While it loads or plays, the one stop button on screen: a filled forest circle, white icon.
          className={`reply-action${speaking ? " reading" : ""}`}
          label={speaking ? t("replyActions.stopReading") : t("replyActions.readAloud")}
          variant="ghost"
          size="sm"
          isIconOnly
          // Astryx's spinner while the link loads; the button stays tappable to stop.
          isLoading={speech === "loading"}
          isInterruptible
          icon={speaking ? <Square /> : <Volume2 />}
          onClick={() => {
            if (speaking) return stopReading(message.id);
            unlockAudio();
            // A failure shows through onReadAloudFailed above.
            startReading(api, message.id).catch(() => {});
          }}
        />
        {onReply && (
          <Button
            className="reply-action"
            label={t("messageActionSurface.reply")}
            tooltip={t("messageActionSurface.reply")}
            variant="ghost"
            size="sm"
            isIconOnly
            icon={<Quote />}
            onClick={() => onReply(text)}
          />
        )}
        <Button
          className="reply-action"
          label={t("messageActionSurface.share")}
          tooltip={t("messageActionSurface.share")}
          variant="ghost"
          size="sm"
          isIconOnly
          icon={<Share />}
          onClick={() => setSharing(true)}
        />
        <ReplyMoreMenu
          items={more}
          loading={branching}
          rating={rating}
          onRate={(value) => void rate(value)}
          onOpen={() => setMoreOpened(true)}
        />
        {children}
      </HStack>
      <small
        role="status"
        className={notice ? "reply-notice" : "visually-hidden"}
      >
        {notice ?? ""}
      </small>
      {sharing && (
        <ShareDialog
          source={replySource(message.id)}
          text={message.text}
          onClose={() => setSharing(false)}
        />
      )}
      {debug && message.usage && (
        <small className="usage-line">{usageLine(message.usage)}</small>
      )}
      {debug && message.trace && <TraceLine {...traceLine(message.trace)} />}
    </VStack>
  );
}

export function TraceLine({ text, copy }: { text: string; copy: string }) {
  return (
    <HStack className="trace-line" gap={1} vAlign="center">
      <small className="usage-line trace-id" title={text}>
        <span className="trace-head">{text.slice(0, -8)}</span>
        <span className="trace-tail">{text.slice(-8)}</span>
      </small>
      <CopyText text={copy} label={t("replyActions.copyTraceId")} compact />
    </HStack>
  );
}
