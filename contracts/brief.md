# Feed content contract

Status: structured cards implemented locally, 2026-10-16. Server and iOS,
Android, Web and Desktop clients require coordinated release. Live connected-account
quality and real push delivery have not been accepted by these local tests.
Legacy editions retain their original schema and actions.

Clients request `cardVersion=3` on Feed list and detail reads to receive structured
cards. Requests without this capability receive version 2 content with list items
flattened into ordinary cards, including a Completed label for checked items.
Task, source and connection actions keep their server validation. This is
request-scoped, so old and new devices on one account can coexist. Client
registration accepts versions 2 and 3 and retains the highest registered version;
it does not select the response shape for other devices.

## Morning generation

The per-user Temporal background workflow still wakes every 50–70 minutes, using
replay-safe uniform jitter around one hour. It stops after seven inactive days and
restarts on the next authenticated request. Memory keeps its own behavior.

The Feed activity checks eligibility before reading connected-app contents. The
first tick within three hours of the enabled `morning` slot (08:00 by default),
in the saved time zone, may generate one edition for that local date. Subsequent
ticks reuse its result. There is no late-day catch-up. Disabled morning settings
pause generation; other legacy slots do not schedule new editions. A failed,
suppressed or deleted morning edition is not regenerated that day. A retry at the
same scheduled timestamp retains its edition even if the user's time zone changes.
Old in-flight hourly editions finish with their original prompt and parser.

`prompts/morning-feed.ts` defines a dedicated Rebyte Agent, independent of Chat and
scheduled-task instructions. The server selects connected Gmail, Outlook and
Google Calendar accounts before the model runs. Its read-only tools can access
only that frozen plan. It looks for replies needed from yesterday's mail and
preparation for today's calendar events, using the supplied time zone, with bounded
queries and tool receipts. Other connected apps are excluded. It receives no
unrelated Chat, Rewind or Memory history. Failed reads remain unknown. When no
supported app is connected, verified catalog state may support one connection
suggestion; without a supported read or eligible suggestion, no model is called.

The agent emits at most five items/suggestions in one action list and at most one
connection suggestion. Server validation resolves evidence and action IDs.
Nonempty candidates require JEV publication approval (probability >= 0.7), with
cited item evidence and up to five recent publications. The decision and candidate
hash persist before completion. Rejection has no visible post, topic cooldown or
notification. Review failures never bypass the gate; missing `TYPESAFE_API_KEY`
pauses generation. Empty candidates require no decision call.

## Structured cards (schema version 3)

Presentation `kind` is separate from legacy `type`, which still controls content
preferences. Existing text/source/link fields remain available for old cards.

| Kind | Content | User state | Action |
| --- | --- | --- | --- |
| `action_list` | A title and `items`, each with evidence, title and explanation | Each item has `completed` and `revision` | Optional `open_task` opens a dedicated conversation |
| `update` | A product event such as a ready Rewind | No checkbox | `open_rewind` opens the owned reader |
| `suggestion` | A verified opportunity such as connecting Gmail | No checkbox; current connection state controls visibility | `connect` opens the platform's connection flow |

Action-list items retain the common card text, link and action fields. Their finite
`intent` is `reply`, `prepare`, `follow_up` or `review`. One concrete external
resource supports each item. The server derives its 24-character ID from the
connection generation, resource identity and intent. Edition IDs, wording, capture
time and deadline-stage changes do not reset that item's state. Reconnecting an
account supplies a different generation. Agents cannot write item IDs, state,
revisions, platform routes or arbitrary action destinations.

`feed_item_states` stores only product state, keyed by `(user_id, item_id)`:
completion, revision and the optional task reference. Reads overlay this state onto
all editions that show the item. An old checklist remains in history after its
source snapshot expires, but it is hidden if its connection is revoked/replaced or
its category/topic is hidden. Actions recheck the connection; the task agent must
re-read old source data before acting. Completion is reversible and does not
change the external app. Source completion is never inferred from a button click.

