# Gadget products, identity and manifests

Everything the agent is told about a gadget comes from the Impo platform. A
gadget's firmware says only **who it is** and **what it can execute**.

- A **product** is a kind of gadget: an ID, a name and an owner (the Impo
  account that created it on the developer platform). Any signed-in developer
  can create products. A product ID is also called a model ID.
- A product has **manifests**, a structured description of the gadget (below),
  per channel (`dev` or `production`) and lowest firmware version.
- A gadget is **bound** to a product in one of two ways:
  - **Official**: a factory unit with a per-unit key in eFuse proves its
    identity on every connection (Unit keys, below). The product owner creates
    the unit's batch and registers the unit.
  - **Custom**: the firmware declares a `product_id`. The binding holds only
    when the product's owner is the account the gadget is paired to. Nothing
    is proven; a person can bind their own gadgets to their own products.
- A gadget that declares no product, an unknown product or another account's
  product is **not set up**. It connects and its commands work, but the agent
  gets no instructions or event meanings for it.

Firmware does not send instructions or event descriptions. The gateway ignores
`instructions` and the descriptions in `events` if an older firmware still
sends them.

## The manifest

A manifest is a structure the developer fills in. The agent's instructions are
derived from it; developers never write the derived text directly.

```text
Manifest = {
  revision:     integer            // increments on every save in that channel
  minFirmware:  string             // dot-separated integers, e.g. "1.2.0"
  systemPrompt: string             // what the gadget is and how the agent should use it; ≤ 4,000 characters
  commands:     Command[]          // ≤ 64
  events:       Event[]            // ≤ 32
  instructions: string             // derived by the server; read-only
}
Command = { name, description, parameters: Schema }
Event   = { name, description, data: Schema | null }
```

- `name`: a command is `a-z` segments joined by dots, such as `display.draw_text`
  (`^[a-z][a-z0-9_]*(\.[a-z0-9_]+){0,3}$`); an event is `^[a-z_]{1,32}$`.
  Names are unique within their list.
- `description`: 1–500 characters for a command, 1–200 for an event.
- `Schema` is JSON Schema (a subset, below). A command's `parameters` is an
  object schema; use `{"type":"object","properties":{}}` for none.
- The **instructions** are the system prompt followed by one line per command
  (`- name: description`). Events are listed separately by the gateway when it
  opens the gadget's conversation.

### Schema subset

Keywords: `type` (`object`, `string`, `number`, `integer`, `boolean`,
`array`), `description`, `properties`, `required`, `additionalProperties`
(`false` only), `items`, `enum`, `minimum`, `maximum`, `minLength`,
`maxLength`, `minItems`, `maxItems`, `default`. Nesting depth ≤ 4. One schema
is ≤ 8 KiB as JSON. Any other keyword is refused on save.

### Validation against the firmware

The firmware's `link.register` still lists the commands it implements
(`commands_v2`). For a bound gadget:

- Every command in the manifest must be registered by the firmware; otherwise
  the registration of an official gadget is refused (`manifest_mismatch`) and a
  custom gadget is treated as not set up (`reason: "manifest_mismatch"`).
- The agent sees the manifest's commands only, with their parameter schemas.
  Commands the firmware registers but the manifest omits are not offered.
- `impo_gadget_command` checks parameters against the command's schema before
  invoking; a mismatch fails with `invalid_params` and is not sent.

For a gadget that is not set up, the agent sees the firmware's commands with
parameter schemas built from the firmware's `required` and `optional` specs.

## Unit keys (attestation v1)

All values are bytes. `‖` is concatenation. HMAC is HMAC-SHA256. Labels are
ASCII followed by one 0x00 byte.

```text
unit_id    = the chip's factory MAC, 12 lowercase hex digits ("70af096dc5a8")
batch_key  = HMAC(root,       "impo-gadget/batch/v1"  ‖ 0x00 ‖ batch_id)
device_key = HMAC(batch_key,  "impo-gadget/device/v1" ‖ 0x00 ‖ unit_id)
attest     = HMAC(device_key, "impo-gadget/attest/v1" ‖ 0x00 ‖ h)
```

- `root`: 32 random bytes per environment (`GADGET_ATTEST_ROOT_DEV`,
  `GADGET_ATTEST_ROOT_PRODUCTION`, base64url). Only the API holds them.
- `device_key` is in eFuse `BLOCK_KEY5`, purpose `HMAC_UP`
  (`espefuse burn-key BLOCK_KEY5 <key file> HMAC_UP`).
- `h` is the 32-byte Noise handshake hash of the current session.

## Registration

`link.register` carries, besides the commands:

```text
unit_id:    string   12 lowercase hex digits   official units only
attest:     string   base64url (no padding)    official units only
product_id: string   ^[a-z0-9-]{2,40}$         custom gadgets only
```

The gateway sends both kinds to the API and stores the result:

| Registration | Result |
| --- | --- |
| Neither | Not set up. The API is not asked. |
| `attest` | Official if the API accepts it; otherwise refused with the API's error code. Never treated as custom. |
| `product_id` | Custom and bound if the API says so; otherwise not set up with a reason. Never refused for this. |

A refused registration is final for that session (fail fast).

## API: gateway routes

Both are called only by the gateway, with its service token and
`X-Impo-Gadget-Subject: <account subject>`.

