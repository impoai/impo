import { t } from "../i18n/runtime";
import type { AttachmentVideo } from "../video-rules";
export type ObjectValue = Record<string, unknown>;
export type Part = {
  type: string;
  id?: string;
  data?: unknown;
  [key: string]: unknown;
};
/** The account's plan (contracts/subscriptions.md); the server is the only judge of it. */
export interface Plan {
  tier: "free" | "pro";
  since?: string;
  expiresAt?: string;
  willRenew?: boolean;
  store?: "apple" | "google" | "stripe";
  environment?: "Sandbox" | "Production";
  duplicate?: boolean;
  duplicateStores?: Array<"apple" | "google" | "stripe">;
}
export type SpeechInput = "doubao" | "gemini";
export type RewindAudioChoice = "keep" | "delete";
export interface RewindAudioSegment {
  id: string;
  recordingId: string;
  startedAt: string;
  endedAt: string;
  mimeType: string;
  url: string;
}
export interface RewindAudioPlaylist {
  sessionId: string;
  expiresAt: string;
  segments: RewindAudioSegment[];
}
export interface Profile {
  /** True when the account may see Family (contracts/family.md, Feature gate); absent otherwise. */
  family?: boolean;
  familyChat?: boolean;
  /** Missing on older servers; empty text clears the account's response preferences. */
  customInstructions?: string;
  accountId?: string;
  onboarded: boolean;
  /** The effective mode: Power only while the plan allows it. */
  mode: "Balanced" | "Power";
  /** The active owner's Power choice; null (or absent on an older server) uses the catalog default. */
  model?: string | null;
  plan?: Plan;
  displayName?: string;
  languages?: string[];
  locale?: string;
  localeAuto?: boolean;
  timeZone?: string;
  timeZoneAuto?: boolean;
  /** Public identifiers for profile research; `{}` until set, missing on older servers. */
  links?: ProfileLinks;
  /** False until the account saved a link or chose Not now on any device. */
  linksPrompted?: boolean;
  /** The account agreed to the AI data disclosure (contracts/client-protocol.md, AI data consent); missing on older servers. */
  aiConsent?: boolean;
  deviceNotes?: boolean;
  speechInput?: SpeechInput;
  rewindAudio?: RewindAudioChoice | null;
  /** The city the user chose or a device reported; used while current. */
  location?: {
    city: string;
    country: string;
    capturedAt: string;
    source?: "device" | "manual";
  };
}
/** What the agent keeps about the user besides memories (contracts/user-model.md). */
export interface UserModel {
  portrait: string;
  threads: {
    id: string;
    title: string;
    summary: string;
    status: "active" | "paused" | "done";
    lastActivityAt: string;
    endsAt?: string | null;
    goal?: boolean;
  }[];
  commitments: {
    id: string;
    direction: "mine" | "theirs";
    counterpart: string | null;
    what: string;
    dueAt: string | null;
    status: "open" | "done" | "dropped";
    closedAt: string | null;
  }[];
  people: {
    id: string;
    name: string;
    relation: string | null;
    aliases: string[];
    lastSeenAt: string;
  }[];
}
/** Stored normalized by the server (contracts/client-protocol.md, Profile links and research). */
export interface ProfileLinks {
  github?: string;
  x?: string;
  linkedin?: string;
  instagram?: string;
  website?: string;
  phone?: string;
}
/** Account language and region; missing fields mean [] and Automatic. */
export interface ProfileRegion {
  languages: string[];
  locale: string;
  localeAuto: boolean;
  timeZone: string;
  timeZoneAuto: boolean;
}
export interface Message {
  id: string;
  clientMessageId?: string;
  addressedTo?: "agent";
  role: string;
  sequence: number;
  text: string;
  status: string;
  replyError?: string;
  createdAt: string;
  parts?: Part[];
  /** Present on finished replies when the read asks for usage in Debug mode. */
  usage?: MessageUsage;
  trace?: MessageTrace;
  /** Who typed it, in a shared gadget's conversation (contracts/gadget-sharing.md) or a Family context (contracts/family.md); absent elsewhere. */
  author?: MessageAuthor;
  mentions?: MessageMention[];
  sticker?: string;
  body?: "unavailable";
  spoken?: boolean;
}
export interface MessageMention {
  userId: string;
  name: string;
  self: boolean;
}
/**
 * `self` is true for the reader's own messages. A Family context adds `kind` and the person's
 * image, or names the gadget a message was spoken to (contracts/family.md, Authorship).
 */
