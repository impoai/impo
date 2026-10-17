# Impo Web

The final slogan **A proactive agent, always around you.** was published on
2026-10-16 from `1c88f47` as Pages deployment `715e7e0d-3e4b-45d7-9c69-ac6ac10332ad`.
Fourteen rendered preflight cases and six live login/homepage cases passed across
light/dark and wide/narrow layouts. All 325 published asset hashes matched,
including 309 retained compatibility assets. The original supporting copy remains.
Receipts: `.local/mac-computer-access-20261016/web-production-verification.json`.

## Steering an active reply

Main Chat and existing conversations accept new text or voice instructions while
a reply runs. Sending interrupts the older reply and retains its context.
Unconfirmed messages retain their original request ID for safe retry. See the
[steering contract](../contracts/steering.md) for cancellation, ownership and recovery behavior.


The React 19 / TypeScript client lives at **https://impo.ai/app/**. It uses Meta
Astryx components with Impo's Manus light/dark theme, Clerk authentication,
and the same authenticated client protocol as iOS and Android. The existing
marketing homepage remains in `site/`.

## Appearance and loading

Settings → Appearance offers three choice chips: System (default), Light and
Dark. The choice is saved in this browser, applies before sign-in, and follows
OS changes while in System mode. Other signed-in tabs receive preference
changes through browser storage events.

Settings is a full page: an index of rows (account, Your Impo, Preferences,
Apps, About) and one sub-page per panel at `/settings#<panel>`. Back from a
panel opened in the index returns there; a panel opened directly (a link, a
reload or the native Settings command) goes back to the index. Agent and Today forms keep unsaved
edits while the page stays open and retain their explicit Save buttons. Computer
access appears only in Desktop.

Page loading and chat waiting states use the original Impo mark: its dot floats
up while the body moves slightly down in a 1.8-second cycle. The fixed layout
avoids shifting text; `prefers-reduced-motion` keeps the mark still.

Web and Desktop follow the October component study
(`docs/design/component-study/`, Desktop frames), the same study iOS uses: a
warm paper canvas, opaque reading surfaces, a forest accent, capsule actions
and floating glass for Start Rewind. The sidebar is 205px with the main pages,
a Your space group, Start Rewind and the account's Settings row. Every page
has a 64px top bar (menu or back, centred title, settings) and a 760px column
with an eyebrow, a 36px title and study rows. The composer is one bordered
surface (24px corners, 116px empty height): the input on top, attach and
microphone on the left and a round send button on the right. Controls are at
least 44px. Regenerate both Astryx themes with
`npm --workspace @impo/web run theme`. The study's Desktop context column is
not built. These styles also ship in Desktop because it uses the same renderer.

Main Chat and task conversations open with the latest 50 messages. Scrolling up
loads earlier pages on demand, with an explicit load/retry button. The virtual
message list is adapted from Rebyte's segmented chat view: it mounts nearby rows,
preserves the visible message when prepending history, and follows live replies
only while the reader stays at the bottom. A latest-messages button returns there.
Periodic recovery fetches new messages and unfinished replies without downloading
all earlier history again. See `src/chat-message-list/README.md` for provenance.

Main Chat, conversations and Gadgets group messages by the device's local day:
Today, Yesterday, or an English date such as Oct 14, 2026. Unknown timestamps add
no separator. Labels refresh at midnight and on return to the app; older history
keeps the visible message body in place. See the shared
[day separator contract](../contracts/chat-day-separators.md).

The focused Electron acceptance test uses the day-history fixture on port 3050
and Vite on 5189 by default: `npm --workspace @impo/desktop run test:chat-days`.
Override `IMPO_DESKTOP_DEV_URL` and `IMPO_DESKTOP_API_ORIGIN` for other local ports.

## Navigation

The shared Web/Desktop sidebar keeps five daily destinations: Main Chat, Today,
Gadgets, Rewind and Conversations. A single Settings control sits at the bottom.
Settings → Tools opens Connections, Triggers, the server-enabled Browser and the
rows a deployment adds in `web/src/extensions.tsx`. Existing page URLs and deep links still work.
Settings → General → Apps contains phone downloads and the Desktop restart-to-update
action when an update is ready. Narrow layouts expose Settings from More; the
four icon-only bottom destinations are unchanged.

## Personal browser

Browser cards in conversations and **Settings → Tools → Browser** (shown when the
server enables it) open the user's persistent browser in a dialog. The dialog
embeds Browserbase Live View, supports Take control, Done, Stop and committed text
input, and detaches when it closes. Desktop uses the same code. See the
design.

## Mobile downloads

