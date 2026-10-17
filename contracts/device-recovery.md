# Continuing a device read

A device-tool timeout ends that invocation. An eligible read also creates an
owned, durable request in `device_recoveries`. This is product state for a visible
Continue card, not an execution queue. Viewing, reconnecting or polling the card
never starts another read.

## Eligible operations

Health, calendar, reminder and contact reads can be continued. Desktop `impo_desktop_files` permits `roots`, `list` and `read`
only. Writes, shell commands, keyboard/mouse input, screenshots, current location
and link/navigation handoffs are excluded. A function's arguments are validated
before it qualifies. Unknown operations fail closed.

Every request retains the exact original device, tool arguments and original
question for seven days from the timeout. Its small public view contains:

```text
id, conversationId, messageId, deviceId, toolName, title, detail
status: pending | running | completed | cancelled | expired | failed
createdAt, updatedAt, expiresAt
submissionId: the latest continuation, when one exists
```

Dates and paths in the saved operation are never recomputed on Continue. A
reconnect does not transfer the request to a different device of the same
platform. Timeout copy must not assert that the user backgrounded the app or
denied permission. Empty HealthKit data remains unknown availability.

## Commands and presentation

- `GET /api/v1/device-recoveries` returns `{recoveries}` for the authenticated
  user: only `pending` and `running` requests, newest first, at most 100.
  Pending records past their deadline become expired. An ended request
  (completed, cancelled, expired or failed) leaves the list; its outcome is in
  the conversation. Main Chat shows each request as a compact line with its
  actions directly under the message named by `messageId`, not as a card above
  the composer. A request whose message is not loaded stays out of view until
  the user scrolls to it. The line disappears when its request ends; clients
  keep no history of ended requests.
- `POST /api/v1/device-recoveries/:id/continue` takes
  `{deviceId, clientMessageId}` and returns HTTP 202 with
  `{recovery, messageId, submissionId}`. The client uses its own registered
  device ID, checks its currently enabled access, and keeps the same
  `clientMessageId` across an uncertain response or process restart. The server
  validates ownership, the original device, current capability, pending state,
  expiry and an idle conversation before accepting one new submission.
- `POST /api/v1/device-recoveries/:id/cancel` takes `{}` and returns `{recovery}`.
  It cancels pending requests or the active continuation. Repeating cancellation
  is safe. Another owned client can cancel, but cannot execute for the device.

Continue uses the ordinary conversation admission transaction and signals its
Temporal workflow directly after commit. A lost signal returns a retryable 503;
repeating the command returns its original receipt and signals again. An old
command remains idempotent after the request returns to pending or ends. A later
explicit attempt needs a new command ID. `submissionId` remains in the public
record so clients can reconcile an uncertain acceptance.

A `running` card alone does not prove Temporal received the admission signal.
After an uncertain POST, clients retain the original command and offer Retry
Continue even when that card is running. A successful POST acknowledges it;
a terminal response, absence from the list or a later pending state proves the
prior attempt ended. Retrying
the saved command signals the existing submission and never admits another read.
Clients sharing command storage clear only the acknowledged command identity.
An older history snapshot must not clear a newer command: compare `updatedAt`
against the server timestamp saved when that command was created.

Native clients fetch on foreground and refresh during active work. Web can show
requests and cancel them; it directs the user to the original device. Desktop
enables Continue only for its actual registered installation with the relevant
access enabled. A permission prompt remains a separate explicit user action.
No new blanket authorization is implied by Continue.

## Execution and lifetime

Inside the existing Temporal conversation activity, the continuation creates a
new device invocation with the saved arguments before any new model input. Its
deadline is the shorter of the usual device timeout and the recovery deadline.
The existing owned claim and durable immutable result receipt apply. A Worker
restart reuses the same invocation and accepted data. The expired original
invocation remains expired and rejects late first results.

Owned CSV attachments are placed in the Rebyte environment before its new turn.
The agent receives the frozen read result and original question as separate data
context, and answers in Main Chat. This works across provider Session rotation;
it does not depend on an indefinitely waiting provider turn. The recovery result
is not submitted as a fabricated provider function-call output.

A successful read and reply complete the card. A repeated device failure returns
it to pending within its original seven-day deadline; another explicit tap is
required. Cancellation fences native results and further execution. A provider
failure after a successful read marks the card failed. Terminal cleanup removes
saved arguments and the original question, preserving card metadata and receipts;
expiry cleanup occurs on discovery. Account deletion removes all owned records.

The product does not keep a Worker waiting for the user's next visit. The
existing conversation workflow ends normally and a later Continue starts or
signals it again. No database job queue or new Temporal workflow is introduced.

## Verification and rollout

Use `npm run db:push` for local development. Production uses the tagged Server
release workflow: review the additive Drizzle schema plan, approve its exact
hash, and let the workflow apply it before updating Worker and API. Production
Temporal replay is required before the switch. Ship clients after the new API
is healthy. No migration history is generated.

Device integration tests use isolated PostgreSQL, a real Temporal server, actual
API/Worker processes and a deterministic Rebyte protocol double. They cover
restart recovery, exact arguments, ownership, revocation, duplicate admission,
lost provider acknowledgement, cancellation, repeat timeout and expiry. Native
UI fixtures and protocol tests do not establish physical HealthKit, Health
Connect, background or Desktop OS-permission behavior.