export interface MessageAuthor {
  name: string;
  self: boolean;
  kind?: "member" | "gadget";
  userId?: string | null;
  imageUrl?: string | null;
  pairingId?: string;
}
/** One reply's Rebyte usage (contracts/message-actions.md). */
export interface MessageUsage {
  model: string | null;
  inputTokens: number;
  cachedInputTokens: number;
  outputTokens: number;
  reasoningTokens: number;
  credits: number | null;
  costUsd: number | null;
}
export interface MessageTrace {
  turnId: string | null;
  submissionId: string;
}
export type FeedbackRating = "positive" | "negative";
export interface MessageFeedback {
  id: string;
  rating: FeedbackRating;
  createdAt: number;
}
export interface MessageSpeech {
  url: string;
  mimeType: string;
  expiresAt: string;
}
/** Text placeholders are not content; tool, file and generated UI parts are. */
export function hasMessageContent(message: Message): boolean {
  return (
    !!message.text.trim() ||
    !!message.parts?.some(
      (part) =>
        part.type !== "text" ||
        (typeof part.text === "string" && !!part.text.trim()),
    )
  );
}
export function needsMessageHydration(message: Message): boolean {
  return (
    message.role === "assistant" &&
    message.status === "completed" &&
    message.body !== "unavailable" &&
    !hasMessageContent(message)
  );
}
export interface ActiveSubmission {
  submissionId: string;
  messageId: string;
  status: string;
}
/** A conversation started from a Main Chat reply (contracts/branches.md); absent for any other. */
export interface Branch {
  sourceMessageId: string;
  status: "summarizing" | "ready" | "failed";
  summary: string | null;
  excerpt: string;
}
export interface Conversation {
  conversationId: string;
  taskId?: string;
  title?: string;
  branch?: Branch;
  /** Present while the gadget this conversation stands for has members (contracts/gadget-sharing.md). */
  access?: ConversationAccess;
  messages: Message[];
  activeSubmissions: ActiveSubmission[];
  hasMore: boolean;
  nextAfterSequence: number;
  nextBeforeSequence: number;
}
/** The reader's role in a shared gadget's conversation. */
export interface ConversationAccess {
  role: "owner" | "member";
}
export interface Receipt {
  messageId: string;
  submissionId: string;
  taskId?: string;
  conversationId?: string;
  text?: string;
  spentUsage?: SpentUsage;
}
export interface SpentUsage {
  lighterModel: boolean;
  resetsAt: string;
  action?: "upgrade" | "boost";
}
export interface GroupMessageReceipt {
  messageId: string;
  sequence: number;
  text: string;
}
export interface Task {
  taskId: string;
  conversationId: string;
  title: string;
  status: string;
  createdAt: string;
  updatedAt?: string;
  lastRunStartedAt?: string;
  lastRunCompletedAt?: string;
  /** The Trigger whose run created this conversation; null or absent for an ordinary conversation. */
  scheduleId?: string | null;
  /** Who started it, in a Family context (contracts/family.md, Authorship). */
  author?: MessageAuthor;
}
export interface GadgetLocation {
  source: "ip"; city: string; region: string | null; country: string;
  latitude: number; longitude: number; at: string;
}
export interface Gadget {
  pairingId: string;
  location?: GadgetLocation | null;
  nodeId: string;
  name: string;
  online: boolean;
  platform: string | null;
  version: string | null;
  conversation?: { taskId: string } | null;
  capabilities: Record<string, unknown> | null;
  events: { name: string; description: string }[];
  instructions: string | null;
  /** contracts/gadget-identity.md. Older servers omit these: the gadget is not set up. */
  origin?: "official" | "custom";
  product?: { id: string; name: string } | null;
  environment?: "dev" | "production" | null;
  /** The Live session on the gadget right now; absent on older servers. */
  live?: GadgetLive | null;
  /** Who shares it (contracts/gadget-sharing.md); absent on older servers. */
  share?: GadgetShare;
  /** Every command it runs, with the server's prototype text; absent on older servers. */
  commands?: GadgetCommandInfo[];
}
export interface GadgetCommandInfo { name: string; description: string; prototype: string }
/** The account owns the gadget, or uses one its owner shared with it. */
export type GadgetShare =
  | { role: "owner"; members: number; pending: number }
  | { role: "member"; owner: { name: string }; membershipId: string };
