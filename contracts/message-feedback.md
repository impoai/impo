# Message actions and feedback

iOS and Android Chat and Task replies open a message menu on long press.
The upper strip offers **Good response** (👍) and **Bad response** (👎), followed
by a frozen, scrollable message preview and **Reply**, **Copy**, **Select** and
**Share**. The surrounding conversation is dimmed. Outside taps and the platform
back/escape action dismiss the menu. Web has no corresponding menu in this change.

Reply quotes up to 1,500 characters into the existing composer draft and sends
nothing. Copy exports the whole readable response. Select uses the platform's
text selection; iOS selects the pressed paragraph in place, and Android opens
the existing full-response selection panel. Share opens the OS share sheet.
Streaming continues on the server while the displayed response is held through
the menu and text-selection stages.

## Impo API

Both routes require the current user's bearer token and return `Cache-Control:
no-store`:

```http
GET /api/v1/messages/{messageId}/feedback
POST /api/v1/messages/{messageId}/feedback
Content-Type: application/json

{"clientRequestId":"a9e3489a-8497-43ba-a927-4a4cd58641d5","rating":"positive"}
```

`messageId` and `clientRequestId` are UUIDs. `rating` must be `positive` or
`negative`; unknown fields are rejected. Clients cannot supply provider Turn,
Session or Agent IDs, attribution, or another user's identity.

```json
{"feedback":{"id":"feedback_example","rating":"positive","createdAt":1791561600}}
```

GET returns the current user's latest assessment, or `{"feedback":null}` when
none exists. `createdAt` is Unix seconds. POST returns the accepted assessment.
The menu displays success only after the server confirms it; failed saves remain
retryable with the same request ID. Selecting an already selected reaction does
not create another assessment. Changing the rating is a new assessment.

The API resolves the message through its owned `runtime_submissions` and
`session_bindings` records. Only assistant messages with a Rebyte Turn are
eligible. Historical messages retain their original Session/Turn mapping after
main Chat rotates to a new Session. Foreign, unknown, user-role or unavailable
messages return 404 before contacting the provider. A missing provider is 503.
Upstream outages return a safe, retryable 503; conflicting retry keys return 409.

## Rebyte adapter

The server calls [Rebyte's Feedback API](https://rebyte.ai/docs/rebyte-loop/feedback):

```json
{
  "turn_id":"turn_example",
  "rating":"negative",
  "source":{"type":"user","id":"authenticated-impo-user-id"}
}
```

The organization API key remains on the server. It needs `tasks:write` to submit
and `tasks:read` to restore feedback. An `Idempotency-Key` hashes the authenticated
user and client request ID, so uncertain and concurrent retries share one
upstream assessment. Reusing the ID with different content is rejected.

`@rebyteai/agent-extensions` provides the typed `feedback` resource on the
official client's transport. Agent execution still uses `client.beta.agents`; no
new model call is involved. Reads page past other applications' and evaluators' assessments
and expose only this user's rating and receipt.

Rebyte holds the feedback, so no duplicate feedback table or schema change is
needed in Impo. Feedback is an immutable assessment; it does not resume a Turn,
change conversation history or start training. This version does not submit
comments, corrected answers, arbitrary emoji reactions or automatic training.
Deleting a provider Session makes its feedback inaccessible through Rebyte.

## Validation and rollout

The server tests exercise the actual SDK HTTP transport, authentication,
ownership rejection before provider calls, retry deduplication, rating changes,
pagination and safe failures. The PostgreSQL/Rebyte integration suite checks
the assistant-message-to-Turn ownership mapping. Native UI tests use the shared
synthetic fixture and verify long press, selection, copy, draft replies and
feedback restoration. No production account feedback is created by these tests.

Deploy the API before distributing clients with feedback enabled. The synthetic
fixture implements owned feedback for local acceptance; offline Demo does not
claim to submit Rebyte feedback. Physical-device interaction and production
account acceptance remain separate from simulator checks.
