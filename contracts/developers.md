# Developer portal and device authorization

The independent developer portal lives at `/developers/`. Its API namespace is
`/api/v1/developers`. It uses the same Clerk account as Impo. Registration is
self-service: a person supplies basic developer information before creating
gadgets or API keys. There is no invitation, allowlist, review state, or quota.
A gadget (a gadget product, `contracts/gadget-identity.md`) is the only thing a
developer creates: one entry per kind of gadget. Its API keys and connections
live on its Keys & connections tab; they are needed only when a gadget or
program cannot be set up over Bluetooth in the Impo app. Users approving a gadget do not need developer registration.

## Credentials

| Credential | Authority |
| --- | --- |
| Clerk session | Own developer profile, gadgets and keys; consent as the signed-in user; own installed connections |
| Gadget key (`impo_dev_…`) | Start an authorization for that gadget |
| Device code (`impo_dc_…`) | Poll one authorization for 10 minutes |
| Gateway device/refresh tokens | One approved pairing in the consenting user's gateway |

Gadget keys and device codes do not authenticate the account API. Watch device
credentials cannot register developers or grant consent. Provider and gateway
admin secrets remain on the server. Key, device-code and user-code storage uses
SHA-256 hashes. An API key is returned once when created, and never included in
list responses, URLs, browser persistence, or activity records.

All requests reject unsupported fields. Bodies are limited to 8 KiB. API
responses use `Cache-Control: no-store`. Errors use the existing
`{error: {code, message, retryable}}` envelope.

## Signed-in management

| Method and path | Input / result |
| --- | --- |
| GET `/profile` | `{profile: null}` or the current developer profile |
| PUT `/profile` | `kind` (`individual` or `company`), `name` (1–120), `contactEmail` (valid email, ≤254), `purpose` (1–1000), optional `website` (HTTP(S), ≤500). Immediately registers or updates the current user. |
| GET `/gadget-products/:id/access` | Key metadata, connection metadata and the last 100 activity entries for an owned gadget |
| POST `/gadget-products/:id/keys` | `name` (1–80); returns key metadata plus the one-time `token`. Requires registration. A lost response requires creating another key and revoking the unseen one. |
| DELETE `/gadget-products/:id/keys/:keyId` | Revoke idempotently; blocks new and pending enrollment, leaves issued pairing credentials active |
| GET `/gadget-products/:id/connections/:id` | Live gateway status and capability/event metadata for this gadget's approved installation |
| DELETE `/gadget-products/:id/connections/:id` | Revoke this gadget's installation and close its device connections |
| GET `/connections` | Installations authorized by the current user, each with its `gadgetName` |
| DELETE `/connections/:id` | User revokes their own installation |
| GET `/connect/:userCode` | `{gadget: {name, description}, name, decision, expiresAt}`: the gadget, the installation name, decision and expiry |
| POST `/connect/:userCode` | `decision`: `approved` or `denied`. First decision binds the authorization to the signed-in user. |

Gadgets themselves (create, rename, manifests, units) use the `/gadget-products`
routes in `contracts/gadget-identity.md`, "Developer API".

Registration details are private to the developer. Consent shows the gadget's
name and description, not the developer's contact details. Connection diagnostics
omit user identities, credentials, conversations, task IDs and event payloads.
They include the device's declared capabilities and event names, which are
developer-supplied metadata.

## Installation enrollment

1. A developer backend sends `POST /device-authorizations` with its gadget key
   as a bearer token and `{requestId: UUID, name: string}`. The response is 201:
   `{deviceCode, userCode, verificationURI, expiresAt, interval: 10}`. An identical
   retry returns the same codes and deadline; different input with that request
   ID returns 409. A new installation attempt uses a new UUID.
2. The installation displays `verificationURI` and `userCode`. The link contains
   only the user code. The user signs into their existing Impo account and
   approves or declines. Registration and consent are separate.
3. The installation sends `POST /device-token`, bearer `deviceCode`, body `{}`.
   HTTP 202 and `Retry-After: 10` mean pending. HTTP 200 returns
   `{status: "paired", connectionId, pairing}`. `pairing` is the SDK's existing
   `pairing.json` record (`access_token`, `refresh_token`, `token_type`,
   `api_url_v2`, `noise_host`, `access_token_saved_at`).
4. Unknown/revoked gadget keys or unknown device codes return 401. Denied
   consent returns 403. Expired/revoked authorizations return 410. Stop polling
   on these terminal responses. Retry transport/503 failures with the same
   inputs and a delay, within the authorization deadline.

The authorization row UUID is the gateway pairing UUID. Issuance and revocation
serialize on the installation row. Exchanges lock the key against concurrent
revocation. The gateway supports idempotent pairing creation and retains a
removal marker, so a delayed or repeated exchange cannot recreate a disconnected
pairing. Expiry applies even after approval. Successfully issued device
credentials outlive the enrollment code and use the existing token refresh
protocol. A user can also remove the gadget through the native app; diagnostics
then report `removed`, and reissuing the same pairing returns 410.

Each pairing owns its registered nodes. It cannot replace another pairing's node,
answer another socket's command invocation, or subscribe to another pairing's
agent replies. An additional chat socket must prove ownership through the same
pairing. Explicit administrative reply broadcasts retain their existing behavior.
Gadget messages are still handled by the user's Impo agent with the account's
enabled tools and context; this is not a sandbox around agent capabilities.

## Storage and execution

Drizzle entities: `developer_profiles`, `gadget_keys`, `gadget_connections`,
`gadget_activity` (keys, connections and activity reference `gadget_products`). These hold profile, consent,
installation and audit state, never a work queue. Setup and management are direct
HTTP operations. Gadget messages and every agent turn continue through existing
Temporal workflows. Apply schema with `npm run db:push`; no migration history.

Account deletion cascades the new database rows. Existing gateway lifecycle and
account-deletion behavior otherwise remain unchanged; this feature does not add
a gateway-wide deletion workflow. Gadget deletion and developer organization
membership are not part of this version.
