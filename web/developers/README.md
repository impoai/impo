# Impo Developers

An independent React application at `/developers/`, with its own entry point,
router, Vite configuration, build output, and API namespace. It shares the Impo
Clerk identity and Manus/Astryx design tokens, but does not import the product
application shell, conversation state, or client services.

Users sign in with their existing Impo account. Before creating gadgets or
keys, they choose Individual or Company and enter a name, contact email, intended
use, and optional website. Registration takes effect immediately. Users can edit
their profile later. Gadget users only need to sign in and approve setup.

The navigation is Docs · Gadgets · Profile · Connections. Gadgets
(`/developers/gadgets`, created at `/developers/gadgets/new` with a permanent
Gadget ID, a name and an optional description people see when they approve a
connection code) has one entry per kind of gadget. Each gadget has four tabs:
Manifest (`/gadgets/:id`: dev and production manifests and publishing), Edit
manifest (`/gadgets/:id/manifest`, optionally `?firmware=1.2.0` or `?new=1`),
Keys & connections (`/gadgets/:id/keys`: one-time API keys, connection
diagnostics and revocation, recent activity; only for setup without the Impo
app) and Official units (`/gadgets/:id/units`: batches, whose key is shown once,
and unit registration and revocation). Its client-side checks are in
`src/gadget-manifest.ts`; the API and binding rules are in
[the gadget identity contract](../../contracts/gadget-identity.md). Public pages document the enrollment
API and provide a Python setup helper and a virtual lamp using the separate
[Gadget SDK](https://github.com/impoai/impo-gadget-sdk). Original downloadable
examples have their own MIT license, like the platform.

## Local development

Run root workspace commands:

```sh
npm ci
npm --workspace @impo/web run theme
npm run dev:developers:fixture
# In another terminal:
VITE_IMPO_DEVELOPER_FIXTURE=1 IMPO_DEVELOPER_API_ORIGIN=http://127.0.0.1:3042 npm run dev:developers
```

Open `http://127.0.0.1:5182/developers/`.
Set `DEVELOPER_FIXTURE_PORT` to run it on a port other than 3042. The fixture owns an isolated temporary
PostgreSQL cluster and Temporal server. It signs the browser into the local Alice
test account. The default test gateway supplies deterministic credentials and
offline diagnostics. The browser fixture is gated on Vite development mode and
localhost, and is eliminated from production builds.

For actual SDK connectivity, first start the local gateway:

```sh
npm exec -- wrangler dev --cwd server/gadget-gateway --local --port 8799 \
  --local-upstream 127.0.0.1:8799 \
  --var TOKEN_SECRET:local-developer-test-signing-secret-000000000000000000 \
  --var ADMIN_TOKEN:local-developer-test-admin \
  --var IMPO_API_URL:http://127.0.0.1:3042
DEVELOPER_TEST_GATEWAY=http://127.0.0.1:8799 npm run dev:developers:fixture
```

Use the browser to register, create a gadget and generate a key in its Keys &
connections tab. Run
`impo_connect.py --api http://127.0.0.1:3042/api/v1/developers` and approve its
link. The local gateway can register and invoke SDK commands; this fixture does
not call a remote model. Use the existing gateway integration environment for
full agent turns.

## Verification and builds

```sh
npm run typecheck
npm run typecheck:developers
npm run test:web          # includes web/developers/test/*.test.ts
npm run test:developers
npm run test:developers:examples
npm run test:gadget-gateway
npm run test:server
npm run test:android:downloads
npm run build:developers
```

`build:developers` creates `web/developers/dist` and stages `site/developers`.
`build:web` includes this independent build when preparing the combined Pages
deployment. `/developers/*` deep links use the developer entry, while examples
download as files. No build command publishes or modifies a production database.

Deployment order: apply the Drizzle schema, deploy gateway version 9 or later,
deploy the API, then publish the portal assets and Pages routing together. The
API needs the existing `GADGET_GATEWAY_URL` and `GADGET_GATEWAY_ADMIN_TOKEN`, plus
`DEVELOPER_PORTAL_URL` (defaults to `https://impo.ai/developers/`). The browser uses
the same public Clerk key as the web app; `VITE_CLERK_PUBLISHABLE_KEY` can override
it. No gateway or provider secret belongs in a browser build.

See [the API contract](../../contracts/developers.md). Shared browser support is
documented in [the web guide](../README.md). Local browser/SDK validation does not
replace a deployed Clerk session, production account, or physical gadget check.