`PATCH /today/briefs/:briefId/cards/:itemId/state` accepts
`{completed: boolean, revision: integer}` and returns `{id, completed, revision}`.
This sets a value instead of toggling it. An already-satisfied retry returns the
current state. A conflicting revision returns 409 `feed_item_changed`; clients
refresh and let the user retry. Ownership, item membership and visible post state
are checked. Non-checklist cards cannot acquire completion state.

`POST /today/briefs/:briefId/cards/:itemId/action` validates the server-owned action.
For `open_task`, it atomically creates one owned task and empty conversation, stores
the item/source context as untrusted data, and returns an `open_resource` action
with the task UUID. Repeated or concurrent clicks return that same task. This
creates no message, submission, model call or external write. The user's first
message starts the normal Temporal conversation workflow. Opening the task never
marks the item completed. A deleted task is not silently recreated.

Clients implement semantic actions locally: task navigation, Rewind navigation,
and connection setup. Web filters Connections to the requested toolkit; native
clients open that toolkit's connection screen. Checkbox controls and source/action
buttons are separate. All three clients preserve completion in exports.

## Publication and notifications

`postToFeed` in `server/src/db/repositories/feed-repository.ts` is the server-only
publication entry point for trusted product events. A producer supplies the owner,
stable key, typed source and bounded copy inside its completion transaction. The
server verifies source ownership/readiness and derives the destination. It returns
`{postId, notificationEventId}`; the producer workflow starts delivery after commit
and can recover the pending ID on retry. There is no public publishing endpoint or
arbitrary URL/action authorization. Extend source validation and client handlers
when adding a new product source.

The first producer is Rewind summary completion. The summary, ready session,
`Your Rewind is ready` update and notification event commit together. Stopping a
recording alone does not post; failed/empty sessions do not post. The stable
`rewind-ready/<sessionId>` key prevents duplicates. Rebuilds update the original
post without moving it or notifying again. Deleted posts stay deleted. Unready or
removed sources hide their posts and reject navigation. Trusted ready events
bypass JEV and morning eligibility; they use the same Feed notification preference.

Every nonempty publication records one notification event through
`enqueueFeedNotification`, subject to the existing `brief` (Feed) preference,
registered installations and one-hour expiry. Disabled alerts leave posts visible;
reenabling never backfills old alerts. The `urgent` field does not gate delivery.
JEV and push copy operate on the actual list items. Source/connection validity and
current owned item state are rechecked before sending. Completed items are excluded;
delivery is suppressed when no eligible content remains. Undo restores eligibility
for a still-pending delivery. State edits and task-opening clicks do not notify.

Same-resource generated topics retain the existing thirty-day repetition cooldown;
a changed explicit deadline/stage may create a new topic without resetting item
completion. Completion rows are independent of edition tombstones. Account deletion
removes both, along with task context. Raw tool receipts and external context bodies
are discarded after publication; the selected card's bounded copy and source IDs
supply later task context.

Generation remains a Temporal activity in the background workflow (`today.v1`),
with bounded provider attempts and durable bookkeeping. There is no database job
queue or polling scheduler. Deploy schema changes with `npm run db:push` before
code, including `feed_item_states` and `actions.feed_context`. For the first upgrade,
create the replacement check constraints as described in the
server deployment notes;
renaming the old checks preserves their incompatible definitions. Deploy the
compatible server before clients that request `cardVersion=3`. Replay
production histories before a server release. No deployment or production Feed
reactivation is implied by local validation.

## Legacy card vocabulary

The following vocabulary remains readable for existing editions. The new morning
agent does not generate feature promotions, occasions or generic recaps.

Brief helps the user discover useful next steps, understand relevant updates, and
get more value from Impo. A recap is one possible card, not the purpose of every
edition. The server defines the vocabulary and supplies verified context. A
Rebyte Agent chooses relevant cards and writes their localized content. The same
contract serves iOS and Android.

## Card types

