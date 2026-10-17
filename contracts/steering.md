# Conversation steering

Main Chat and existing Task conversations accept a new message while a reply is
running. iOS, Android, Web and Desktop send `steer: true` on text and voice
follow-ups. Starting a new Task keeps the existing creation request.

The composer stays available during a reply. Where Send and Stop share a
control, an empty draft shows Stop; text or attachments show Send. Only an
unconfirmed outgoing command, upload, capture or history initialization blocks
another send. Each client persists the exact command and its `clientMessageId`
before network I/O. An uncertain result retries that command before accepting a
new one. Closing a stream or leaving a page still does not cancel a reply.

## API and durable execution

`POST /api/v1/conversation/messages`, `/conversation/voice-messages`,
`/tasks/:id/messages` and `/tasks/:id/voice-messages` accept optional boolean
`steer`. Omitted or false retains queue behavior for older clients and event
producers. True participates in the immutable input hash; receipt replay returns
before changing any runs. Replaying an older request cannot cancel newer work.

After ownership, input, attachment and binding validation, acceptance atomically
requests cancellation of older nonterminal submissions in that conversation and
inserts the new message, then wakes the conversation's workflow. Other conversations remain independent.
The worker stops the old Rebyte Turn and waits for its terminal state before
starting the correction in the same Session. Rebyte's message operation queues
input; it does not automatically interrupt an active Turn. See the official
[Session API](https://www.rebyte.ai/docs/agents-api/sessions) and
[compatibility guide](https://www.rebyte.ai/docs/agents-api/compatibility).

`runtime_submissions.steered_by_submission_id` distinguishes a correction from
an explicit Stop. An older queued input may not have reached Rebyte yet. The
worker submits that input and cancels its reply so the following instruction
retains the original request in Session history. An explicit Stop clears this
marker and may discard unsent work while keeping its visible user message.
Already completed replies and effects are not rewritten.

Existing Session rotation limits remain in force. When settings require a new
Session, the worker waits for the previous queue to settle and transfers bounded
recent context, including interrupted user requests. Incomplete replies carry
status metadata. Admission and worker writes lock conversation before submission;
account admission uses a non-key update lock so foreign-key checks do not invert
that order.

## Verification

`npm run test:steering` uses isolated PostgreSQL and the installed Rebyte SDK
against a protocol double. It covers rapid queued corrections, delayed remote
cancellation, ownership, Task isolation, idempotent replay, configuration rotation
and explicit Stop. Native client tests cover sending during an active stream and
restoring unconfirmed requests; UI tests cover Send/Stop behavior. Real Rebyte
verification uses synthetic sessions and deletes them afterward. Emulator and
simulator checks do not validate physical microphones or background execution.
