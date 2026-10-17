# Impo for Android

Version **0.1.57 (58)** was published on 2026-10-16 from `a290cc8` at
[impo.ai/android.apk](https://impo.ai/android.apk). Onboarding and Gadget
introductions use **A proactive agent, always around you.** This release also
preserves the concurrent Rewind fix for temporary microphone silencing.
The app and client suites (122 and 124 tests, one optional skip) passed, as did
eight focused emulator checks. The first client run hit an unrelated five-second
SteeringTest timeout; the complete client rerun passed. Both full remote APK
hashes, the unchanged signing identity and update offers through build 57 were
verified; build 58 and unsupported API 27 receive no offer. No new physical-device
upgrade or production-account acceptance was performed. Receipts:
`.local/mac-computer-access-20261016/android58/`.

Version **0.1.53 (54)** was published on 2026-10-16 from `2685dd8` at
[impo.ai/android.apk](https://impo.ai/android.apk). Shared native chat rendering
now groups local days and preserves original message timestamps and reading
positions. The release keeps the established signing certificate; immutable and
permanent APK hashes, update offers, 244 unit checks and focused emulator checks
passed. One optional fixture test was skipped; physical upgrade and production
account acceptance were not repeated. Receipts:
`.local/chat-day-separators-20261016/android/`.

## Steering an active reply

Main Chat and existing conversations accept new text or voice instructions while
a reply runs. Sending interrupts the older reply and retains its context.
Unconfirmed messages retain their original request ID for safe retry.

Chat notices are never cards. A stopped or failed reply shows `Reply stopped` or
`Reply failed` under that reply, with no button; send a new message to try again.
A message whose delivery wasn't confirmed shows `Couldn't confirm your message.
Retry sends it once.` directly above the input; Retry resends the same request ID.
History or stream failures show one thin line above the input: `Reconnecting…`
while a refresh runs, then `Can't reach Impo` with **Reload**, which only reads
history again and never resends. See the
[steering contract](../contracts/steering.md) for cancellation, ownership and recovery behavior.

## Continue a device read

When an eligible native read could not finish before its deadline, Main Chat
shows the saved request as one muted line under the reply whose read timed out,
for example `Read your Health data · Ready to continue`, with text buttons. The
request survives app restarts through the owned recovery API; it shows whenever
that reply is loaded. Returning to the foreground refreshes requests; foreground
polling follows running requests. The line disappears as soon as its request
ends; the outcome is in the conversation. A failed refresh keeps the last lines.

**Continue** is available only on the original registered installation. It
rechecks the current capability and OS permissions, starts a new server-owned
reply and follows that reply in Main Chat. The user does not need to retype the
request. An uncertain HTTP response keeps the same saved continuation ID across
retries and process restarts. A different device shows guidance; **Cancel**
remains available there. **Review access** opens Connections without silently
requesting a system permission. Rendering or restoring a request never starts a
native read. Android still stops its native reader when the app leaves the
foreground; keep Impo open while continuing.

If Continue was not acknowledged, **Retry Continue** remains available on this
device even when the server reports running. It replays the saved command ID so
an interrupted workflow signal can finish without starting another read. A
successful acknowledgement or a terminal result clears this retry state;
a later pending attempt gets its own command ID. Cancel also remains available
while the request or another chat message is running.

This recovery path covers the server's eligible read requests. It does not replay
native writes, computer input or other actions with uncertain side effects.
Run `npm run test:android` for API, restart, account-isolation and stream-recovery
checks, and `IMPO_ANDROID_TEST_CLASS=ai.impo.ui.DeviceRecoveryInstrumentedTest npm run test:android:ui`
for original-device gating, explicit actions, permission errors and light/dark
rendering. `ChatNoticesInstrumentedTest` checks the inline notices. Emulator checks do not establish physical Health Connect,
background behavior or deployed-account acceptance.

Main Chat also recovers cold-start history whose completed replies have not yet
been hydrated by the server. When there is no visible content, it shows a
conversation-loading state and tries three bounded foreground reads before
showing the connection line. Empty conversations and replies containing tool/card parts do
not enter this path. Invalid cache files cannot advance the history cursor;
unavailable local storage falls back to memory while server results remain
visible. While reading earlier messages, a **new messages** count links to the
latest reply; loading older pages and streaming the same reply do not inflate
the count.

Gadget details use full-width, scrollable actions so Open conversation, Rename
and Remove remain reachable in short windows and at large text sizes. Remove
still requires a separate confirmation. `ChatAndGadgetLayoutInstrumentedTest`
covers these actions, the new-message count/jump and missing-history states;
`ChatLifecycleInstrumentedTest` covers launch, recreation and foreground return.


Impo's Android client uses Kotlin and Jetpack Compose with the shared
[application protocol](../contracts/client-protocol.md). The source includes
Main Chat, Conversations, Today, About you, Rewind sessions/recording, Gadgets, connections, native
Calendar Provider, Health Connect and Contacts adapters, hold-to-talk input,
and server-backed account/profile settings.
The debug and signed release builds, unit tests and API 35 emulator acceptance
have passed. Download the signed testing build from
[impo.ai/android.apk](https://impo.ai/android.apk). Production password login and
protected reads are verified on an API 35 emulator with a signed, minified APK.
Google/Apple login pages are verified; complete social-provider login and
physical-device behavior remain pending.

Version **0.1.42 (43)** was published on 2026-10-14 with the Rewind name and
shared artwork in recording controls and notifications. Existing recording data
and API identifiers remain compatible. All 205 unit tests passed (1 skipped),
after retrying one steering timeout; light/dark navigation instrumentation,
signed/minified packaging and immutable/permanent APK download hashes passed.
Physical-device and production-account checks were not repeated. Receipts:
`.local/rewind-rename/`.

Version **0.1.41 (42)** was published on 2026-10-14 with active-reply steering
for Main Chat and existing Tasks. Unit tests, eight composer instrumentation
checks, signed/minified packaging and SHA-256 verification of the immutable and
permanent APK downloads passed. Physical-device and production-account checks
were not repeated for this release. Receipts: `.local/steering-release/`.

## Chat sidebar

Long-press a Chat or Task reply to open feedback above a frozen message preview
and Reply, Copy, Select and Share below it. Reply prepares a quoted draft; it
does not send a message. Select opens the native full-response selection panel.
Good response (👍) and Bad response (👎) use the authenticated Impo API, with
Rebyte credentials and Turn ownership on the server. See the
[message feedback contract](../contracts/message-feedback.md) for retries,
storage and deployment requirements.

Conversations live in the Main Chat sidebar. Tap the menu button or swipe right from the
left edge to open it; the current conversation moves aside and keeps its draft.
Search conversation titles, open a conversation directly, start a new conversation, or open Triggers.
Tap the exposed conversation or swipe left to close; Android Back and the iOS
accessibility escape action also close it. On Android with system gesture navigation,
use the middle of the left edge; the remaining edge keeps the system Back gesture.
The icon-only floating bottom dock matches iOS: Main Chat, Today, the Rewind recording button, Gadgets and Rewind. Each control keeps its accessibility label and at least a 48-dp touch target. Task API identifiers remain unchanged; notifications open the owned conversation.

Feed completion posts show `Your Rewind is ready` after summary completion.
Their `open_rewind` action opens `echo-note/<sessionId>` after the server checks
ownership and readiness. They can be deleted independently of the Rewind and
do not offer suggestion snooze controls.
All published Feed posts use the existing Feed notification setting. Turning it
off suppresses phone alerts while keeping posts visible; re-enabling does not
backfill earlier alerts.

The sidebar uses the existing account-scoped task store and durable commands.
Loading and failed reads never appear as an empty list. Main Chat subscriptions
remain mounted while the sidebar is open; a drawer gesture does not cancel a run.

Run `IMPO_ANDROID_TEST_CLASS=ai.impo.ui.ChatSidebarInstrumentedTest npm run test:android:ui`
for drawer navigation, search, draft retention and a real system-level edge swipe.
The runner starts its synthetic API fixture. API 35 gesture-navigation checks do
not replace physical-device acceptance.

## Local setup

### Appearance and loading

Settings → Appearance supports System (default), Light and Dark. This device
preference is stored locally, applies before sign-in and survives app restarts.
The semantic palette covers Compose surfaces, status/navigation bars and native
Markdown, tables, code and offline equations.

Indeterminate page, chat and upload indicators use the two original Impo logo
paths with a gentle 1.8-second dot/body animation. The mark stays still when
system animations are disabled or the screen is inactive. Determinate recording
meters retain their native progress display.

Focused emulator checks:

```sh
IMPO_ANDROID_TEST_CLASS=ai.impo.ui.AppearanceInstrumentedTest,ai.impo.ui.AppearanceRenderingInstrumentedTest npm run test:android:ui
```

These checks cover persisted settings, native response color updates and loading
accessibility; they do not establish physical-device or production-account acceptance.

Chat history reads do not set reply activity. The first read of a conversation
this device has never stored is labeled "Loading conversation…"; a stored
conversation opens from the device cache at once and only newer messages are
read from the server, following the shared
[conversation cache contract](../contracts/conversation-cache.md). Finished
messages live under `files/conversation_cache` in the iOS file layout; a
"Load earlier messages" row above the history reads older pages from the cache
first and from the server when the conversation start is not stored. Switching
account removes the cache and account deletion removes that account's part.
Foreground refreshes preserve the existing conversation without a loading row,
including a confirmed empty conversation. Thinking belongs only to an unfinished
reply, never a completed empty message. Sending still waits for history
synchronization so an unknown active run cannot receive a duplicate command.

Main Chat and all Conversations, including Gadget chats, show centered day headings
from message timestamps in the device's local Gregorian calendar: Today, Yesterday,
then English dates such as `Oct 16, 2026`. Missing or invalid timestamps stay
undated without splitting a known day. Headings belong to the existing keyed
message rows, so they do not create messages or unread counts. Loading an earlier
page preserves the visible message even when its same-day heading moves to that
page. Labels refresh at local midnight, foreground return and clock/timezone
changes while the screen is active; no background work is scheduled.

`ChatActivityTest` checks delayed history, active-run recovery and terminal stream
cleanup. `ChatActivityInstrumentedTest` checks loading/Thinking presentation.
`ChatLifecycleInstrumentedTest` uses the root runner's local fixture and covers
launch, activity recreation and background/foreground. Run both UI classes with
`IMPO_ANDROID_TEST_CLASS=ai.impo.ui.ChatActivityInstrumentedTest,ai.impo.ui.ChatLifecycleInstrumentedTest npm run test:android:ui`.
These emulator checks do not establish physical-device behavior.

### Development tools

Use JDK 17, Android SDK Platform 36, Android SDK Build Tools, platform-tools,
and an Android Emulator. The checked-in wrapper uses Gradle 8.13; the Android
Gradle Plugin is 8.13.2 and Kotlin is 2.3.10. The app targets API 36 and supports
API 28 and later. Health Connect remains optional and is checked at runtime.

On Apple Silicon, the emulator command uses the
`system-images;android-35;google_apis;arm64-v8a` image and creates `Impo_API_35`.
Install that image before running the command. The default emulator serial is
`emulator-5584`; `IMPO_ANDROID_SERIAL` selects a different running device.
`ANDROID_HOME` and `JAVA_HOME` can override the local SDK and JDK paths.

Install JavaScript dependencies from the repository root:

```sh
npm ci
```

Run the Android commands from the root as well:

```sh
npm run test:android
npm run build:android
npm run android:emulator
```

The debug APK is written to `android/app/build/outputs/apk/debug/app-debug.apk`.
Build output, local configuration, signing material and local recordings are
untracked. Android Studio can open the `android/` directory directly.

The local runner uses the `Impo_API_35` AVD on `emulator-5584`. It disables
host audio by default: this machine's CoreAudio backend hung the emulator when
opening input. The guest still provides virtual silence for AudioRecord service
and notification tests; bundled English/Mandarin WAVs verify real ONNX inference.
Use `IMPO_ANDROID_AUDIO` and `IMPO_ANDROID_GPU` to select supported emulator
backends before starting the AVD. Host microphone capture is not acceptance
evidence for a physical Android microphone. `IMPO_ANDROID_SERIAL` selects an
already configured emulator/device for launch and UI tests.

### Explore with local data

Run the fixture in one terminal:

```sh
npm run dev:android-fixture
```

Then install and launch the app:

```sh
npm run android:launch -- --fixture
```

The runner forwards emulator port 3011 to the loopback fixture and supplies a
DEBUG-only launch intent. The fixture uses `instant-dev-alice`, synthetic
records, real API validation/SSE transport and in-memory repositories. Its state
resets on restart. It never uses model keys, a remote database, real OAuth
accounts or real transcription. Sending “Hello Android” exercises rich Unicode
responses; a message containing “slow” allows explicit cancellation testing.

The fixture includes tasks and follow-ups, Brief cards/settings/sources,
memories/filtering/forgetting, 45 Rewind records/place labels/deletion, simulated
connector authorization, and checksum-bound audio uploads. Connector browser
pages explicitly identify themselves as synthetic development authorization.
Audio uploaded to this fixture receives a synthetic transcript; this verifies
transport, not speech recognition.

For an ordinary local backend, choose **Developer connection** on the debug
welcome screen and use `http://10.0.2.2:3001` for the host machine's API. Debug
connections accept only loopback/emulator hosts. Release builds do not expose
fixed development identities or permit cleartext API access.

### Configure your deployed account

Add the following to untracked `android/local.properties` (preserve any existing
`sdk.dir`). These are an API base URL and a public Clerk client key:

```properties
impo.apiUrl=https://your-impo-api.example
impo.clerkKey=pk_test_your_publishable_key
```

The API base URL excludes `/api/v1`. Matching Gradle properties can also be
supplied by the build environment. Configure the corresponding Clerk
application and your own API deployment. The app uses Clerk's native SDK for
Google and Apple sign-in/sign-up, email/password sign-in, session observation,
token refresh and sign-out. Email sign-in is for existing accounts; new users
can continue with Apple or Google. Enable email sign-in and passwords in Clerk
to use this entry point. Both Impo Clerk environments already expose password
sign-in and email password reset as of 2026-10-04.

The native password form handles email reset codes, new passwords, Device Trust
and MFA (email, SMS, authenticator and backup codes). Incomplete verification
cannot activate a session; the existing account/session flow remains authoritative.
Passwords and codes stay in memory, outside saved instance state and preferences.
Resetting a password signs out other sessions. `PasswordSignInTest` covers state
transitions; `PasswordSignInInstrumentedTest` exercises the Compose form with a
synthetic service. Production password login on physical Android remains unverified.

Enable the Native API and both social providers in your Clerk instance, including
their production web OAuth credentials. The pinned Clerk Android SDK 1.0.1 uses
`clerk://<applicationId>.oauth`; allowlist `clerk://ai.impo.android.oauth` for the
release app. Debug builds have a separate `.debug` application ID and callback.
The SDK supplies the matching manifest receiver and activates the native session
when authentication completes. Account Portal behavior in newer SDK documentation
uses a different API and callback; it does not describe this pinned version.
Browser dismissal alone does not establish a session or connector account.
All provider secrets, Clerk server keys, Rebyte, Composio, S3 and transcription
credentials remain on the server.

Apple's browser flow also needs a Services ID, a Sign in with Apple private
key, Team ID and Key ID in Clerk. Enabling native iOS Apple sign-in alone does
not supply those credentials. Production uses `ai.impo.signin` with the Clerk
domain and `https://clerk.impo.ai/v1/oauth_callback` as its return URL. Keep the
private key out of client configuration and source control.

### Signed releases

Android **0.1.40 (41)** was published on 2026-10-14 from `df4316a`, using
the original signing certificate. It keeps the conversation start final in
memory so "Load earlier messages" disappears at the first message even when
the file cache cannot record it. 0.1.39 (40), published earlier the same day,
added the device conversation cache: Main Chat and Conversations open from
stored messages, read only newer messages from the server and load earlier
pages on request. Android client unit tests passed (six `ConversationCacheTest`
cases) and the signed, minified APK passed the release pre-check; the public
download SHA-256 matches the release. Emulator cold-launch, physical-device
and production account sign-in checks were not repeated for these builds.
The iOS completed-session Recordings redesign is not part of the Android client.

Configure production public values in ignored `android/local.properties`:

```properties
impo.release.apiUrl=https://your-production-api.example
impo.release.clerkKey=pk_live_your_publishable_key
```

Release-specific values keep debug configuration independent. If omitted, a
release uses `impo.apiUrl` and `impo.clerkKey`; the release build still requires
a public HTTPS endpoint and a live Clerk publishable key. In the live Clerk
instance, enable the Native API, Google and Apple, and allowlist the exact
`clerk://ai.impo.android.oauth` callback used by the pinned SDK 1.0.1 and the
merged release manifest. Recheck SDK callback and registration requirements
when upgrading; newer Account Portal documentation uses a different flow.

Initialize a signing key once from the repository root:

```sh
npm run android:signing:init
```

This creates a persistent RSA signing key in PKCS12 format and private signing
properties under ignored `.local/android/release/`. The directory is restricted
to its owner; the keystore and properties have mode `0600`. Passwords are passed
to `keytool` through its environment and never printed. Back up both files
securely: installed apps can only update with the same signing key. Re-running
initialization preserves existing files and refuses an incomplete key setup.
Restore missing files from backup; do not replace an established release key.

Build a signed, optimized APK, increasing the version code for each publication:

```sh
IMPO_ANDROID_VERSION_CODE=3 IMPO_ANDROID_VERSION_NAME=0.1.2 npm run build:android:release
```

The APK is `android/app/build/outputs/apk/release/app-release.apk`, with package
`ai.impo.android`, minimum API 28 and target API 36. `impo.versionCode` and
`impo.versionName` in local/Gradle properties also supply version values; the
runner's environment values take precedence. Builds verify the expected
signing-certificate fingerprint and fail for missing or changed signing
material. `-Pimpo.signingProperties=/absolute/private/signing.properties` can
select a protected signing file on another build machine; `storeFile` paths
inside it are relative to `android/` unless absolute. Keep signing files out of
source control and never pass passwords as Gradle command-line properties.

Release builds disable debuggability and cleartext traffic, omit debug launch
identities and instrumentation audio, and include the same production Silero
model as the debug app. A signed build verifies packaging; it does not replace
live account/provider or physical-device acceptance.

Keep the Gson `TypeToken` class, subclasses and generic signatures in the
release shrinker rules. The pinned Clerk SDK uses Auth0 JWTDecode to read token
expiration; stripping that metadata makes valid cached tokens appear expired.
Before publishing authentication changes, use the signed, minified APK with a
dedicated production test account to check login, protected reads, cached-token
reuse, refresh after token expiry, and cold-start session restoration. Debug
instrumentation alone does not cover release shrinking.

### Google Play bundles

Build a signed Android App Bundle from the repository root using the same
production configuration and signing validation as the APK build:

```sh
IMPO_ANDROID_VERSION_CODE=45 IMPO_ANDROID_VERSION_NAME=0.1.44 npm run build:android:bundle
```

The bundle is written to `android/app/build/outputs/bundle/release/app-release.aab`.
Increase the version code for each upload. Uploading a bundle and saving an
internal testing draft does not submit the app for review or release it to testers.
Play App Signing controls the certificate on Play-delivered APKs separately from
the local upload signature; preserve compatibility with the existing website APK
when configuring the distribution key.

### Publish the Android download

The permanent download URL is **https://impo.ai/android.apk**. A private
Cloudflare R2 bucket, `impo-android-releases`, stores signed APKs. The existing
`impo-ai` Pages project serves only the download paths through
`site/_worker.js`; other requests retain normal website asset handling. Its
configuration preserves the existing `PR_DOCUMENTS` binding.

After building the signed release, run from the repository root:

```sh
npm run publish:android -- --check
npm run publish:android
```

`--check` validates only the local APK and prints its metadata. Cloudflare
access and checks against the current remote version/signature run during
publication.

The publisher snapshots and verifies the release APK, rejects debug signatures,
checks the package and increasing version code, and preserves the signing
certificate used by previous releases. It uploads an immutable version path,
downloads and verifies every byte, then updates `android/latest.json`. Finally
it downloads the permanent URL and verifies the SHA-256 again. Private local
receipts are saved under `.local/android/releases/`. A local lock prevents
parallel publication from this checkout. Publish one release at a time across
machines too; a detected change to the latest pointer stops promotion, but
this is not a distributed lock.

For the next release, increment the version code and keep the same signing key:

```sh
IMPO_ANDROID_VERSION_CODE=4 IMPO_ANDROID_VERSION_NAME=0.1.3 npm run build:android:release
npm run publish:android
```

Public release metadata is at https://impo.ai/android/latest.json. Versioned
files use `/android/releases/<versionName>-<versionCode>/impo.apk`; old versions
are retained. The permanent URL is not cached, while versioned files are
immutable. GET, HEAD and byte ranges are supported. A repeated publication of
the identical current APK verifies it without replacing anything.

Download handler or website changes require an authenticated Cloudflare CLI:

```sh
npm run test:android:downloads
npm run deploy:android:downloads
```

This deploys the full `site/` directory to production Pages with the required R2
bindings. Keep Wrangler bundling enabled so the shared download module is
included. APK-only releases do not need a website deployment.

## Code boundaries

```text
app/ui/          Compose navigation/screens, native rich text and Brief export
app/data/        Account-scoped settings, authentication and screen coordination
app/nativebridge/ AAC voice capture, microphone/VAD, durable Rewind, location, device tools
client/          Android-independent Kotlin protocol/recovery library and tests
```

`client/` owns DTOs, OkHttp commands and SSE decoding/reduction, token refresh,
message retry identity, conversation recovery, cancellation, Rewind history
hydration and signed-file transfer. It has no Compose, Activity, Clerk or native
permission dependency. `app/` owns presentation and Android lifecycle/permission
boundaries. Provider protocols and model calls remain on the server.

The UI uses ViewModels, StateFlow, lifecycle-aware collection and Navigation.
DataStore keeps account-scoped local preferences. Native upload batches and
device receipts use atomic private files; WorkManager retries immutable uploads
independently of the recording service. Account changes cancel old subscriptions
and native dispatch; another account never uploads a previous account's audio.

## Included behavior

| Area | Android implementation |
| --- | --- |
| Main Chat and Conversations | Streamed replies, progress, Unicode/Markdown, history recovery, saved retries, explicit cancellation, isolated task conversations and follow-ups; native hold-to-talk with release to send and slide up to cancel. |
| Rich responses | Markdown/headings/lists/code/GFM tables, offline LaTeX, horizontal overflow, copy and native text selection frozen during streaming. |
| Feed | Editions, dates, sources, deletion, time/locale/city settings; complete paginated PDF and PNG sharing through FileProvider. |
| About you | Agent profile → About you, category folders, Health memories and forgetting; original recording sources keep voice-ownership review and place labels. |
| Rewind library | Session list, local sync state, live chapters, notes, full transcript, speaker names, citation sources and durable note questions. |
| Gadgets | Owned paired gadgets, live connection status, gadget conversations, renaming and removal. Bluetooth provisioning is not implemented on Android. |
| Rewind capture | Center Rewind/Stop button between Feed and Gadgets, first-use recording explanation and per-session length selection, user-started microphone foreground service, ongoing pause/stop notification, a session length that pauses and interruptions never extend, bundled Silero VAD, WAV segments and durable upload batches. |
| Rewind transfer | SHA-256-bound exact-file PUT, owned upload manifests, matching acceptance receipts before cleanup, WorkManager retry and Wi-Fi-only preference. |
| Device context | Optional recording-time coarse place resolution; no coordinates in uploaded context. Read-only Calendar Provider, Health Connect and Contacts tools with explicit permission checks. |
| Connections | Optional onboarding connections; discover/search the server shelf, browser authorization, status refresh and disconnect. |
| Account and settings | Clerk access; server-restored onboarding, agent name/look and display name; durable pending profile changes; permission explanations, privacy/terms/support, sign-out and notification settings. |

Native device tools use `impo_list_calendar_events`, `impo_get_health_summary`
and `impo_search_contacts`; installed iOS aliases remain valid. See the
[native tool contract](../contracts/native-device-tools.md) for units,
provenance, unknown/permission states and overlapping sleep intervals. The server
advertises only capabilities from the device attached to the message. Missing
Health data is never silently turned into zero activity or permission denial.

Rewind records only after the user starts the microphone foreground service.
On Android 10 and later, temporary system silencing keeps that recorder alive
and shows **Rewind waiting for microphone**. It continues automatically when
Android restores input, including in the background. The recording callback
tracks silencing without polling the audio service for every frame. Confirmed
speech is sealed before the gap; unavailable samples are discarded, and speech
afterwards retains its actual timestamp in the same session. Location capture
pauses during the gap and restarts only if still enabled and permitted.

Pause still requires explicit Resume. Stop, account changes and the original
session deadline prevent automatic continuation. Permission loss, recorder
failures and process termination still require user recovery; Android 9 has no
system-silencing API. The app does not restart capture on boot or from an
unrestricted background job. Upload retry is a separate, durable task. Optional
location and Health Connect use their own permission boundaries.

`NativeControlsInstrumentedTest` exercises real system microphone silencing on
the API 35 emulator, repeated background continuation of the same recorder,
manual Pause/Resume and Stop. `EchoPipelineTest` checks saved speech and gap
timestamps. These checks do not establish physical calls, another app's audio
priority, Bluetooth routing or manufacturer-specific background behavior.

### iOS parity update — 2026-09-30

Reviewed today's iOS additions through `caf5358` and shared backend changes in
`e344097`, following the initial Android implementation in `8311c9b`.

| iOS addition | Android behavior |
| --- | --- |
| Whole-composer hold-to-talk | Hold an empty composer for 350 ms, release to send once, or slide up 65 dp to cancel. A tap edits normally; nonempty drafts retain native selection. Audio levels and transcription status are visible. |
| Voice lifecycle fixes | Native AAC recording. Permission approval requires a fresh hold; navigation, backgrounding and account changes cancel unreleased capture. Rewind and voice input share microphone exclusion. Released Chat commands have their own account-scoped durable lifecycle. |
| Returning account recovery | `GET/PATCH /profile` restores onboarding, agent name and shared avatar indices. Display names use existing Brief settings. Pending writes survive process death; responses from old login sessions cannot update the new session. |
| Optional native Contacts | Explicit read-only permission and account-specific opt-in; requested searches return bounded matching contact details, never a bulk address-book upload. Revocation stops capability advertisement and execution. |
| Onboarding connections and slogan | Onboarding and Gadget introductions use “A proactive agent, always around you.” Rewind and source availability are prominent; native and external connections are optional before entering Chat. |
| Citation links and Chat city context | Shared server behavior already applies to Android. Native Markdown renders source links; the server uses fresh Brief location, never a city inferred from a time zone. |
| Apple Reminders | No universal Android provider. Android does not advertise the iOS reminder tools; external task services are available only when returned by the server's connector directory. |
| iOS custom avatar photo | Photo bytes are device-local on iOS. Android preserves its available avatar for remote index 6; built-in avatars share identical wire indices and existing Android choices migrate once. |

### iOS parity update — 2026-10-01

Reviewed iOS changes after Android 0.1.1 (`808a859`) through `b28f955`.

| iOS addition | Android behavior |
| --- | --- |
| Server voice transcription | MediaRecorder captures mono 16 kHz AAC in MP4; both clients use the shared Gemini transcription routes. No installed speech recognition service is required. The composer displays a waveform while held, then a pending transcript bubble. |
| Atomic Chat voice messages | Persist the exact clip, message ID, device and clock context before requesting acceptance. Retry the same command after an uncertain response or process restart; accepted transcript receipts replace the bubble without sending a second text message. Silence clears the rejected clip. |
| Tasks and busy Chat drafts | Use transcription-only requests. Task input sends through the normal task command; busy Chat appends the transcript to the draft. Leaving the view cancels this draft request, while released Chat acceptance continues for the signed-in account. |
| Stable empty Rewind history | Show initial loading until a successful timeline fetch, then keep the confirmed empty state visible through refreshes and errors. |
| Removed payment step; steady scenario pager | Android already has no payment step or scenario pager, so no corresponding change is needed. |

Voice recordings stop at two minutes or the 2 MiB upload limit, release the
microphone, and wait for the finger to release or cancel. Short or silent holds
are discarded. Capture files are removed after conversion to immutable bytes;
uncertain Chat commands remain in the private, account-scoped outbox until
accepted history is recovered. Server voice audio is not retained or added to
Rewind. Transcription requires a network connection and the server's Gemini
configuration; the composer discloses this processing.

## Validation

| Root command | Boundary |
| --- | --- |
| `npm run test:android:client` | Kotlin/JVM protocol, SSE, auth, retry, recovery and account isolation. |
| `npm run test:android` | Client tests plus app non-UI unit tests: native inputs, capture batching/receipts, rich parsing/selection and export pagination. |
| `npm run build:android` | Debug app compilation/package. |
| `npm run lint:android` | Android lint. |
| `npm run test:android:ui` | Boots the emulator, starts its own local fixture, reverses port 3011 and runs native/Compose instrumentation. Stop a manually started fixture first. |
| `npm test` | Existing server/Swift/protocol regressions; does not itself compile Android. |
| `npm run test:devices` | Persistent neutral and legacy device capabilities, ownership, Session selection/rotation, claims, revocation and receipt recovery. |

The client-only command needs JDK 17 but no Android SDK. With a manually running
fixture, `IMPO_ANDROID_FIXTURE_URL=http://127.0.0.1:3011 npm run test:android:client`
also runs the production-router contract integration; changing that URL
invalidates Gradle's test cache.

To isolate an instrumentation failure, set `IMPO_ANDROID_TEST_CLASS` to a fully
qualified test class, optionally followed by `#methodName`, before running
`npm run test:android:ui`. Omit it for the complete acceptance suite.

Verified on 2026-10-01 with JDK 17 and `Impo_API_35` (Android 15, arm64):

- Debug APK build and Android lint passed.
- 149 non-UI unit tests passed: 69 protocol/client and 80 app/native cases.
- The opt-in production-router contract integration passed separately.
- All 29 instrumentation tests passed with no skips. They cover onboarding,
  streamed chat/cancel, tasks/follow-ups, Brief evidence and complete PDF/PNG
  export, memory forgetting, Rewind history/date jumps/labels/deletion, saved
  preferences, browser authorization return/disconnect, native text selection,
  Markdown/math, hold-to-talk gestures/cancellation/session teardown, server profile
  recovery after clearing the local cache, microphone notification controls,
  Calendar/Contacts permission and provider reads, immediate native opt-out, and
  actual Silero inference on English/Mandarin audio and silence. New voice checks
  cover pending acceptance across navigation/recreation, silence cleanup,
  transcription-only task flows, native AAC encoding and capture-file cleanup,
  busy-reply cancellation, and task input. Empty Rewind refreshes retain their layout.
- All 81 server unit tests, server typecheck and 9 download-handler tests passed.

The emulator uses the local synthetic fixture described above. It validates
client transport and native UI behavior, not production OAuth, model responses
or real transcription. Test reports are generated under each module's
`build/reports/` directory.

Before claiming hardware parity, check a physical microphone, lock-screen
capture, interruptions, long offline queues, geocoding/location, Calendar
Provider data, Contacts matches, server transcription/languages,
Health Connect availability/grants and account switching. Voice gesture tests
inject a recorder, and server-flow tests use deterministic synthetic clips.
Separate instrumentation checks native AAC recording and temporary-file cleanup
with emulator silence; none of these proves physical speech recognition.

Replies can deliver files. A file card downloads an account-scoped copy through
the authenticated API and opens a native viewer, with sharing as a fallback.
Downloads validate the complete byte count before becoming available. Settings
also supports account deletion with two confirmations and durable cloud cleanup.
The Android app does not yet include attachments/camera uploads,
diary generation.
Web remains planned.

## Optional updates

Each cold launch checks the public APK release metadata. A newer compatible
build offers **Update** (opens the signed download in a browser) and **Later**.
Dismissal survives navigation, activity recreation and foreground return.
Offline or failed checks silently leave the app usable. Publishing through
`npm run publish:android` also updates the version check automatically. See the
[shared update contract](../contracts/app-releases.md).

## Remote notifications

FCM data messages use four native channels: Main Chat replies, Conversation updates,
Triggers and Feed. The server supplies the same title and body used by iOS, including
clear completion/failure wording. Brief alerts say “You have a brief”. Settings category switches sync to the per-user server JSON; Android's
notification permission and channel controls remain additional gates. The app
reports foreground presence, suppresses foreground presentation, deduplicates
events, rejects expired or old-account routes and revokes registration before
sign-out. The same [notification policy](../contracts/notifications.md) applies
to iOS. Task schedules use the shared [task schedule contract](../contracts/scheduled-tasks.md).

Build configuration comes from ignored `local.properties` entries
`impo.firebase.projectId`, `impo.firebase.senderId`, `impo.firebase.apiKey`,
`impo.firebase.appId` (release) and `impo.firebase.debug.appId` (debug). Register
the exact package IDs `ai.impo.android` and `ai.impo.android.debug` in Firebase.
These are client identifiers, never the server service-account credential.
Without this configuration, category preferences still sync; FCM registration
stays disabled. Never put an FCM service-account JSON or APNs key in the app.

Run `npm run test:android:client` for route/transport checks and
`IMPO_ANDROID_TEST_CLASS=ai.impo.notifications.PushInstrumentedTest npm run test:android:ui`
for category synchronization, native foreground/expiry/account suppression,
deduplication and notification tap handling against the local fixture. Injected
messages verify native behavior; they do not prove real FCM or physical delivery.

### Notification polish release — 2026-10-01

Android **0.1.4 (5)** is published at [impo.ai/android.apk](https://impo.ai/android.apk),
with the original signing certificate. This version includes shared notification
copy, independent notification tap destinations, account deletion with two
confirmations, and delivered-file download/open/share support.

Four emulator notification tests passed, including malformed payloads and two
event IDs whose integer hashes collide. A real FCM message reached the synthetic
Android emulator account and displayed “You have a brief” / “Tap to read it.”
The signed APK cold-launched and both immutable and permanent download URLs
passed complete SHA-256 verification. Physical-device and production-account
acceptance remain unverified.

## Rewind speakers

Rewind details also show anonymous speaker turns with Choose/Change, Not sure,
None of these is me and passage exclusions. The server uses only confirmed
personal speech in Memory and Brief. See the [speaker contract](../contracts/echo-speakers.md).
Run `IMPO_ANDROID_TEST_CLASS=ai.impo.ui.EchoSpeakersInstrumentedTest npm run test:android:ui`
for selection, exclusion, relaunch and revocation against the synthetic fixture.
This does not establish physical microphone or real conversation accuracy.

## Triggers

Chat sidebar → Triggers supports one-time, daily and weekly plans, explicit time zones,
editing, pause/resume, deletion and paged run history. Chat can also create plans.
Each run opens an ordinary Task conversation. Settings → Notifications has a
separate Triggers switch. Schedules require a live server with Temporal.

## Brief guidance

Feed uses the shared [structured content contract](../contracts/brief.md) for
action lists, ready updates and connection suggestions. Preferences control next
steps, connection suggestions and the visibility of updates in earlier briefs.
Feature and occasion preferences remain saved for older editions, but their
controls are hidden because the morning agent no longer generates those cards.
Rewind-ready posts remain visible; push alerts have a separate Notifications
setting. Existing suggestions can be hidden indefinitely or for a week. Legacy
Chat actions fill an editable draft and preserve existing text unless the user
confirms replacement; they never send automatically.

Mode Settings synchronize `Balanced` and `Power`. The UI describes each tier's
benefit without exposing provider or model names.
Current clients identify their catalog to the API; older builds keep their disabled
preview instead of displaying the wrong model.

## Client actions

Main Chat can offer Open link, Open video and Get directions cards. Android
uses App Links through `ACTION_VIEW` and builds Google Maps directions from the
same typed contract as iOS. Cards execute only after a foreground tap and restore
from owned message history. See [capabilities v1](../contracts/capabilities.md).
Timers and additional system actions are future adapters, not enabled features.

Product icons use the Web Lucide source on all platforms. See `docs/icons.md` and run `npm run icons:check` when changing glyphs.

## Generated interfaces

Chat and task replies use AGenUI 1.6.0 for native forms and sandboxed offline
HTML games. Root build/test helpers fetch its checksum-pinned AAR and include
the required runtime dependencies. The upstream release supports arm64-v8a;
other ABIs show the card summary if the native engine cannot load. Run the
focused emulator checks with
`IMPO_ANDROID_TEST_CLASS=ai.impo.ui.GeneratedUIInstrumentedTest npm run test:android:ui`.
See the [generated UI contract](../contracts/generated-ui.md) for the spec,
server persistence and current limits. No physical-device or deployed-account
acceptance is implied by these emulator checks.

## Visual system

All product screens follow the Manus design language already used in Rebyte: neutral light/dark surfaces, system typography, black/near-white primary controls and blue links. System appearance remains live; explicit Light and Dark choices stay local to the device. Native permissions and application behavior are unchanged by the visual theme.

## Rewind and iOS UI alignment

The Android library uses the same session-oriented structure as iOS. Each row is
one complete recording, not an upload batch. Local sessions waiting for registration
remain visible. The list supports pull to refresh, foreground polling, an explicit
Earlier Rewinds action and retry without losing loaded history. Empty sessions are
filtered without hiding the cursor for earlier pages.

Opening a session shows its live chapters while it is processing, then its summary,
highlights, chapter timeline, topic sections and comparison tables. Speakers can be
named, removed or selected from saved account names. Revision conflicts refresh the
session while preserving the editor. Named speaker badges and numbered source links
match the iOS reader. Sharing uses Android's share sheet. Transcript opens a separate
reader backed by the complete session transcription, including uncited speech;
partial transcription and failed recording retries remain explicit.

Ask about this note uses the existing attachment and hold-to-talk composer. Its
initial command is persisted per account and note before sending. Uncertain retries
preserve the exact message ID, time context, attachment IDs and note ID. Definitive
rejection retains the editable draft. A completed request cannot navigate a different
reader or account. Previous question conversations remain accessible from the note.

The floating dock, sidebar, typography, light/dark colors, agent profile, About you,
settings groups and visible Conversations/Triggers/Today terms follow iOS. Protocol
identifiers remain unchanged. Android permission sheets, foreground recording
notifications, Health Connect and file/share pickers remain native. Gadgets lists
existing account pairings and opens their conversations; initial Bluetooth pairing
still requires iOS. Subscriptions use Google Play and the shared account plan.

See [Rewind sessions](../contracts/echo-sessions.md),
[Rewind Notes](../contracts/echo-notes.md), and
[Rewind questions](../contracts/echo-questions.md).

Validation uses the local API fixture and Android emulator. This does not establish
production-account acceptance or physical microphone, background capture, Bluetooth
or battery performance. UI work does not publish a release or update the saved
Google Play internal-testing draft.

## Impo Pro and Google Play

Android follows the iOS paywall: it opens only from Plan, selecting Power, a
Rewind length over one hour, or the Gadgets launch offer. Startup and onboarding
never open it. Free/Pro badges identify the current plan; Free keeps Balanced
and one-hour Rewinds. Gadgets includes the same four hardware concepts and the
six-month Pro offer, with the same launch and eligibility limits as iOS.

Billing Library 9.1.0 reads the localized monthly price from Google Play.
Purchase and restore send the token to Impo; only its verified answer changes
Pro. Foreground recovery, pending approval, unavailable Play, cancellation,
account changes and an existing subscription have explicit states. The original
store manages cancellation, so an iOS subscription remains usable on Android
without another purchase, and vice versa. No credentials are bundled in the app.

Run `npm run test:android` and
`IMPO_ANDROID_FREE_PLAN=1 IMPO_ANDROID_TEST_CLASS=ai.impo.ui.ProPlanInstrumentedTest,ai.impo.ui.ProPlanNavigationInstrumentedTest npm run test:android:ui`.
The debug package differs from the Play package; use a signed Play-eligible
build and license tester for real billing. See the
[subscription contract](../contracts/subscriptions.md) and
server configuration.

## Structured morning Feed (local implementation, 2026-10-16)

Feed renders action lists, ready updates and connection suggestions. Checklist
completion syncs through the server, supports undo and survives reopening.
"Reply with Impo" opens one independent empty conversation with source context;
it does not send a message or mark an item done. Connection actions use the
platform's setup screen. The Morning Brief preference controls the once-per-day
check in the saved time zone, on the first check within three hours of the selected
time; the hourly wake-up still has 50–70-minute jitter.
See [the Feed contract](../contracts/brief.md).
Local protocol/fixture tests do not establish live model quality or push delivery.

## Today navigation and Gadget status (2026-10-16)

Today is the user-facing name for Feed, including its sidebar entry, preferences
and notification category. API routes and existing notification channel IDs stay
compatible. Gadget Connected labels use semantic green in light and dark modes
across the list, native detail dialog and conversation header. Offline and
incomplete setup remain neutral; failed status reads show Connection unknown. Native Android Back dismisses Gadget dialogs
and returns from the conversation. Rename and Remove use Material controls;
Remove requires a destructive confirmation and preserves conversation history.

The existing `IconNavigationInstrumentedTest` checks icon-only accessibility,
touch targets, light/dark navigation and native Gadget Back behavior.

Active hold-to-talk uses a blue gradient that fades upward into the conversation,
pale prompts and waveform, and transparent controls over the blue. Dark mode
uses a deeper blue; sliding up changes the same surface to semantic red. The
existing `VoiceComposerInstrumentedTest` records both appearances for held and
cancel-armed states while checking release, cancellation and account/lifecycle
boundaries with a synthetic recorder. Physical microphone acceptance is separate.


## Rewind microphone recovery — 0.1.57 (58)

On Android 10 and later, temporary system silencing keeps the existing recorder
alive and displays **Rewind waiting for microphone**. Recording continues in the
same session when Android restores input. Confirmed speech is saved before the
gap; unavailable samples are discarded without changing later timestamps.
Manual Pause/Stop, account ownership and the original session deadline remain
authoritative. Recorder errors and process termination still require recovery.

`EchoPipelineTest` covers audio continuity and gap timestamps.
`NativeControlsInstrumentedTest` covers real OS silencing, repeated background
continuation and explicit Pause/Resume/Stop on API 35. Physical calls, other
apps' microphone priority, Bluetooth and manufacturer behavior remain unverified.