| `type` | Meaning | Required context | Example |
| --- | --- | --- | --- |
| `suggestion` | A concrete next step the user could take or ask Impo to help with. | Relevant owned sources or a verified available capability; distinguish an offer from a factual update. | Prepare questions for an upcoming discussion; offer to review recent email. |
| `recap` | A short, useful update about something that happened. | Owned, versioned evidence of the event or result. | A requested report finished; show its result and an optional follow-up. |
| `connect` | Explain a specific benefit of connecting or reconnecting an app. | A supported connector and verified disconnected/expired state, eligible for this user. | Connect Gmail to ask Impo for help reviewing email. |
| `feature` | Introduce a real feature the user may find useful. | An enabled feature catalog entry, platform/build eligibility, and known exposure/use state. | Try scheduling a recurring task. |
| `occasion` | A timely, relevant greeting or calendar note, without forcing an action. | A verified dated occasion and an appropriate user-selected region/calendar preference. | A Mid-Autumn Festival greeting on the verified local date. |

These describe intent, not appearance. `style` in the old contract only controls
presentation and cannot determine whether a card is a recommendation or a recap.
The edition's existing `kind` still identifies its scheduled slot, not card type.

## Model output

The fixed keys below are defined by the application. The model chooses values,
selects from supplied IDs, and orders cards; it cannot invent another card type,
feature, connector, capability, route, or permission.

| Key | Meaning and constraints |
| --- | --- |
| `title` | Edition headline, at most 100 characters. |
| `summary` | A short introduction to what is worth the user's attention next, at most 600 characters. Retained for compatibility; it does not instruct the model to summarize the day. |
| `cards` | Ordered cards, zero to five. Fewer useful cards are preferable to filler. |
| `cards[].type` | One of the five intent types above. |
| `cards[].eyebrow` | Short localized topic label, at most 60 characters. |
| `cards[].title` | The recommendation, update, invitation, or greeting itself, at most 100 characters. A suggestion should name an achievable step. |
| `cards[].body` | Why this is relevant now, with a brief explanation grounded in the supplied evidence; at most 1,200 characters. Do not repeat the title or retell the full source. |
| `cards[].bullets` | Optional steps or useful details, zero to five strings of at most 240 characters. Persist an empty array when absent. |
| `cards[].sourceIds` | IDs from owned personal sources supplied to this generation. Personal claims must be supported by these sources. |
| `cards[].contextIds` | IDs of supplied context records: connection state, capability, feature, verified occasion, or authorized external-data result. No invented IDs. |
| `cards[].links` | Public evidence links returned by a verified lookup, each with `title` and `url`. Validate against actual returned URLs, not merely whether any web search occurred. |
| `cards[].action` | One optional next action, or `null`. A suggestion can also describe an offline step without a button. |
| `cards[].action.id` | An ID from the server's eligible action catalog for this generation. The server owns its meaning and destination. |
| `cards[].action.label` | A specific localized button label, at most 60 characters, such as "Connect Gmail" or "Draft an outline". |
| `cards[].action.prompt` | An editable user-facing draft, at most 1,000 characters, only for a `chat_draft` action; otherwise `null`. It must be consistent with the card and its evidence. |

`sourceIds` and `contextIds` together are limited to ten references per card;
`links` is limited to five. At least one valid evidence reference is required.
The type-specific context requirements still apply even when a public URL exists:
a link alone cannot establish the user's connection state or that a feature is
enabled. Personal references never substitute for an authorization check.

Example model output, assuming the input contains the named verified connection
state and eligible action:

```json
{
  "title": "A useful next step",
  "summary": "Bring email into Impo when you are ready.",
  "cards": [
    {
      "type": "connect",
      "eyebrow": "Email",
      "title": "Get help reviewing your inbox",
      "body": "Connect Gmail to ask Impo which messages need a reply and draft responses for you to review.",
      "bullets": [],
      "sourceIds": [],
      "contextIds": ["connection:gmail:disconnected"],
      "links": [],
      "action": {
        "id": "connect:gmail",
        "label": "Connect Gmail",
        "prompt": null
      }
    }
  ]
}
```

This is an example payload, not a claim about the current user's account.

## Context and action catalogs

Keep the existing owned Chat, Task and confirmed personal Rewind sources. Extend
the generation input with server-supplied, versioned context records and eligible
actions. Each context record has an ID, a kind, a verified payload, its capture
time and a freshness/expiry rule. The model may select and reference records; it
may not create records itself.