/** Someone the owner shared the gadget with, or invited to it. */
export interface GadgetMember {
  id: string;
  status: "active" | "pending";
  name: string | null;
  /** The masked email or phone number the invite went to. */
  contact: string;
  invitedAt: string;
  acceptedAt: string | null;
}
/** A pending invite to use someone else's gadget. */
export interface GadgetInvite {
  id: string;
  gadget: { name: string };
  from: { name: string };
  invitedAt: string;
  expiresAt: string;
}
export interface GadgetLive {
  by: "app" | "gadget";
  startedAt: string;
  apps: number;
}
/** `POST /gadgets/pairings/{id}/live`: where to open the Live socket, within `expiresIn` seconds. */
export interface GadgetLiveTicket {
  url: string;
  ticket: string;
  nodeId: string;
  expiresIn: number;
  live: GadgetLive | null;
}
/** contracts/client-protocol.md, Call: a one-minute ticket for the Call socket on the gateway. */
export interface CallTicket {
  url: string;
  ticket: string;
  expiresIn: number;
  call: { startedAt: string; apps: number } | null;
}
/** A gadget with a known origin and a bound product. Unknown origins and missing fields are not set up. */
export function gadgetIsSetUp(gadget: Gadget): boolean {
  return (
    !!gadget.product &&
    (gadget.origin === "official" || gadget.origin === "custom")
  );
}
/** "Impo Desk · Official · Dev", "Impo Desk · Official", "Lamp · Custom" or "Custom · Not set up". */
export function gadgetOriginLabel(gadget: Gadget): string {
  if (!gadgetIsSetUp(gadget) || !gadget.product) return t("types.customNotSet");
  if (gadget.origin === "custom") return t("types.nameCustom", { name: gadget.product.name });
  return [
    gadget.product.name,
    t("types.official"),
    gadget.environment === "dev" ? t("types.dev") : null,
  ]
    .filter(Boolean)
    .join(" · ");
}
export interface Schedule {
  frequency: "once" | "daily" | "weekly";
  timeZone: string;
  runAt: string | null;
  time: string | null;
  weekdays: number[];
}
/** `run` starts a Task; `notify` is a reminder pushed to the phones (contracts/scheduled-tasks.md). */
export type ScheduleAction = "run" | "notify";
export interface ScheduledTask {
  id: string;
  title: string;
  goal: string;
  action: ScheduleAction;
  schedule: Schedule;
  enabled: boolean;
  revision: string;
  nextRunAt: string | null;
  missedAt?: string | null;
  createdAt: string;
  updatedAt: string;
  /** Who created it, in a Family context (contracts/family.md, Authorship). */
  author?: MessageAuthor;
}
export interface ScheduledRun {
  id: string;
  taskId: string | null;
  scheduledAt: string;
  status: string;
}
export interface Memory {
  id: string;
  content: string;
  categories: string[];
  sourceIds: string[];
  createdAt: string;
  updatedAt: string;
  expiresAt?: string;
}
export interface SpeakerReview {
  revision: number;
  status: "unconfirmed" | "confirmed" | "not_present";
  selfSpeakerIds: string[];
  excludedUtteranceIds: string[];
}
export interface Recording {
  id: string;
  startedAt: string;
  endedAt: string;
  status: string;
  transcript: string | null;
  error?: string;
  utterances?: {
    id: string;
    speaker: string | null;
    startMs: number;
    endMs: number;
    text: string;
  }[];
  speakerReview?: SpeakerReview;
  location?: {
    label?: string;
    spans?: { from?: string; to?: string; city?: string; country?: string; district?: string }[];
  };
}
export interface Connector {
  author?: MessageAuthor | null;
  id?: string;
  kind?: "custom_mcp";
  revision?: number;
  url?: string;
  authType?: string;
  headerNames?: string[];
  toolCount?: number;
  skippedTools?: { name: string; reason: string }[];
  testedAt?: string;
  pendingEdit?: boolean;
  error?: string;
  toolkit: string;
  name: string;
  description?: string;
  logoURL?: string;
  featured?: boolean;
  status: string;
  email?: string;
  expiresAt?: string;
}
export interface FeedTaskSource { briefId: string; cardId: string }
export interface FeedAction {
  id: string;
  kind: string;
  target: string;
  label: string;
  prompt?: string;
  feedSource?: FeedTaskSource;
}
/** One thing (contracts/brief.md, One card, one thing); a card with `intent` is an app item with a checkbox. */
export interface FeedCard {
  kind?: "update" | "suggestion";
  intent?: string;
  completed?: boolean;
  revision?: number;
  /** A card the user starred (contracts/brief.md, Discuss and Star). */
  starred?: boolean;
  id?: string;
  type?: string;
  style: string;
  eyebrow: string;
  title: string;
  body: string;
  bullets: string[];
  sourceIds: string[];
  links: { title: string; url: string }[];
  action?: FeedAction;
  media?: FeedMedia[];
}
export interface FeedMedia {
  fileId: string;
  mediaType: string;
  alt: string;
  width?: number;
  height?: number;
}
export interface Brief {
  id: string;
  /** The slot id; a Feed post's starts with `post-` (contracts/brief.md). */
  kind: string;
  localDate: string;
  timeZone?: string;
  scheduledAt: string;
  label: string;
  /** Who posted it; picks the label's icon (contracts/brief.md, Origin). */
  origin?: string;
  status: string;
  createdAt: string;
  completedAt?: string | null;
  content?: { cards: FeedCard[] };
  sources: {
    id: string;
    kind: string;
    recordId: string;
    title: string;
    occurredAt: string;
    text?: string;
  }[];
  errorCode?: string;
}
export interface Usage {
  percent: number;
  resetsAt: string;
  boosts?: number;
  boostOutlook?: BoostOutlook;
}
export interface BoostOutlook {
  power: boolean;
  now: { power: boolean; images: boolean };
  next: { power: boolean; images: boolean; percent: number; times: number };
  needed: number;
}