**Settings → General → Apps → Impo on your phone** opens an Astryx dialog, with separate
iPhone and Android QR codes and clickable download links. iPhone uses the current
public TestFlight invitation; no App Store release is published yet. Android
uses the permanent `https://impo.ai/android.apk` download. Both codes are bundled
SVGs generated locally, with a white quiet zone for scanning in either theme.
After changing a destination in `MobileDownloadDialog.tsx`, update and run
`swift scripts/generate-mobile-download-qr.swift web/public/assets` from the
repository root on macOS. Independently decode both rendered codes before release.

Opening the download dialog temporarily hides Settings while keeping its forms
mounted. Escape and Close return to Settings with the invoking control focused;
unsaved Settings edits and the original conversation draft remain intact.
Navigation and account changes dismiss the dialog. The native Settings command
returns to Settings without stacked overlays. Desktop opens fallback links
through its existing validated native bridge and shows a recoverable browser
launch error. Browser links retain normal HTTPS navigation.

## Development

Run commands from the repository root with Node 22 or newer:

```sh
npm ci
npm run dev:web
npm run typecheck:web
npm run test:web
npm run build:web
```

Vite serves `http://127.0.0.1:5178/app/`. The default development proxy targets
the deployed Impo API. The public production Clerk key is not a secret, but
Clerk production authentication requires the approved production domain. Use a
Clerk development instance and its corresponding backend for local real-account
testing; put `VITE_CLERK_PUBLISHABLE_KEY` in untracked `web/.env.local`.

For isolated UI work, run these in separate terminals:

```sh
npm run dev:web:fixture
IMPO_WEB_API_ORIGIN=http://127.0.0.1:3041 VITE_IMPO_FIXTURE=1 npm run dev:web
```

This reuses the native HTTP/SSE fixture and explicitly labels its synthetic data.
The fixture identity is compiled out of production builds and additionally
requires a loopback hostname. The account security button switches between its
two isolated accounts. No provider credentials are involved.

Add `-- --generated-ui` to the fixture command to include interactive cards and
an offline tap game in main Chat, task history and streamed replies.

With the fixture and Vite running, exercise the shared voice recovery UI through
Electron's real preload bridge:

```sh
IMPO_DESKTOP_DEV_URL=http://127.0.0.1:5178/app/ IMPO_DESKTOP_API_ORIGIN=http://127.0.0.1:3041 npm --workspace @impo/desktop run test:voice
```

The focused test defaults to Vite 5189 and fixture 3047 when those overrides are
omitted. It uses an isolated profile, synthetic audio and test-local settings IPC;
it does not request microphone access or change system settings. Physical audio
and OS permission acceptance require separate validation.

## Implemented surfaces

| Surface | Web behavior |
| --- | --- |
| Authentication | Clerk sign-in/sign-up, account security, sign-out, server-backed onboarding |
| Chat | Streaming Markdown, GFM tables, mathematics, history recovery, stop, copy and editable drafts |
| Interactive cards | Shared A2UI v0.9 forms, controls and offline HTML games in Chat and tasks; button actions return edited values through ordinary messages |
| Files and voice | Up to eight signed uploads, owned file downloads, short foreground dictation with an editable transcript |
| Shopping | Owned product selections, fresh product details and merchant links; browsing only |
| Today | Persistent action lists, task handoff, ready updates, connection suggestions, history/date filters, source inspection, feedback, deletion and browser print/PDF |
| Conversations and Triggers | Create, follow up, recover and stop conversations; one-time/daily/weekly triggers and run history |
| Gadgets | Account-owned gadget list, connection and device details, shared gadget conversations, renaming and removal; pairing stays on iPhone |
| Rewind | Notes (default), Rewinds and About you; note sources, transcript review and personal-memory categories. Inside the Desktop app, Notes also starts and stops a Rewind recorded on that Mac |
| Connections | Server-owned connector discovery, OAuth popup, status reconciliation and disconnect |
| Settings | Agent name/avatar/mode, Today preferences, phone notification categories and account deletion |

Today also displays `Your Rewind is ready` after summary completion. Its
`open_rewind` action opens `/rewind?note=<sessionId>` after the server rechecks
ownership and readiness. The same route works in Desktop. These completion posts
can be deleted; suggestion snooze controls apply only to generated suggestions.
All published Today posts use the existing Today notification setting. Turning it
off suppresses phone alerts while keeping posts visible; re-enabling does not
backfill earlier alerts.

Bound gadget conversations appear under Gadgets, separate from the Conversations
list. This uses each gadget's task binding, not its name or message text. Ordinary
conversation titles display at most two lines; opening a conversation preserves
the complete message history.

