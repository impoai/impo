# Impo native iOS app

Version **1.0 (147)** was published on 2026-10-17 from `55b98d3` to the existing
[public TestFlight group](https://testflight.apple.com/join/Wgkx6k3V) and Team group.
Gadget connection text and dots use success green (`#1C7548` light, `#7CD3A4`
dark) across the list, conversation header and Device details. Offline and
unknown states remain muted. Apple processing is VALID and both groups are
IN_BETA_TESTING. The focused Gadget UI test passed in both appearances, with
screenshots reviewed; distribution signatures, production configuration, all
four bundle versions and 989 frozen source inputs were verified. Physical
microphone, location and background acceptance were not repeated. No formal
App Store release was submitted. Receipts: `.local/release147-connection-green/`.

## Steering an active reply

Main Chat and existing conversations accept new text or voice instructions while
a reply runs. Sending interrupts the older reply and retains its context.
Unconfirmed messages retain their original request ID for safe retry. See the
[steering contract](../../contracts/steering.md) for cancellation, ownership and recovery behavior.


SwiftUI application for iOS 18 and later. The Xcode scheme remains `Instant` and
the reusable package remains `InstantClient` for compatibility.

Onboarding and Gadget introductions use **A proactive agent, always around you.**

## Main Chat, Conversations, Gadgets and Triggers

The bottom bar contains icon-only controls for **Main Chat, Today, a central Rewind
Record/Stop button, Gadgets and Rewind**. VoiceOver labels, selected-state announcements
and the large-content viewer retain each destination name. The Rewind tab uses
the history icon and opens the recording library directly. The central button
starts or stops capture. Main Chat has its
own composer. **About you** is available from the agent page (tap the agent's name
in Main Chat) and retains the personal memory categories and profile. Each
Rewind is one completed recording: summary and key points link to a separate
Transcript reader. Both pages use the Chat composer to ask about the Note. A
question opens a background Task conversation; earlier questions remain linked
from the Note for follow-ups. See [Rewind questions](../../contracts/echo-questions.md).
Recording status, notifications and deep links open Recordings.
Recordings hides sessions with no detected speech. Processing and failed sessions
remain visible, and earlier recordings remain reachable through pagination.

Today completion posts show `Your Rewind is ready` once the summary is available.
Their `open_rewind` action opens the existing reader for that session after a
server ownership/readiness check. Deleting a post hides it without deleting the
Rewind; these posts do not offer suggestion snooze controls.
All published Today posts use the existing Today notification setting. Turning it
off suppresses phone alerts while keeping posts visible; re-enabling does not
backfill earlier alerts.

The Main Chat sidebar lists **Conversations** and opens **Triggers**. A conversation
can receive any number of replies; completion describes a reply, not the lifetime
of the conversation. A trigger starts work at a chosen time and keeps its existing
Temporal execution semantics. Each occurrence currently produces a separate
conversation. Existing `taskId`, `/tasks`, `/scheduled-tasks`, notification category
values and accessibility identifiers remain wire/persistence compatibility details.
The native presentation types use `ConversationsModel`, `ConversationView` and
`TriggerEditor`.

Gadgets is a primary destination. Select a gadget to see its **Conversation** and
**Device** sections, connection status, reported capabilities, event triggers,
maker instructions and management controls. **Gadget options** in the header offers
**Rename gadget** and **Remove gadget** from either section; Device also shows
both buttons directly, with a secondary Rename button and a red Remove button.
Connected status uses a green dot and text in both appearances; offline and
unknown states remain muted. A left-edge swipe returns from either section to
the gadget list without intercepting drags elsewhere. Names persist across
reconnects and app launches. Removal uses a native alert with explicit Cancel
and keeps the conversation history. It embeds the same Conversation view used
elsewhere; there is no separate gadget chat protocol. The signed-in API returns
`conversation: { taskId }` for the gateway's existing persistent conversation.
`POST /gadgets/pairings/:pairingId/conversation` opens or resumes that binding after
the gadget's first registration. Concurrent device/app requests and uncertain
network retries reuse one persisted opening command. Pairing and conversation
access stay scoped to the authenticated account.

Offline gadgets retain their conversation and support cloud replies; device actions
still require a live device connection and existing permissions. Connection failures
retain the last device list and show an unknown status. While a gadget conversation
is open, a small tail read detects external messages/events and follows active
replies. Switching to Device preserves the conversation draft. Gadget conversations
are opened in their gadget UI and omitted from the ordinary sidebar while paired;
removing the gadget retains its history as an ordinary Conversation. Account changes
clear device state and selection.

Desktop's native function registration has not yet been unified with gateway
Gadgets; this UI lists paired gateway hardware. The Conversation binding shipped
with API revision 85, gateway hub version 8 and iOS build 85. Build 86 restored the
central Rewind recording action. These release facts do not replace device-specific
Bluetooth, speech, action or physical Rewind recording acceptance.

Run the synthetic fixture with `npm exec -- tsx scripts/android-ui-fixture.ts --port
3048 --public-host 127.0.0.1 --gadgets` and the focused UI suite with
`IMPO_IOS_TEST_CLASS=InstantUITests/GadgetsUITests npm run test:ios:app -- --simulator
<SIMULATOR_UDID>`. It exercises both appearances, device-bound conversations,
external updates, offline history, retained drafts, icon-only navigation,
edge-only back swipes, removal alerts, error/empty states and Rewind access.
The focused `testRenamePersistsAndRemovalRequiresConfirmation` case also verifies
an empty-name guard, rename persistence, preserved conversation access and removal
confirmation against synthetic paired devices. `GadgetsModelTests` checks edit
failures and late results after an account change.
The existing ChatSidebarUITests use port 3041 and cover drawer gestures, new
conversations and trigger access.

## Appearance and loading

Settings → Appearance supports System (default), Light and Dark. The preference
is saved on this device and applies to onboarding, Main Chat, Today, Conversations, Gadgets, Rewind,
settings and native sheets. Semantic paper/forest colors also update native
message selection, code, tables and equations.
The app bundle must not set a fixed `UIUserInterfaceStyle`: System uses the
device appearance, while Light and Dark apply only the user's SwiftUI override.
The launch background also has a dark asset variant.

Indeterminate progress and voice transcription use the original two-part Impo
mark. The dot and body move gently in opposite directions over a 1.8-second
cycle, keeping a fixed layout. Reduce Motion and inactive scenes show a still
mark; existing progress labels remain accessible.

`AppearanceTests` checks light/dark text contrast and native Markdown colors.
`AppearanceUITests` checks the real settings screen, switching and persistence,
plus real device-appearance changes on cold launch, while active and while
backgrounded. It also verifies returning from each explicit theme to System.
`AppearanceTests` rejects a fixed appearance in the compiled app's Info.plist.
The DEBUG-only `--appearance-fixture` launch argument displays the production
picker, loading style and rich response together for visual review. These are
Simulator checks; physical-device and deployed-account validation remain separate.

## Update checks

The iOS app has no in-app update prompt or update page. Users manage updates
through the App Store or TestFlight. The public release feeds remain available
for older installed builds; see the shared
[update contract and release steps](../../contracts/app-releases.md).

Settings → About provides **Contact support** at `info@impo.ai` and
**Discord support** for the Impo community.

## Apple Health interface

The shared Apple Health card in Connections and onboarding identifies HealthKit
and read-only access, lists the four supported data types, and keeps permission
status separate from the data list. The list describes supported types, not
granted permissions or measured values. Health read access remains unknown.

Onboarding uses a scrollable native permission sheet with a persistent Done
button. Data types stack at accessibility text sizes; access controls retain
44-point targets. Opening the card does not request permission. The user must
choose Connect or Review access. A reviewed Health connection uses Review access
instead of claiming a confirmed read grant.

`HealthConnectionUITests` covers both appearances in Settings and large-text
onboarding navigation. Physical Health authorization and real data remain
separate checks. Detailed disclosure copy and App Review materials are pending.

## Requirements

- macOS, Xcode with Swift 6, an installed iOS Simulator, and XcodeGen.
- The local API from the server guide for live data.
- Your own Clerk instance for real sign-in. Provider secret keys stay server-side.

From the repository root:

```sh
npm ci
node scripts/client/ios-app.mjs generate
open ios/App/Instant.xcodeproj
```

Select `Instant` and an iOS Simulator. To explore without signing in, add
`--show-main` to the scheme's launch arguments. In Settings, enable the local
API and use `http://127.0.0.1:3001` for the development runtime. Debug builds
also accept `--live-backend <base-url>` for an explicitly chosen test backend.

## Local deployment configuration

Copy `ios/App/Config.local.example.xcconfig` to `ios/App/Config.local.xcconfig`.
The latter is ignored by Git and included optionally by `Config.xcconfig`.

- `IMPO_CLERK_KEY_DEBUG`: your development Clerk publishable key.
- `IMPO_CLERK_KEY_RELEASE`: your release Clerk publishable key.
- `IMPO_API_BASE_URL`: your deployed API base URL, without `/api/v1`.
- `DEVELOPMENT_TEAM`: your Apple signing team for physical-device builds.

Keep the xcconfig URL syntax `https:/$()/your-host.example` so `//` is not read
as a comment. Match client publishable keys and server Clerk credentials to the
same instance. Empty keys disable real sign-in and permit offline/development
use. No maintainer keys, signing identity or production endpoint are supplied.

For a physical device, configure your own signing team and bundle identifiers
in Xcode or `project.yml`. Use an API address the device can reach. Regenerate
with XcodeGen after adding files or editing project configuration. Keep signing
certificates, provisioning profiles, API credentials and exports outside Git.

### Sign in with Apple

The Apple button uses Clerk's native `signInWithApple()` flow. Enable Sign in
with Apple for the app's exact App ID in Apple Developer, and register the
matching App ID prefix and bundle ID under Clerk's Native applications. Enable
the Native API and Apple social connection in the same Clerk instance used by
the build. `Instant.entitlements` includes `com.apple.developer.applesignin`;
regenerate provisioning profiles after enabling the capability and confirm
that the profile and signed device app both carry it.

Android's browser-based Apple OAuth uses Apple's web flow. That additionally needs
an Apple Services ID associated with the same primary App ID, the Clerk domain
and return URL, and a Sign in with Apple private key configured in Clerk.
An App Store Connect API key is a separate management credential and cannot
serve as the Apple sign-in key. Keep private keys outside the repository.

Validate first-time authorization, Hide My Email, repeat sign-in and session
restoration on a physical iPhone. A successful build or Clerk sign-in-ticket
test does not validate the Apple authorization flow. Changing providers with
different email addresses also needs an explicit account-linking flow.

### Email and password

The native login screen also offers **Sign in with email** for existing accounts.
`PasswordSignInFlow` uses the headless Clerk SDK for password sign-in, reset codes,
new passwords, Device Trust and MFA (email, SMS, authenticator and backup codes).
Only a completed, activated Clerk session enters the existing account restoration
and consent flow. Passwords and codes stay in memory; resetting a password signs
out the account's other sessions. New accounts can still use Apple or Google.

Enable email sign-in, passwords, password reset and the Native API in the matching
Clerk instance. Keep Device Trust/MFA enabled and support the factors configured
for your users. Impo's production and development instances were checked on
2026-10-04: both already expose `password` and `reset_password_email_code`.

Run `PasswordSignInTests` through the root iOS test runner for state transitions
and `PasswordSignInUITests` for form navigation. The optional live UI test and
`PasswordSignInLiveTests` read `/tmp/impo-password-auth-test.json` containing
`email`, `password` and `userId` for a disposable development user. Use Clerk's
[`+clerk_test` email convention](https://clerk.com/docs/guides/development/testing/test-emails-and-phones);
never use a real account or enable production test mode. The live reset test
updates that temporary file with the new password. Delete the user and file after
testing. Without the file, live tests skip; ordinary tests use an injected service.

## Build and test

### Personal browser acceptance

Browser is available from the Chat sidebar when the server enables it. Chat and
Task tool results also provide an Open browser card. The native sheet embeds a
remote Live View, adds a native text/password input, and supports take control,
return to task, real task cancellation, navigation and saved-profile reset.
See the browser design for limitations.

With server-only Browserbase credentials in the environment, run
`npm run dev:browser-native`, then:

```sh
IMPO_IOS_TEST_CLASS=InstantUITests/PersonalBrowserUITests npm run test:ios:app -- --simulator <SIMULATOR_UDID>
```

The explicit test exercises the production API, isolated PostgreSQL/Temporal and
real Browserbase from the iPhone 17 Pro Simulator. It verifies the sidebar entry,
remote tap, native input and remote scrolling. POST `/finish` on loopback 3978
and verify cleanup. Physical login, IME, network and accessibility checks remain
separate. Browserbase credentials are never bundled in the app.

### Browserbase interaction probe

The DEBUG-only `--browser-probe` screen is an explicit transport fixture, separate
from the product browser UI. It embeds a real Browserbase Live View in an ephemeral
`WKWebView`, adapts canvas touches, disables local-container scrolling and forwards
synthetic native text through a loopback server. No Browserbase key enters the app.

Start `npm run dev:browser-probe` with server-only `BROWSERBASE_API_KEY` and
`BROWSERBASE_PROJECT_ID` in the environment. This creates a disposable billable
browser with a 900-second limit and serves only `http://127.0.0.1:3977`.
Then run:

```sh
IMPO_IOS_TEST_CLASS=InstantUITests/BrowserProbeUITests npm run test:ios:app -- --simulator <SIMULATOR_UDID>
```

The test uses the iPhone 17 Pro Simulator layout. It resets synthetic fields,
checks button taps, text/password focus, the absent automatic mobile keyboard,
native text forwarding, finger scrolling in the viewer's touch mode and a server
action preserving the same page state. XCTest saves screenshots in the result
bundle. Without the explicit loopback fixture, this test skips.

Stop the probe with Ctrl-C or `POST /finish`; it also attempts cleanup after twelve
minutes. Inspect `.local/personal-browser/probe-receipt.json` for confirmed session
release and context deletion. Ambiguous creation needs provider reconciliation.
This does not validate physical-device input, Chinese IME composition, production
handoff, viewer revocation or the final Muse-style screen. See the
probe findings.

### App validation

Remote notifications use Firebase Messaging and APNs for bundle ID `ai.impo`.
Place the Firebase client configuration at the ignored path
`Resources/GoogleService-Info.plist`; keep APNs signing keys and the server FCM
credential outside the repository and app. Enable Push Notifications on the
Apple App ID and refresh automatic provisioning. Debug uses the development
APNs environment; the signed distribution export must contain
`aps-environment = production`. Upload the matching APNs keys in Firebase.

Settings → Notifications provides Main Chat replies, Conversation replies, Triggers and Today switches
backed by one server-side preference document. Registration follows the signed-in
account and native permission; sign-out revokes it. Foreground banners stay
silent and notification taps recheck account registration and expiry. See the
[shared contract](../../contracts/notifications.md). A simulator test does not
prove physical background or lock-screen delivery.

```sh
node scripts/client/ios-app.mjs build
npm run test:ios
node scripts/client/ios-app.mjs test --simulator <SIMULATOR_UDID>
```

For a focused app regression, set `IMPO_IOS_TEST_CLASS` to a test target, class
or method, for example `InstantUITests/VoiceComposerUITests`, on the test command.

The shared Chat/Conversation composer keeps the native input buffer synchronized
with screen-owned draft changes. An accepted send or explicit replacement ends
IME composition and replaces the native text, so the empty-field placeholder
cannot overlap a sent draft. Ordinary renders preserve marked text and selection;
a rejected send leaves the draft intact. `ComposerTextViewTests` exercises Chinese
marked text through the real SwiftUI/UIKit composer in both appearances, with and
without keyboard dismissal. `VoiceComposerUITests` covers typing, sending,
attachments and hold-to-talk through the app UI. These are Simulator checks;
physical keyboard and third-party input-method acceptance remain separate.

Main Chat restores history silently on cold launch and foreground resume. Only an
outgoing command or server-confirmed active submission shows Thinking; finishing
known streams clears it before the final history refresh. Concurrent lifecycle
restores share the current operation, and sending during an idle refresh replaces
that read without losing the new command's busy state or retry identity.
`ChatActivityTests` covers these transitions with controlled HTTP responses.
`ChatActivityUITests` checks the actual cold launch, cached relaunch and foreground
UI against `node --import tsx scripts/android-ui-fixture.ts --port 3043
--public-host 127.0.0.1 --conversation-delay-ms 5000` (one command).

Main Chat, Conversations and Gadget conversations show local Gregorian day headings:
Today, Yesterday, then an English date. The [shared date contract](../../contracts/chat-day-separators.md)
defines invalid timestamps, cache restoration, pagination and foreground/midnight
refresh behavior. `ChatDaySeparatorTests` consumes the shared boundary scenarios;
`ChatDaySeparatorUITests` checks dated history and message-body anchor retention in
both appearances against the synthetic fixture on port 3048 (`--day-history
--long-history 120 --gadgets --rich-history --history-delay-ms 1000`). These are
Simulator checks; no production conversation or device permission is involved.

Chat and task conversations retain the visible message when row heights change
or older pages arrive. Bottom anchoring is reserved for initial placement and
short conversations; a touch pauses automatic following. Do not restore history
by scrolling the old first message to the top, since it changes the reading position.
Native Markdown constructs its first document before measuring a lazy row; later
streaming updates remain asynchronous. An empty first layout followed by the real
document can push visible replies when reading upward.
`ConversationScrollUITests` measures native text movement during slow drags and
fast swipes, and checks the exact reading position when a delayed page arrives.
Start both synthetic fixtures before running that class:

```sh
node --import tsx scripts/android-ui-fixture.ts --port 3024 --public-host 127.0.0.1 --long-history 80 --rich-history
node --import tsx scripts/android-ui-fixture.ts --port 3025 --public-host 127.0.0.1 --long-history 120 --history-delay-ms 10000
```

The DEBUG-only `--scroll-continuity-probe` clears synthetic conversation caches
on launch and exposes frame measurements to the UI tests. The delayed-page test
uses `--reset-conversation-cache` and `--history-page-control` to issue the real
pagination request without depending on prefetch timing. All are absent in Release.

The first builds the app for a generic Simulator. `test:ios` exercises protocol
boundaries on a temporary Simulator. App UI tests may require the documented
local fixture on port 3009; start `node --env-file=.env scripts/echo-ui-fixture.mjs`
only with a local development database. Opt-in `InstantDeviceLive` tests require
your own device, backend, permissions and short-lived authentication tickets.

The Rewind slow-network UI test also needs `node scripts/echo-ui-proxy.mjs`, a
loopback-only fault proxy on port 3010. It exercises placeholders, direct date
seeks, retries and scrolling past the text cache against the 20,000-record fixture.

The app uses Calendar, Health, Reminders, Contacts, microphone and optional location authorization.
Device tool execution comes from owned pending/claim requests. Rewind preserves
immutable audio/location batches across offline retries. Background recording,
real GPS, lock-screen behavior and battery use need physical-device testing.

## Model mode preview

When the connected profile API does not advertise a saved model mode, Settings
shows **Mode preview**, disables both choices and does not mark either as active.
The current production model keeps running. The selector becomes available only
when the server supports the account preference; provider readiness must be
verified before deploying that backend. See [model modes](../../contracts/model-modes.md).

`ModelModeUITests` checks both supported and legacy profile APIs. Start these
local synthetic fixtures in separate terminals before running the class:

```sh
node --import tsx scripts/android-ui-fixture.ts --port 3016 --public-host 127.0.0.1
node --import tsx scripts/android-ui-fixture.ts --port 3017 --public-host 127.0.0.1 --legacy-profile
node --import tsx scripts/android-ui-fixture.ts --port 3018 --public-host 127.0.0.1 --free-plan --gadgets --gadget-mode empty
```

The fixture account is on Impo Pro unless `--free-plan` is given; the Free case
checks that Power and the Gadgets offer open the paywall and nothing else does
([plans and subscriptions](../../contracts/subscriptions.md)). The `Instant`
scheme runs with `ios/App/Impo.storekit`, a local StoreKit configuration of the
real `ai.impo.pro.monthly` subscription, so the paywall shows the product and a
Simulator purchase completes without App Store Connect. The server still verifies
only Apple-signed transactions, so a Simulator purchase does not turn a real
account Pro; TestFlight uses the Sandbox environment for that.

## iPhone, iPad and iPhone Duo

The app targets iPhone and iPad (`TARGETED_DEVICE_FAMILY = 1,2`). iPhone stays
portrait-only; iPad supports all four orientations, as Split View and Stage
Manager require. Build with the iOS 27.1 SDK (Xcode 27.1) so the app fills the
iPhone Duo inner display edge to edge.

Layout follows the horizontal size class, never the device model or
orientation. Compact width (iPhone, the iPhone Duo outer display, narrow
iPad Split View) is unchanged. Regular width (iPad, the iPhone Duo inner
display) centres the main screen and full-screen conversations in a 760-point
column on the paper background (`readableColumn()` in `Theme.swift`). The
iPhone Duo inner display ignores `UISupportedInterfaceOrientations`, so no view
may depend on orientation, `UIDevice`, `UIScreen.main` or symmetric safe areas.

App Store Connect needs 13-inch iPad screenshots before a build with iPad
support can be submitted, and iPhone Duo screenshots from April 2027.

## Resources and release builds

The committed asset catalog is required product artwork. The Silero VAD model
and its license are under `Resources/SileroVAD/`; test recordings stay in the test
bundle. The post-build script verifies the copied ONNX framework's minimum OS
version. Verify signing, deployment targets and resource inclusion in both the
archive and exported IPA before distributing your own build.

Implemented features and demo boundaries are documented in
feature behavior. The static website, backend, Android
client and future Web client have separate repository-root boundaries.

## Response rendering and selection

Native typography and spacing follow the active Rebyte iOS implementation.
`ios/Packages/ManusUI` owns scalable text roles, the four-point spacing scale,
corner radii and the reusable single-line activity summary. App-owned Chat,
Conversations, Today, Rewind, Memories, settings, onboarding and permission views
consume those roles through `AppFont`, `AppSpace` and `AppLayout`.

Replies use 16-point text, 1.65 line height and 16-point paragraph gaps at the
default text size. User messages use 14-point text in a neutral rounded bubble
with 16-point horizontal and 12-point vertical padding. Pages have 16-point
insets; reply and user-turn gaps are 16 and 24 points. Fonts and multiline
leading scale together with Dynamic Type. Brand artwork keeps its original colors.

Running Chat and Conversation replies show one activity summary, updated in
place: for example, `Using calendar.search_events` or `Running npm test`.
Reasoning and commentary show their available summaries. Older category-only
titles use the existing detail field. Tool arguments, raw results and earlier
steps never stack in the UI;
the transient protocol history remains available for reconciliation. The summary
truncates to one line while VoiceOver retains the full label. Waiting shares
that same row, and completion removes it. `ReplyActivityTests` and
`ManusStyleUITests` cover selection, replacement, large text and completion.
The DEBUG-only `--manus-style-fixture` previews production typography and activity.

The shared package has no account or protocol dependencies and can also be
consumed by Rebyte. This change does not modify the separate Rebyte checkout or
merge the applications' models, native permissions or Markdown renderer forks.

Chat and Task replies use one noneditable native text document per response, based
on source vendored from Software Mansion's Enriched Markdown 0.3.0. The source and
local changes live in [ios/Vendor/EnrichedMarkdown](../Vendor/EnrichedMarkdown/README.md);
there is no remote package dependency on the renderer. The entire directory is
copyable into another app; its optional local build manifest and host integration
contract are documented alongside the source. The local build targets
isolate its Swift/C++ compiler settings from the Swift 6 app.

Long-press a reply to open a reaction strip above a frozen message preview and
**Reply**, **Copy**, **Select**, and **Share** below it. Good response (👍) and
Bad response (👎) use the owned [message feedback API](../../contracts/message-feedback.md).
Reply prepares a quote in the existing draft; Share opens the system share sheet.
Message-level copying exports the whole response without entering selection.
**Select** then selects the pressed paragraph in place with native handles. **Select All** selects
the entire response in place, including headings, lists, code, tables and equations.
Tables and equations are atomic attachments. Wide tables and display equations
scroll horizontally. Dragging a selection handle toward the viewport edge scrolls
the containing conversation. Tapping elsewhere or copying ends selection. A fresh long press opens message actions again,
without requiring a completion button. Streaming updates are held
as a pending snapshot while the message menu or selection is active, and automatic bottom-follow pauses.

**Copy** exports readable text and styled HTML, including tab-separated table
cells and LaTeX for equations; **Copy as Markdown** preserves Markdown formatting.
`ResponseTypography` applies the same leading to prose, lists and quotes; list
items and continued paragraphs keep distinct spacing. Heading spacing does not
insert empty text lines. Code and table text scale with Dynamic Type, and table
rows expand around tall formula attachments. Native font kerning and source word
spaces remain intact.

The offline MathJax engine handles `$...$`, `$$...$$`, `\(...\)` and `\[...\]`;
currency, escaped dollars and code stay literal. Third-party notices are bundled
in `ResponseRenderingLicenses.txt`. Generated local-file image/link destinations
stay noninteractive; ordinary web links remain tappable.

`RenderedResponseTests` covers attachment selection, copying, literal currency/code,
streaming snapshots and URL boundaries. `ResponseDocumentTests` retains parser and
MathJax regression coverage. `ResponseRenderingUITests` exercises the actual native
menu, drag-to-scroll, streaming, 100-message scrolling and Main Chat. Its inspection
surface and `--response-render-fixture` launch mode are compiled only in Debug.

## Scheduled tasks

Chat sidebar → Scheduled tasks supports one-time, daily and weekly plans, explicit time zones,
editing, pause/resume, deletion and paged run history. Chat can also create plans.
Each run opens an ordinary Task conversation. The shared
[contract](../../contracts/scheduled-tasks.md) defines timing, overlap and retries.
Offline Demo cannot execute schedules.

Product discovery cards render in chat and task conversations using owned product references from the stream or history. Prices and details are fetched fresh from the Impo API, and merchant links open only on a user tap. Locale suggests market, language and currency. See [the shopping contract](../../contracts/shopping.md). `InstantUITests/ShoppingUITests` checks card presentation and selection; live catalog/account checks require a deployed API and worker.

The second iOS tab is **Today**; existing `today`/`brief` API identifiers and date labels remain compatible. The shared Chat/Task composer keeps its attachment menu inside the input surface, with selected files above it. Product details show expandable long descriptions and a persistent, high-contrast merchant action.

Product icons use the Web Lucide source on all platforms. See `docs/icons.md` and run `npm run icons:check` when changing glyphs.

## Generated interfaces

Chat and task replies render AGenUI 1.6.0 cards, forms and sandboxed offline HTML
games. Every supported card has a top-right **Full screen** action. Expanding
and closing reuses the live surface, preserving form values and local HTML
state. The full-screen view uses the available safe area and keeps a visible
close button, including with accessibility text sizes. This applies to Main
Chat and all Conversations through their shared card renderer.

`npm run build:ios` and `npm run generate:ios` fetch and checksum the
pinned SDK before regenerating Xcode. The binary is ignored under
`ios/Vendor/AGenUI`; licenses ship in `AGenUILicenses.txt`. See the
[generated UI contract](../../contracts/generated-ui.md). Native rendering,
changed form values and HTML isolation are covered by
`InstantNativeTests/GeneratedUIRenderingTests`. `GeneratedUIFullscreenUITests`
covers opening/closing, form and HTML state, light/dark and accessibility text
through the DEBUG-only `--generated-ui-fixture`. Physical-device and deployed
Rebyte authoring acceptance remain separate.

## Completed Rewind recordings and Apple Watch

The Watch **Ask Impo** complication, app button and Siri/Shortcuts action open
straight into microphone recording. There is no text field. Tap **Send** to finish
the clip and send it to the existing Main Chat through the paired iPhone. Each
clip is limited to two minutes. The watch keeps only its latest unsent recording;
starting another replaces the earlier local audio and cancels its pending transfer.
Connection loss does not prevent recording. The latest clip remains local until
a server receipt confirms it was sent. Replies appear in Main Chat on the phone.
Active Watch sends wake the phone and transfer resumable audio chunks, with the
background file queue as a fallback. The phone restores authentication even when
launched without a visible scene. Progress and errors return to the Watch;
**Retry send** preserves the original request identity.
Add **Ask Impo** to a watch-face complication slot, alongside **Rewind 1 hour**.
The Rewind complication uses the phone's Rewind artwork as its idle button. During
a Watch Rewind it counts down to that session's selected end time, including
longer Pro sessions. The Watch app shares both timer bounds through
`group.ai.impo.watch`; SwiftUI updates the display without per-second app polling.
The timeline returns to the idle button at the planned end, and an early stop
clears the shared state and reloads the complication. The Watch recording screen
shows the same remaining time. Watch-face refresh timing still needs validation
on a physical watch.
See [Watch questions](../../contracts/watch-questions.md) for account isolation,
retry behavior and physical-device validation limits.

Phone audio is captured locally; finished speech segments upload while recording.
Durable session manifests hold offline recordings and exact upload IDs across
restarts. Stop finalizes the remaining audio and closes the session after receipt.

Apple Watch records independently with AVAudioRecorder, microphone permission
and the audio background mode. It uploads completed 30-second AAC parts directly
to Impo with an account-bound device credential supplied by the paired phone.
Each part stays local until acknowledged. WatchConnectivity carries Ask Impo
clips and explicit diagnostic exports, not Rewind audio.
See [the session contract](../../contracts/echo-sessions.md).

Run the synthetic Recordings UI fixture on port 3059 and `EchoNotesUITests` for the
merged list, summary and uncited full transcript. `WatchBridgeTests` covers
recording persistence and capture/upload metadata merging.
`npm run test:watch -- --simulator <UDID>` exercises the Watch UI.
The opt-in `testRecordingReachesMainChatThroughPairedPhone` requires an isolated
paired iPhone with the local API fixture configured and microphone access enabled
on the Watch Simulator. Set `TEST_RUNNER_IMPO_WATCH_PAIRED_DELIVERY=1` and
`IMPO_WATCH_TEST_CLASS=ImpoWatchUITests/EchoWatchUITests/testRecordingReachesMainChatThroughPairedPhone`
for that command. It records through the real Watch UI and waits for a server
receipt through WatchConnectivity; the fixture supplies synthetic transcription.
Physical microphone, long background recording and real paired sync still need
physical-device validation. This ships in TestFlight 1.0 (100), available to the
internal Team group. Production API revision 98 and worker revision 90 provide
the matching completed-session manifest and full transcription support.

## Energy diagnostics

**Settings → Energy diagnostics** (Debug mode only: tap the Settings avatar seven
times to turn Debug mode on or off) shows battery, thermal state and app CPU
samples and exports local device logs. Watch shows the same entry with **Send logs to iPhone**
only when its paired iPhone has Debug mode enabled. The preference travels through
WatchConnectivity and stays hidden until an enabled value arrives. Turning Debug
mode off hides the entry and closes an open Watch diagnostics page when synced.
An offline Watch keeps the last received setting until the devices reconnect;
prepare a new iPhone export after delivery to include both devices. Samples are
collected once per minute while the app can execute, without requesting extra
background runtime. Logs have a 7-day retention policy and 20 MB cap and exclude
audio, transcripts and credentials.

Battery drop is whole-device drain, not app-only consumption. A comparable
unplugged window needs at least five minutes; Simulator readings cannot establish
physical battery life. See the energy review and test protocol
for findings, fields, known limits and the local summary command.

## Structured morning Today (local implementation, 2026-10-16)

Today renders action lists, ready updates and connection suggestions. Checklist
completion syncs through the server, supports undo and survives reopening.
"Reply with Impo" opens one independent empty conversation with source context;
it does not send a message or mark an item done. Connection actions use the
platform's setup screen. The Morning Brief preference controls the once-per-day
check in the saved time zone; the hourly wake-up still has 50–70-minute jitter.
See [the Today contract](../../contracts/brief.md).
Local protocol/fixture tests do not establish live model quality or push delivery.

## Device recovery and chat continuity — 2026-10-16

Device management buttons stay pinned above the bottom safe area, while device
details scroll independently. The header keeps its back and options controls
visible with long names and large accessibility text. The focused
`testDeviceManagementRemainsVisibleWithAccessibilityText` exercises these controls
and the removal confirmation at the largest Dynamic Type size.

Initial restoration waits for the authenticated account scope, and an account
change releases the previous history task before starting the next one. With no
visible history, connecting and loading states are explicit. Completed history
rows without content are refetched after 1, 2 and 4 seconds before offering Retry;
an empty conversation and replies with files or cards do not enter that loop.
Cache cursors use successfully decoded, content-bearing terminal messages,
so corrupt or mismatched cache files cannot skip server history.

While reading earlier messages, the jump control counts newly appended messages.
Streaming updates to one message and loading older pages do not increase the
count; reaching the bottom clears it. `ConversationUnreadTests` and the DEBUG-only
`--conversation-unread-fixture` UI checks cover these cases in both appearances.

### Chat notices

Each notice sits next to what it is about; Chat has no status cards.

- A reply that ended without finishing shows one muted line under it: "Reply
  stopped" or "Reply failed", with no button. To try again, the user sends a new
  message. Failed and stopped replies are kept in the conversation store, so the
  line survives relaunch.
- Problems with what the user is sending show inside the composer. An
  unconfirmed message offers Retry, which resends the same clientMessageId.
- Connection trouble is one thin line above the composer: "Reconnecting…" while
  automatic reconnects run, then "Can't reach Impo" with Reload. Reload re-reads
  history and never creates input.

`ChatRetryTests` and `DeviceRecoveryUITests` (`--fixture-stopped-reply`,
`--fixture-offline`) cover these.

### Device read recovery

Main Chat shows a persisted device request under the reply whose device read
timed out (`recovery.messageId`), as one line and text buttons. If that reply is
not loaded, the request is not shown. Requests refresh while the app is active
and during active replies. Continue explicitly registers this installation with
its current capabilities, checks the original device, and reconnects the existing
submission/history flow. Viewing a request never performs a read. Keep Impo open
while continuing; another device offers guidance and Cancel. Review access opens
the existing native permission controls only after a tap. Empty HealthKit results
do not imply denied access or zero activity.

Continuation command IDs persist across uncertain network retries and relaunches.
A locally unacknowledged Continue remains available as Retry Continue even if the
server already reports Running. It replays that same command to recover admission;
a running record alone does not prove its workflow was signalled. A successful
POST, the request leaving the list, or a later pending attempt clears the
unconfirmed command. A request that times out again has a new explicit attempt.
A card disappears as soon as its request ends; the outcome is in the conversation. Sign-out and account changes
clear visible recovery state and discard late responses. The installation ID
is retained across reconnects and app launches, while server registration and
receipt storage remain account-scoped.

`DeviceRecoveryTests` covers API decoding and authenticated routes;
`DeviceRecoveriesModelTests` covers explicit admission, account changes, uncertain
retries and a second timeout. `DeviceRecoveryUITests` uses the DEBUG-only
`--device-recovery-fixture` synthetic transport for Continue, Cancel, unavailable
and wrong-device states, light/dark appearance and large text. Simulator checks
do not establish physical HealthKit access, background delivery or real-device
permission behavior.
