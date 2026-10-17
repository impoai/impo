# Personal browser API

Version: 1. All routes are under `/api/v1/browser`, require the current user's
Impo authentication, and return `Cache-Control: no-store`. The API rejects extra
fields and unsupported query parameters. Browserbase credentials and CDP URLs
are never client fields.

## Status and commands

| Route | Method | Body | Result |
| --- | --- | --- | --- |
| `/` | GET | None | Enabled flag and owned browser status; no provider capabilities. |
| `/preview` | GET | None | `available` and an optional bounded JPEG preview of the current page. |
| `/open` | POST | `controllerId` UUID | 202 with current status; requests durable allocation or reuses an owned session. |
| `/heartbeat` | POST | `controllerId` | Refreshes the 90-second foreground activity deadline. |
| `/viewer` | POST | `controllerId`, `generation` UUID, optional `pageId` | Ephemeral `url`, `pageId`, `pages`, `generation`, `refreshAfterSeconds`. |
| `/input` | POST | `controllerId`, `generation`, `pageId`, `command` | `{ "ok": true }` after server CDP acknowledgement. Never automatically retry uncertain mutations. |
| `/take` | POST | `controllerId` | Gives the user control at once. An agent action already under way finishes; the next one is refused. |
| `/resume` | POST | `controllerId`, `clientMessageId` UUID | Returns agent control and accepts an idempotent follow-up in the associated conversation. |
| `/stop` | POST | `controllerId` | Requests human control, cancels the associated submission and removes its browser binding. |
| `/detach` | POST | `controllerId` | Removes this controller. Human sessions close; agent sessions can continue. |
| `/close` | POST | `controllerId` | Releases the running session; retains the saved profile. |
| `/reset` | POST | `controllerId` | Releases the session and deletes saved website data. Native UI asks for confirmation. |

Status contains `enabled`, `status` (`idle`, `starting`, `ready`, `closing`,
`failed`) and, when applicable, `generation`, `controllerId`, `controlMode`
(`human` or `agent`), `title`, `submissionId`,
`conversationId`, `expiresAt` and a sanitized `error`. These are Impo identities.
A conflicting active controller receives 409. Stale or foreign controllers cannot
obtain a viewer or send input. Reopening during profile saving returns `closing`;
wait for `idle` before opening again.

Inputs support `navigate {url}`, `text {text}`, `key {key}`, `back`, `forward`,
`reload`, `click {x,y}`, `scroll {x,y,deltaY}` and `viewport {width,height}`.
The actual discriminator is `type`; for example:

```json
{"type":"text","text":"Committed input"}
```

Text accepts 1–4096 characters including whitespace. Allowed keys are Enter,
Backspace, Tab, Escape, ArrowLeft and ArrowRight. URLs must be HTTP(S) without
embedded credentials; known loopback/metadata addresses are rejected. There is no raw
JavaScript/CDP endpoint. Inputs require human control on native routes; agent
actions require agent control and their owned tool invocation.

## Browser cards and agent tools

Rebyte's `impo_browser` returns an `ok` tool envelope containing:

```json
{"kind":"browser","schemaVersion":1,"browserId":"opaque-impo-id","title":"Check my booking","status":"starting"}
```

Subsequent observe/actions can include `observation` for the model. History
persists only `kind`, `schemaVersion`, `browserId` and `title`; observations and
viewer capabilities are not immutable card fields. Native clients deduplicate
browser cards by ID. Opening a card resolves the current user's live browser
through the API, never through an embedded URL.

`wait_for_user` requests human control and tells the agent to end its turn.
Cancelled and terminal submissions cannot issue browser commands. Resume accepts
an ordinary follow-up so the agent observes the current page again.

## Transport limits

The iOS renderer uses Browserbase Live View plus native text forwarding. Web and
Desktop embed the same Live View in a sandboxed iframe and forward committed text
through `/input`. They embed only HTTPS `browserbase.com` viewer URLs. A viewer
URL is a sensitive interactive bearer capability, valid for a requested 600
seconds, renewed after 480 seconds. The UI disables direct interaction while
watching; this is not provider-enforced read-only access or immediate revocation.
Impo's control mode cannot fence an externally copied viewer URL. Session release
is the hard boundary. Sessions are limited to 900 seconds and profiles are saved
between confirmed releases. See the design
for lifecycle, privacy and physical-device validation limits.