`POST /api/v1/gadgets/registrations`

```text
request  { nodeId, firmwareVersion, unitId?, handshakeHash?, attest?, productId? }
200      { binding: Binding | null, manifest: Manifest | null, reason?: string }
Binding  = { origin: "official" | "custom", product: {id, name}, environment: "dev" | "production", unitId: string | null }
```

- With `attest` (and `unitId`, `handshakeHash`): 403 `attestation_failed`
  (unknown unit or bad proof, answered alike), 403 `unit_revoked`, 409
  `manifest_missing` (no manifest in the unit's channel covers this firmware).
  On success the API records the unit's account subject, node ID, firmware
  version and time.
- With `productId`: always 200. `binding` is null and `reason` is
  `unknown_product` or `not_owner` when it does not bind. A bound custom
  gadget reads the `dev` channel; `manifest` is null (`reason: "no_manifest"`)
  until the owner saves one.

`POST /api/v1/gadgets/manifests/current`

```text
request  { nodeId, firmwareVersion, productId, unitId? }
200      { binding, manifest, reason? }      same shapes as above
```

Re-reads the current manifest for a gadget the gateway already bound, after a
change. For an official unit the unit must last have attested on this
account and not be revoked; otherwise `binding` is null (`reason:
"unit_not_bound"`).

### Choosing a manifest

Among the product's manifests in the channel, the API picks the one with the
highest `minFirmware` not above `firmwareVersion`. Versions compare as
dot-separated integers; a missing part is 0. A version that does not parse
matches only `minFirmware` `0`.

## Gateway: refreshing a product

`POST /admin/vms/:vm_id/products/:product_id/refresh` (admin token): for
every gadget on the route bound to that product, ask
`/gadgets/manifests/current` again and apply the answer. If its instructions
changed and it has a standing task, post a `[Gadget update]` to it. Returns
`{gadgets, updated}`.

## Developer API

Signed-in sessions only, under `/api/v1/developers`. A developer profile is
required to create. Every route acts only on products the signed-in account
owns; another account's product answers 404. The developer portal calls a
product a *gadget*: one entry per kind of gadget, with its manifests, its
official units, and the keys and connections for setup without the Impo app
(`contracts/developers.md`).

| Method and path | Request | Success |
| --- | --- | --- |
| `GET /gadget-products` | — | 200 `{products: ProductSummary[]}` |
| `POST /gadget-products` | `{id, name, description?}` | 201 `Product` |
| `GET /gadget-products/:id` | — | 200 `Product` |
| `PATCH /gadget-products/:id` | `{name?, description?}` | 200 `Product` |
| `POST /gadget-products/:id/manifests/preview` | `ManifestInput` | 200 `{instructions}` |
| `PUT /gadget-products/:id/manifests/dev` | `ManifestInput` | 200 `{manifest, delivery}` |
| `POST /gadget-products/:id/manifests/publish` | `{minFirmware}` | 200 `{manifest, delivery}` |
| `POST /gadget-products/:id/batches` | `{id, environment}` | 201 `{batch, batchKey}` |
| `POST /gadget-products/:id/units` | `{unitId, batchId}` | 201 `Unit` |
| `POST /gadget-products/:id/units/:unitId/revoke` | — | 200 `Unit` |

```text
ManifestInput  = { minFirmware, systemPrompt, commands, events }
ProductSummary = { id, name, description, createdAt, activeKeys,
                   devManifests, productionManifests, units,                        // counts
                   devRevision, productionRevision }      // highest revision per channel, or null
Product        = { id, name, description, createdAt,
                   manifests: { dev: Manifest[], production: Manifest[] },
                   batches: { id, environment, createdAt, revokedAt, units: Unit[] }[] }
Unit           = { unitId, batchId, environment, createdAt, revokedAt,
                   accountSubject, nodeId, firmwareVersion, attestedAt }
delivery       = { routes, updated, failed }
```

- Product IDs are 2–40 characters of `a-z`, `0-9` and `-`, unique across
  Impo and never changed; 409 `conflict` when taken. `name` is 1–80
  characters; `description` (≤500, default empty) is what a person sees when
  approving a connection code. Creating again with the same fields is
  idempotent. Batch IDs are 2–60 of `a-z`, `0-9`, `.`
  and `-`, unique across Impo.
- `batchKey` (base64url) is returned only at creation.
- Saving a dev manifest increments its revision and refreshes, once each, the
  owner's route (custom gadgets and dev units on it) and every route where a
  dev unit of the product last attested. Publishing copies the dev manifest
  for that `minFirmware` to production and refreshes every route with a
  production unit. `failed` counts routes the gateway did not accept; a
  gadget that missed it reads the current manifest on its next connection.
- Revoking a unit takes effect on its next connection.

## Client API

`Gadget` (`contracts/client-protocol.md`):

```text
origin:      "official" | "custom"
product:     {id, name} | null           the bound product; null when not set up
environment: "dev" | "production" | null
```

Labels:

| Gadget | Label |
| --- | --- |
| Official production unit | `<product> · Official` |
| Official dev unit | `<product> · Official · Dev` |
| Custom, bound | `<product> · Custom` |
| Not set up (custom, no product) | `Custom · Not set up` |
