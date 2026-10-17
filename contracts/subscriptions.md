# Plans and subscriptions

Every account is on the **Free** plan until a store subscription bound to it
grants **Pro**. The server is the only judge of the plan. Clients read it from
`GET /api/v1/profile` and never decide an entitlement from the store on their
own; the store is how a client *proves* a purchase to the server.

| | Free | Pro |
| --- | --- | --- |
| Model mode | Balanced | Balanced or Power ([model modes](model-modes.md)) |
| Rewind length | 1 hour | 1, 2, 3 or 8 hours ([Rewind sessions](echo-sessions.md)) |
| Price | — | Impo Pro, USD 19.99 a month, auto-renewing; each store supplies local pricing |

Pro is one product: the App Store auto-renewable subscription
`ai.impo.pro.monthly` in subscription group "Impo Pro" (App Store Connect
group 22483020, subscription 6823380547). There is no trial, no introductory
offer and no second tier. Google Play uses the same product ID, package
`ai.impo.android`, and the auto-renewing `monthly` base plan. Both stores grant
the same account-level Pro plan on every client. Web and Desktop consume the
account plan. A subscriber sees their status instead of another purchase button;
renewal and cancellation remain with the original store. The account is the
Impo account, not an Apple ID or Google account.

## The profile

`AccountProfile` carries the plan:

```json
{ "accountId": "7f3c…", "mode": "Power", "plan": { "tier": "pro", "since": "2026-10-15T23:10:00.000Z", "expiresAt": "2026-11-15T23:10:00.000Z", "willRenew": true, "store": "apple", "environment": "Production" }, … }
```

- `plan.tier` is `free` or `pro`. A Free plan is exactly `{"tier":"free"}`.
- `store` is `apple` or `google`. Manage subscriptions in that store.
- `since` is when the account first became Pro on its current subscription.
- `expiresAt` is when the current paid period, including any billing grace
  period, ends. `willRenew` is false once the user turned renewal off; the plan
  stays Pro until `expiresAt`. `environment` is `Sandbox` for TestFlight,
  App Review and Google Play license-test purchases.
- `mode` is the **effective** mode: the stored preference while the plan allows
  it, otherwise `Balanced`. The preference itself is kept, so a renewed
  subscription restores Power without asking again.
- `accountId` is the account's own id. The iPhone app passes it as the App
  Store `appAccountToken` at purchase, so a notification about a subscription
  the server has never seen can still find its account.

## Gates

Only two things are gated, and both are gated on the server at the moment of
use, never at launch or sign-in:

- `PATCH /profile {"mode":"Power"}` on a Free account → **402
  `subscription_required`**. Balanced and every other profile field stay open.
  Chat, Tasks, scheduled runs and Brief read the effective mode, so a lapsed
  Power preference runs as Balanced without an error.