| Context | What the server supplies and checks |
| --- | --- |
| Connections | Supported toolkit, authoritative connection state and freshness. Actual tool permissions are checked when the user requests an action in Chat. Unknown or failed lookup is not disconnected. Google sign-in is not authorization to Gmail or Calendar. |
| Features | Stable feature ID, actual behavior, release/enablement state, supported platforms and minimum builds, and known exposure/use state. Absence of analytics does not prove a user has never used a feature. |
| External results | Results fetched through an authorized integration, with owned provenance, fetch time, scope and expiry. A connected account alone is not evidence of unread messages or an upcoming event. |
| Occasions | Stable occasion ID, verified date/year/calendar, applicable region, local time zone and source. Language alone does not determine religion, cultural observance or holiday preference. |
| Recent suggestions | Previously published topics, dismissals, snoozes and completed/adopted actions. Prior generated prose is repetition history, not new factual evidence. |
| Preferences | Enabled content categories and muted topics. These filter candidates before generation. |

The eligible action catalog uses a small fixed vocabulary:

| Action kind | Behavior after a user tap |
| --- | --- |
| `chat_draft` | Open the card’s editable Chat draft. Preserve an existing draft or ask the user before replacing it. Nothing is sent until the user presses Send. |
| `connect` | Open the existing connection detail/authorization flow for the server-selected toolkit. Never authorize silently. |
| `open_feature` | Navigate to a registered feature, such as scheduled tasks or Rewind speaker review. |
| `open_resource` | Open the supplied owned task. Recheck ownership at access. |

The model returns an action ID, not a URL, route, OAuth scope, API request, or
executable command. The server resolves the ID to a structured client action and
validates that it is appropriate for the card type and context. Free-text prompts
remain untrusted drafts, not system instructions or authorization for external
writes. A tap cannot automatically send email, create a task, or start recording.

For example, `suggestion` + an eligible Gmail `chat_draft` can say "Want to review
recent email?" without fetching mail during Brief generation. "You have three
new messages" requires an actual fresh external-result record. The initial
implementation need not introduce automatic background inbox access.

## Composition and repetition

Server policy defaults:

- Prefer one to three relevant cards, at most five. Lead with a useful next step
  when one exists; do not require every edition to contain every type.
- Allow at most one recap per edition, and at most one connection/feature
  introduction combined. A legitimate recap can be the only card when no useful
  next step exists. Do not fabricate recommendations to satisfy a quota.
- All slots can look forward. Morning can prepare the day; midday can suggest an
  adjustment; evening can suggest closure or preparation for tomorrow. Evening
  does not mean mandatory retrospective summary.
- Rank by user relevance, timeliness and usefulness, rather than promoting a
  connector merely because it is available. A new user may receive onboarding
  cards supported by verified product context even with no personal sources.
- Apply account-level repetition rules across devices and slots. Start with a
  seven-day cooldown for the same connection/feature introduction and a one-day
  cooldown for the same personal suggestion topic. New, materially changed
  evidence may qualify for a different topic; rewording does not reset cooldown.
- Compute topic identity from server-owned resource/candidate identities; never
  trust a model-generated random key. Persist exposure with the accepted edition
  so retries and simultaneous hourly checks cannot publish duplicate prompts.
- A dismissal suppresses that topic until the user restores it; a snooze has an
  explicit date. Connecting the app or adopting the feature removes the relevant
  onboarding candidate. Do not rotate an already-dismissed introduction into a
  different card type to show it again.
- Greet once per occasion per applicable local date window. Do not invent a
  lunar-calendar date from memory or repeat greetings in every slot.
- If nothing qualifies, an empty edition is valid. Do not send a contentless push.
  Brief delivery still respects the existing separate notification preference.

Add category switches and muted/snoozed topics to account-owned Brief content
preferences. Keep them separate from briefing times and the existing push toggle:
what appears, when it is generated, and whether the user gets a push are distinct
choices. Reuse the owned settings API; do not maintain device-only policy copies.

## Server-owned metadata and lifecycle