Browser dictation requires HTTPS, an explicit microphone grant and a supported
MediaRecorder format. It stops after two minutes or the upload size limit. The
active composer fades upward from blue in both appearances, with a white
Listening label and stop control. Clicking again finishes transcription into
the editable draft; it does not send the message. The browser does not record
Rewind (the Desktop app does, from the Mac's own audio and
microphone; see `desktop/README.md`) or execute native Health, contacts, calendar,
location or camera tools. Those remain on registered phones. Browser push is not
implemented; notification preferences explicitly describe phone delivery.

If microphone access is blocked, Chat keeps the draft and explains how to allow
this site's microphone permission and the browser's system permission. Desktop
offers **Open Settings** when its native bridge supports that action; it opens
the microphone privacy pane for **Impo**, separate from the Rewind helper.
Missing microphones, unavailable devices and unsupported recording formats have
distinct guidance. Returning from settings rechecks permission without starting
a recording. Click the microphone or **Try microphone again** to record.
Permission requests allow Cancel or Escape and time out after 30 seconds.
Transcription requests time out after 60 seconds and unlock the preserved draft.
Repeated clicks cannot start concurrent captures, and leaving the conversation
closes the microphone and discards late capture or transcription results.

## Protocol and ownership

See [the Web protocol guide](../contracts/web-client.md). Query caches and API
clients are scoped to the Clerk user and session. Sign-out aborts requests and
uploads, clears the query cache and removes only that account's browser drafts
and pending message commands. No provider tokens or Clerk bearer tokens are
persisted by the client.

An outbox command is saved before sending. A lost acceptance response is retried
with the original body and `clientMessageId`, including its uploaded file IDs.
Leaving Chat aborts the subscription, not the server run. History and active
submissions restore it on return; stream replay replaces text by message ID.

While a reply runs, one activity line under the message updates in place:
the step in progress, else the latest step, else "Writing…" or "Thinking…".
Streamed steps never stack and the line disappears when the reply finishes,
matching the iOS activity summary.