- `POST /listening/sessions` for a **new** session whose `plannedEndAt -
  startedAt` exceeds one hour plus a minute of clock slack, on a Free account →
  **402 `subscription_required`**. Every source (`phone`, `watch`, `network`) is
  judged the same. A repeat registration (the iPhone's manifest on stop) is not
  judged: a session allowed when it started stays allowed.

`402` is not retryable. The client that receives it shows the plan, not an
error: on iPhone and Android the contextual paywall, and on other clients the plan status.

## Proving a purchase

`POST /api/v1/subscription/apple` `{"signedTransaction": "<JWS>"}` → 200
`{"plan": Plan}`. The body is the `jwsRepresentation` of a StoreKit 2
`Transaction`. The iPhone app posts it after a purchase, after a restore, and
at launch whenever StoreKit holds a current entitlement the profile does not
show. The server verifies the JWS itself: the `x5c` chain must end at Apple
Root CA - G3, the leaf must carry Apple's in-app purchase signing extension,
and the ES256 signature must match. No App Store Server API key is involved.

The transaction's `originalTransactionId` is the subscription's identity and is
bound to the posting account. Rejections: 401 `invalid_signature`; 403
`wrong_app` (another bundle id); 400 `unknown_product` (not an Impo plan); 409
`subscription_owned_elsewhere` when another account already holds that
subscription or the `appAccountToken` names another account. A payload signed
earlier than what is stored never overwrites it; the call is idempotent.

## Google Play purchases

`GET /api/v1/subscription/google` returns `{available, accountId, plan}`. Android
checks this immediately before a purchase and refuses another purchase if the
account is already Pro or billing is unavailable. `accountId` is the server's
opaque random account UUID, never an email or the identity provider's subject;
Android passes it as `obfuscatedAccountId` so a notification can bind a purchase
even before the app posts it.

`POST /api/v1/subscription/google` accepts only `{purchaseToken}` and returns
`{plan}`. The server calls `purchases.subscriptionsv2.get` for the fixed package,
checks the product and base plan, and checks the stored account, the store's
account identifier and any linked previous purchase. Another account gets 409
`subscription_owned_elsewhere`. Only Play's ACTIVE, IN_GRACE_PERIOD and CANCELED
states grant access until their expiry. Pending, paused, on-hold and expired
purchases grant nothing. A future unknown state fails closed with a retryable 503.

After the database commit the server acknowledges an unacknowledged purchase
through Play. Failure returns 503 so a restore or notification retries it. Android
queries current purchases at foreground return and restores incomplete
verification without another charge. Pending purchases show waiting for approval;
suspended purchases lead to Google Play management. Canceling the purchase sheet
is quiet. Signing out closes BillingClient and fences every pending completion.

`POST /google/notifications` receives Pub/Sub push messages. Its OIDC token must
have the configured audience and verified service-account email. The body is
never trusted as an entitlement: each event reads the latest Play API state.
Reads and writes serialize per purchase token. Replaced tokens are permanently
retired, including tokens that had not previously reached Impo. Unknown products,
long-expired tokens and deleted accounts are acknowledged without a grant.

Google rows use `google:<SHA-256 purchase token>` as their identity. Raw tokens
are neither stored nor logged. `superseded_by` prevents a replaced subscription
from granting access again. Either store can grant Pro independently; a Google
refund cannot remove a still-valid Apple subscription. This is synchronous
request handling, like Apple notifications, with no background queue or workflow.

Server configuration and Play Console setup are in
the server guide. A signed bundle
and active product configuration do not prove a completed Play test purchase.

## Store notifications

`POST /apple/notifications` (no account session; outside `/api/v1`) receives
App Store Server Notifications V2 `{"signedPayload": "<JWS>"}`. The envelope,
the inner `signedTransactionInfo` and `signedRenewalInfo` are each verified the
same way. The server applies what it can and answers 200 `{"received":true}`:
renewals extend `expiresAt`; `autoRenewStatus` sets `willRenew`;
`gracePeriodExpiresDate` extends access past `expiresAt`; a `revocationDate`
(refund, family revocation) ends the plan at once. An unknown subscription is
bound through `appAccountToken` or ignored. `TEST` and other envelopes without
a transaction are acknowledged. The URL to configure in App Store Connect
(App Information → App Store Server Notifications, production and sandbox) is
`https://api.impo.ai/apple/notifications`.

## Storage

`subscriptions` holds one row per `original_transaction_id`: account, product,
environment, `expires_at`, `grace_expires_at`, `active_until`
(= greatest of the two), `revoked_at`, `auto_renew`, and the signing times of
the last transaction and renewal payloads as ordering guards. The plan is
computed at read time from `active_until` and `revoked_at`; nothing scans for
expiry and no workflow is involved. Deploy the additive table with
`npm run db:push`.

## The gadget offer

Impo's hardware has not launched (target: the end of 2026), so a new account has
no gadgets. The Gadgets tab shows an introduction instead of an empty list: the
hardware concepts from the homepage and one offer, **keep Impo Pro for six
months and a gadget is yours when Gadgets launch**. The offer is the Gadgets
tab's only call to action for a Free account; for a Pro account the tab shows
the months so far from `plan.since` and keeps "Set up a gadget" for devices
already in hand.

The server does not yet decide eligibility. When Gadgets launch, six months of
paid Pro are read from the `subscriptions` rows (their paid periods, not the
calendar time since `since`), and the claim flow is specified then. Nothing in
the app promises a date beyond "when Gadgets launch".

## Restraint

The paywall is never shown at launch, at onboarding or on a schedule. It
appears only when a Free user reaches for a Pro thing: choosing Power in
Settings → Mode, choosing a Rewind length over an hour, the gadget offer in the
Gadgets tab, or opening the Plan row in Settings. Each shows what Pro adds, the store price and renewal period, Terms, Privacy,
Restore purchases, and nothing else. Free and Pro badges remain quiet account
status indicators. Android includes the same gadget introduction and offer as iOS.

Validation: `npm run test:subscriptions` (gates, transactions, notifications,
ownership, lapse and revocation on an isolated database) and the JWS unit test
in `npm run test:server`. Production evidence is a real Sandbox purchase from
TestFlight reaching `/api/v1/subscription/apple` and the account's profile
turning `pro`.