export interface TodaySettings {
  /** Whether Impo may add suggestions to Today; null settings mean on. */
  enabled: boolean;
}
export interface Product {
  id: string;
  title: string;
  merchant: string;
  url: string;
  imageURL?: string;
  description?: string;
  price?: { amount: string; currency: string; formatted: string };
  available?: boolean;
  options: { name: string; values: string[] }[];
}
export interface ProductSelection {
  schemaVersion: 1;
  selectionId: string;
  productIds: string[];
  query?: string;
}
export interface DeliveredFile {
  schemaVersion: 1;
  fileId: string;
  name: string;
  mediaType: string;
  sizeBytes: number;
  preview?: { fileId: string; width: number; height: number };
  video?: AttachmentVideo;
}
export const record = (value: unknown): ObjectValue | undefined =>
  value !== null && typeof value === "object" && !Array.isArray(value)
    ? (value as ObjectValue)
    : undefined;
export const terminal = (status: string) =>
  ["completed", "failed", "cancelled"].includes(status);
export function replyErrorNotice(code: string | undefined): string | undefined {
  switch (code) {
    case "content_policy_violation":
      return t("types.modelBlockedThisReplyAfter");
    case "max_steps":
      return t("types.thisReplyReachedItsStep");
    default:
      return undefined;
  }
}