The Rewind note reader matches the iOS reader: People lets the reader name each
session voice from the account's saved names (`PATCH
/listening/sessions/:id/speaker-names`), the Transcript view shows the full
conversation with speaker labels and time offsets, failed transcription can
be retried, Conversations lists the chats started from the note, and "Ask
about this note…" opens a new Conversation bound to the note; the question
is saved in the account outbox before sending and retried when the note is
reopened. A session still being transcribed or summarized shows its status
and is re-read every ten seconds.

The identity row above a reply shows the agent avatar chosen in Settings,
the same way Settings and the mobile header do; the Impo mark remains the
fallback when no avatar is chosen or the choice is a device-local photo, and
the loading indicator keeps the brand artwork.

Finished messages of every opened conversation are kept in the browser's
IndexedDB under the [conversation cache contract](../contracts/conversation-cache.md),
shared with iOS and Android. A conversation opens from the cache without a
loading state and reads only newer messages from the server; older pages come
from the cache when the device has them. One `ConversationController` per
conversation outlives route changes within a signed-in session, so returning to
Main Chat does not refetch or lose a reply still streaming. Sign-out removes the
cache. Reads and writes that fail (private mode, quota) fall back to the server.

The SSE parser validates ordered text/tool events, UTF-8 framing, submission
identity and the final `finish` plus `[DONE]`. Truncated streams reconcile with
history. It never interprets a transport close as successful execution.

Completed `impo_publish_ui` results render the same `impo.mobile.v1` catalog as
the native apps. The React renderer validates a bounded component tree and uses
Astryx form controls; it does not load the native AGenUI SDK or apply native
styles. Cards appear as soon as their tool result arrives and survive history
replay without sending another action. Unsupported documents retain their summary.
Button actions use the existing account-scoped outbox, preserve composer drafts
and attachments, and remain disabled while the conversation is busy.

HTML games run in nested opaque-origin iframes. The trusted outer frame restricts
game navigation; CSP and sandbox rules block external requests, account/storage
access, popups, forms and host navigation. There is no game-to-host message bridge.
Games must bundle scripts/assets inline and supply responsive touch controls.
Unsent form/game state is local to a mounted card: reload, navigation or history
virtualization can reset it, as can an HTML theme change. See the
[generated UI contract](../contracts/generated-ui.md).

## Design and components

Astryx's settings-dialog and ai-chat templates supply the current frames.
`AppShell`, `Layout`, stacks, `ChatComposer`, `ChatComposerInput`,
buttons, text fields, selectors, checkboxes, switches, date/time fields and dialogs
provide the interactive primitives. All visible controls use Astryx; the direct
native file input is hidden behind the attachment button. Do not recreate native
selects or add global CSS that overrides component internals. Keep ordinary
resets in the reset layer and use the theme's shared tokens for responsive sizes.
Impo's theme source is `src/theme.ts`; compiled theme artifacts are committed in
`src/generated/`. Regenerate with:

```sh
npm run astryx -- theme build src/theme.ts --out src/generated/impo.css
```

Desktop uses a persistent navigation column. Narrow screens use accessible,
icon-only Main Chat/Today/Gadgets/Rewind navigation with the remaining destinations in
the menu. File attachment and voice controls remain inside the composer.
Today keeps the existing `/feed` route and settings links. Gadget connection
labels use a green status token for Connected; offline, incomplete and unknown
connections stay neutral in the list, conversation header and device details.
Chat headings, Settings and the mobile header use the account profile's agent name and
selected avatar. Successful profile saves update the shared cache immediately;
foreground refreshes pick up changes from other clients. Missing profile fields
use a neutral placeholder instead of inventing a name or avatar.
The supplied ChatGPT mobile screenshot guides conversation spacing: replies use
an uninterrupted reading column without avatar indentation, with 16-pixel mobile
page insets, 17-pixel body text, 24-pixel paragraph gaps and larger heading gaps.
User messages retain literal text in muted rounded bubbles. Desktop reading width
is capped at 800 pixels. Local-calendar day separators and accessible copy actions
remain available. User actions appear on hover or keyboard focus on desktop;
narrow screens and touch devices keep 44-pixel targets visible. Response copy
remains visible, with its timestamp shown on hover/focus. The mobile main chat has
one profile header and an inline composer; attachment previews, recording status
and multiline drafts expand it. Long task headings are limited to two lines;
their full title remains accessible. Agent
responses have language-labelled code blocks with independent copy controls and
scrollable tables. Waiting, reconnecting and stopped replies have explicit states;
streaming text is batched for screen-reader announcements. Recording disables the
editor while keeping Stop recording available. Enter uses the same guarded send
path as the button and clears the draft only after acceptance. A busy reply,
validation failure or failed admission does not consume the draft. Shift+Enter
adds a line; an IME candidate-confirmation Enter does not submit.
The six built-in avatars are shared across clients; iOS custom photos remain
device-local because the profile protocol does not transfer photo bytes.

Narrow screens and coarse pointers use a 44-pixel default control height through
Astryx's shared size tokens; desktop controls retain Astryx's compact sizing. Shared
dialog bodies scroll independently; schedule actions and merchant links remain
visible in their footers. The UI release pass covers 320, 390, 768 and 1440 CSS
pixel viewports, including form validation, focus and narrow-screen dialogs.

## Deployment

`npm run build:web` typechecks/builds the app and stages it in ignored `site/app/`.
Existing hashed assets remain available for tabs open across deployments.
`npm run deploy:web` publishes the combined website and app to the existing
Cloudflare Pages project. Authentication, ownership, Rebyte execution and worker
coordination remain in the existing server deployment.

The Pages worker serves SPA deep links and proxies `/api/v1/*` to the fixed
`https://api.impo.ai/api/v1/*` origin. It preserves streaming bodies,
forwards an allowlist of protocol headers, omits cookies and disables API caching.
No arbitrary upstream URL is accepted. Download and native release routes remain
owned by their original worker.

Signed S3 PUTs go directly to the server-issued URL. The production transcript
bucket CORS rule in `server/downloads/web-upload-cors.json` allows only
`https://impo.ai`, PUT, and the signed content/checksum headers. It grants no
additional object access and no browser reads of stored audio.

## Validation boundaries

Protocol tests cover byte-split Unicode streams, truncation, duplicate/invalid
ordering, token refresh, account fencing, durable outbox identity, history replay
and safe action URLs. Pages tests cover streaming proxy isolation, origin checks,
deep links and preservation of native download routes. Browser validation covers
the local fixture plus production authentication, account history, product
details and a clearly labeled live task through Rebyte, including a signed S3
attachment read by the agent. Currency/TeX rendering also has regression coverage.
Generated UI acceptance includes existing production cards and a live Power-mode
task that generated all catalog controls, then returned edited text, checkbox and
slider values through an ordinary follow-up message. Local browser probes also
verify game scripts run while fetch, asset loads, storage, popups and external
navigation are blocked.
Browser emulation does not establish physical microphone quality, mobile keyboard
behavior or native background permission behavior. Third-party connector OAuth
has not been independently exercised in the Web release check.

Product icons use the Web Lucide source on all platforms. See `docs/icons.md` and run `npm run icons:check` when changing glyphs.

## Desktop host

`desktop/` embeds this same client in Electron. `DesktopSession` refreshes the
native session and `DesktopSettings` appears only when the isolated preload is
present. Main-chat commands freeze the connected device ID in the outbox; task
commands retain their existing protocol. Ordinary browsers have no native
bridge or computer settings. See [Desktop setup](../desktop/README.md) for build,
permissions, protocol, testing and current release limitations.
Connections uses a browser popup on Web and the system browser through the native
bridge on Desktop. Both use the same server-owned authorization and status refresh.

## Visual system

All product screens follow the Manus design language already used in Rebyte: neutral light/dark surfaces, system typography, black/near-white primary controls and blue links. System appearance remains live; explicit Light and Dark choices stay local to the device. Native permissions and application behavior are unchanged by the visual theme.

## Rewind Notes

Rewind (`/rewind`) has Notes, Rewinds and About you views. Notes is the default.
The former `/echo` and `/memories` routes redirect to `/rewind`, preserving note IDs and view
parameters. About you keeps category filters, loaded-memory search and deletion. Notes display a read-only overview, topic
chapters and supported decisions, actions or open questions. Each paragraph links
to original speaker text and its recording. Notes refresh on return to the screen;
pull to refresh on iOS or use Refresh on Android. Web and Desktop refresh visible
notes automatically. Only finished notes appear; generation and retry state stay
on the server. Scrolling near the end automatically appends earlier notes without
a load-more button. A failed page keeps existing notes and offers a retry at the
bottom; the list stops requesting pages when there is no next cursor.
No new recording permission is needed. See [Rewind Notes](../contracts/echo-notes.md).

## Independent developer portal

`developers/` has a separate entry, router, dev server and build. It shares the existing Impo login and design tokens. Run `npm run dev:developers` or `npm run build:developers` from the repository root. The product web build also stages the developer bundle for combined Pages deployment. See [setup, architecture and validation](developers/README.md).

## Structured morning Today (local implementation, 2026-10-16)

Today renders action lists, ready updates and connection suggestions. Checklist
completion syncs through the server, supports undo and survives reopening.
"Reply with Impo" opens one independent empty conversation with source context;
it does not send a message or mark an item done. Connection actions use the
platform's setup screen. The Morning Brief preference controls the once-per-day
check in the saved time zone, on the first check within three hours of the selected
time; the hourly wake-up still has 50–70-minute jitter.
Content preferences control next steps, connection suggestions and the visibility
of updates in earlier briefs. Retired feature/occasion settings remain saved but
have no controls; new morning editions do not generate those cards. Rewind-ready
posts remain visible, with push alerts controlled separately in Notifications.
See [the Today contract](../contracts/brief.md).
Local protocol/fixture tests do not establish live model quality or push delivery.

## Device requests and chat recovery

A supported device read that times out shows its request directly under the
Main Chat reply that made it: one line with the title and status, guidance, and
Continue/Cancel text buttons. There is no separate card above the composer; a
request whose reply is not loaded is not shown. Requests refresh on foreground,
run changes and while the page is open. Continue is available only in Desktop on the original registered computer
with the required access enabled. A browser or a different computer shows
original-device guidance; either can cancel a pending or running request.
A request disappears as soon as it ends (completed, cancelled, failed or
expired); the outcome is in the conversation. Displaying a request never
executes it.
An uncertain Continue retains its account-scoped request ID across reloads.
It remains available as **Retry Continue** while the request is running, because
the server may have saved admission before its workflow signal failed. Retrying
resends the same command; acknowledgment or the request leaving the list retires it.
Polling also reconnects each newly observed continuation submission, so a lost
acceptance response can recover the reply without a reload or another send.
After a resumed read times out again, the next explicit attempt gets a new ID.
Continuation uses the existing Main Chat submission stream and keeps composer
drafts and attachments. Phone permissions and foreground requirements remain
under the native clients' control.


Chat notices sit next to what they describe. A stopped or failed reply shows
only "Reply stopped" or "Reply failed" under it, with no retry. Problems with
what you are sending (an unconfirmed message, uploads, voice) appear in the
composer region. Connection and history problems show one muted line above the
composer: "Reconnecting…" while live updates recover on their own, then "Can’t
reach Impo" with **Reload** once they stop. Reload only re-reads history; it
never resends.

Chat bounds local cache waits and retries blank completed replies while they hydrate. New messages received while reading earlier history show a count and a jump control; streaming updates and older pages do not increase it. Gadget headers remain visible and device details scroll within the page.
