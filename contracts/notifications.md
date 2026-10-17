# Notifications v1

iOS and Android share this server-owned policy. FCM delivers to Android and to
APNs for iOS. Provider private keys belong only in the server secret store.

| Category | Trigger | Setting | Destination |
| --- | --- | --- | --- |
| `chat` | A main Chat turn completes or fails | Chat replies | Main Chat |
| `scheduledTasks` | A scheduled Task turn completes or fails | Scheduled tasks | That Task |
| `tasks` | An ordinary Task turn completes or fails | Task updates | That Task |
| `brief` | Any nonempty Feed post is published | Feed | That post |

Streaming chunks, tool progress, cancellation, failed Brief generation and Rewind
recording progress do not create remote alerts. A ready Rewind summary does:
its Feed post and notification event commit with the summary. Each source event has a unique key and is
committed with the completed source transaction. Existing historical results are
not backfilled. The Feed notification preference does not change generation or
Feed visibility. Both ordinary JEV-approved suggestions and direct product posts
use this setting; urgency is not a separate push gate.

Preferences are one extensible JSON object per authenticated account in PostgreSQL
(`notification_settings.preferences`) and sync across devices. Patches merge only
the selected keys, preserving other categories. All four
default to enabled; displaying an alert additionally requires native OS permission
and an enabled, registered installation. System notification settings remain final.

[Scheduled tasks](scheduled-tasks.md) use a dedicated calendar workflow and these
same notification events. Both the
hourly background producer, Rewind completion publisher and ordinary Agent completion producers create
the same events and use the same preference evaluation; notification delivery never generates
an Agent response or runs an independent content-generation schedule.

Chat and Task alerts are suppressed for the whole account when any installation
has reported foreground presence within 60 seconds. Clients refresh presence every
20 seconds and report background immediately. The server checks both when the event
is created and immediately before sending. Suppressed events are not sent later.
Brief alerts are independent of foreground presence on other devices; each receiving
client suppresses banners while its own UI is active. Crashes/offline transitions
can leave foreground presence stale for up to 60 seconds. A notification already
handed to FCM/APNs cannot be recalled by a subsequent presence/preference update.

Each event has one Temporal delivery workflow, started by the workflow whose
activity created the event once that transaction commits. Retries expire
after one hour and recheck preferences, ownership and token validity. Invalid FCM
tokens are disabled. A stable event ID is used for collapse/display deduplication;
FCM has no exactly-once send operation, so an ambiguous network response can cause
a retry. A provider acceptance receipt is not proof of display on a device.

Lock-screen previews contain the actual reply, task result or reminder.
The title identifies the request or obligation; the body includes a readable excerpt
of the result or the user-facing failure reason. Replies are captured in the source
completion transaction before Rebyte projection cleanup. The short event preview
is cleared when all deliveries finish and is never stored for suppressed events.
Feed copy is rebuilt from currently eligible cards before each delivery, so hidden,
expired, or disconnected evidence cannot leak through another visible card.
Rewind ready previews use the post title and current card copy, and require an
owned, summarized source that is not being rebuilt. Deleted posts and missing
sources suppress pending delivery. Rebuilds can refresh a post but never create
a second notification or revive an event previously suppressed by preferences.
Old pending replies without content are suppressed instead of sending an empty alert.
Plain-text previews remove Markdown decoration and use UTF-8 byte limits that keep
the complete iOS and Android payloads within provider limits.
Payload v1 contains `eventId`, `category`, `targetId`, `registrationId` and
`expiresAt`, plus the server-authored `title` and `body`. iOS APNs alerts and
Android data messages use the same copy. Android displays these fields directly
and rejects an incomplete payload instead of substituting different wording.
Clients validate their current registration before navigation and
always fetch the destination through the authenticated Impo API. Android receives
data messages and checks the account, preference, expiry and foreground state before
display. iOS uses APNs alerts for reliable background delivery; its foreground
delegate suppresses banners. Sign-out revokes registration before ending the session
and clears local notifications; in-flight OS alerts can briefly survive revocation.

| Event | Title | Body |
| --- | --- | --- |
| Connected-app reminder | Prepare for the proposal review | The review starts at 15:00. Read the pricing section before joining. |
| Rewind ready | Your Rewind is ready | Designing a quieter day. Open your Rewind to read the summary and transcript. |
| Chat reply ready | Review the proposal | The proposal needs the annual price and a delivery date. |
| Chat request failed | Failed: Find flight options | The travel service is unavailable. |
| Ordinary or scheduled Task completed | Research today's AI news | The actual result excerpt. |
| Ordinary or scheduled Task failed | Failed: Research today's AI news | The user-facing failure reason and any partial result. |

Use direct, calm wording without repeating the app name or implying that a
failure needs unspecified user action. Completion means a finished turn; a
follow-up in a task can produce another result. Each Android tap intent uses
the full event ID as its identity so separate alerts cannot replace each
other's destination when their integer hash codes collide.

## Authenticated API

- `GET /api/v1/notifications/settings` returns `{chat, tasks, scheduledTasks, brief}`.
- `PATCH /api/v1/notifications/settings` accepts any nonempty subset of these boolean fields.
- `PUT /api/v1/notifications/installations/:installationId` accepts
  `{installationSecret, revision, registrationId, platform, token, enabled, foreground}`.
  IDs are UUIDs, the installation secret is a random UUID kept only on that device,
  and revision is a persisted, monotonically increasing safe integer. `token` may
  be null when permission or Firebase is unavailable. Returns `{registrationId}`.
- `DELETE` on that path accepts `{installationSecret, revision, registrationId}`
  and returns `{revoked: true}`. It requires the current account owner.

The installation secret is stored as a hash. It proves possession during an account
switch; higher revisions fence delayed writes from previous sessions. Every other
operation checks account ownership. Registration identifiers change with login scope.
FCM tokens, installation secrets, private keys and OAuth tokens must never be logged.


## Feed publication receipt

A trusted producer calls `postToFeed(tx, {userId, key, source, title, summary,
label, card})` in its completion transaction. The source is a typed, owned product
reference; the stable key identifies one publication across retries. The helper
returns `{postId, notificationEventId}`. A null event ID means there is no pending
delivery, for example because the Feed preference is off or no installation is
eligible. The post still exists. Generated Feed editions use the same
`enqueueFeedNotification` operation after JEV approval.

The producer's Temporal workflow starts `startNotification(notificationEventId)`
after commit. A retry must recover an earlier pending ID. The Rewind workflow
looks it up by its session's publication key once the summary is ready. No API
handler contacts FCM, and no database polling process finds delivery work.
The existing payload remains `category: brief, targetId: postId`; tapping opens
that Feed post, whose `open_rewind` action opens the associated Rewind.