The API adds a content `schemaVersion: 2`, stable card IDs, resolved actions,
derived presentation styles, generation time, expiry, and topic identities after
validation. The model does not own these fields, user identity, slot timing,
priority overrides, provider IDs, connection truth, or notification decisions.

Resolve styles deterministically: suggestion to `plan`, recap to `reflection`,
connect and feature to `discovery`, occasion to `focus`. Preserve the old text,
bullet, source and link fields so older clients can display the content.

Recheck volatile eligibility before publishing and when resolving an action.
For example, a user connecting Gmail during generation invalidates its connection
prompt. A changed permission can disable an old email action; an expired greeting
can remain visibly historical but is no longer eligible for a push. Preserve
existing owned-source revision/deletion withdrawal rules. API reads must not
expose revoked private source content through an action or a stale card.

Treat context text, retrieved pages and model output as data. Validation must
reject unknown IDs, arbitrary destinations, unsupported type/action pairings,
expired candidates and unsupported factual claims where machine-checkable.
Structural checks are necessary but cannot establish semantic truth; generation
acceptance also needs representative live examples and review of their claims.

## Implementation sequence and acceptance

1. Agree on this vocabulary and field semantics; update the generator, validator
   and shared fixtures together. Add suggestion/recap semantics to the existing
   personal-source path without inventing new connector or feature evidence.
2. Add verified connection/capability context, a maintained feature catalog,
   category preferences and durable repetition state. Enable their card types
   only when those inputs and native destinations are implemented.
3. Add verified occasion context and, separately, any explicitly authorized
   background external-data retrieval. Offers to inspect email do not require
   that retrieval feature.
4. Add native action rendering and interaction reporting on both platforms.
   Gate actions by supported client versions. Existing editions retain their
   original schema; never reinterpret old `style` values as new intent types.

Acceptance must cover connected/disconnected/expired/unknown connector states;
Google login without Gmail authorization; supported and unavailable feature
builds; empty personal context; real local dates; no invented unread counts;
cross-device repetition and dismissal; source revocation; account switching;
draft preservation; and backward-compatible rendering. Live model checks must
show relevant next steps rather than relabeled summaries, without making any
external changes. Publication and native releases follow implementation and
validation.


## Legacy API and initial catalogs

- `POST /api/v1/today/client` with `{"version":2}` registered support for native actions without rewriting preferences. Version 3 now registers structured-card support. Settings updates can also include `briefClientVersion: 2` or `3`.
- `PUT /api/v1/today/settings` accepts `contentPreferences: { categories: { suggestion, recap, connect, feature, occasion }, occasionCalendar }`. All category values are booleans; the calendar is `none`, `gregorian`, or `chinese`. Omitted preferences are preserved for older clients.
- `POST /api/v1/today/briefs/:id/cards/:cardId/action` resolves an owned, visible, unexpired action after rechecking current eligibility.
- `POST /api/v1/today/briefs/:id/cards/:cardId/feedback` accepts `{"action":"dismiss"}` or `{"action":"snooze"}` (seven days). `POST /api/v1/today/topics/reset` restores hidden suggestions; exposure cooldowns remain.

Preferences and topic state are JSONB columns on `today_settings`. Publication locks this row while accepting exposure and content. Reads hide disabled categories and hidden topics; delivery rechecks these and card expiry. Historical cards may remain after expiry, but cannot perform expired actions.

The legacy catalog included Gmail, Google Calendar, Google Drive and Outlook, plus scheduled tasks and Rewind speaker selection with adoption checks. Registration of a v2 client gated those suggestions. That original slot-based generator had no external tools. The current morning agent and its restricted read plan are described above.

Occasions require an explicit calendar choice (default `none`). The maintained catalog contains New Year and Mid-Autumn dates verified through 2027; this is not a universal holiday calendar. Each introduction has exactly one context. Actions open native destinations or editable drafts; they never send automatically.

The slot-based generator that produced those connection offers, feature tips and greetings was removed. Existing editions stay readable, with their actions rechecked as described above. New editions come from the morning agent, invoked by the hourly workflow. Current settings hide feature, occasion and calendar controls while preserving their saved values for legacy content.
