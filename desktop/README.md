# Impo Desktop

Version **0.1.33 (33)** was published on 2026-10-16 from `1c88f47`. It uses the
confirmed slogan **A proactive agent, always around you.** and adds the two-step
Mac permission guide, System Settings animation, helper dragging/Finder fallback,
truthful grant status and explicit helper recovery. Developer ID signing,
notarization `38f2480a-c191-4e27-9bf8-e8a7384d2b11`, staples, Gatekeeper and
full remote DMG/ZIP hashes passed. Build 32 receives the update; build 33 returns
204. The packaged app matches all 110 renderer files and compiled main/preload;
56 Desktop and 78 Web checks, focused main/preload/permission acceptance and the
production sign-in bootstrap passed. Physical screen capture and keyboard/mouse
still require user-controlled Screen Recording and Accessibility grants; synthetic
checks do not establish physical control. Receipts:
`.local/mac-computer-access-20261016/`.

## Steering an active reply

Main Chat and existing conversations accept new text or voice instructions while
a reply runs. Sending interrupts the older reply and retains its context.
Unconfirmed messages retain their original request ID for safe retry. See the
[steering contract](../contracts/steering.md) for cancellation, ownership and recovery behavior.


An Electron client for the existing Impo agent. It reuses the React Web
client and executes device functions in the Electron main process. Rebyte owns
agent execution; this app contains no model runtime or provider credentials.

Download the signed and notarized [Mac app](https://impo.ai/mac.dmg) for Apple
Silicon on macOS 13 or later. Web and Desktop share the same Astryx controls,
including text fields and the chat composer.

Version **0.1.32 (32)** was published on 2026-10-16 from `2685dd8`. The shared
Web/Desktop conversation renderer uses local Today/Yesterday/date headings,
keeps original timestamps, and preserves visible message bodies through older
pages and concurrent replies. Browser/Electron Light/Dark, narrow, midnight and
timezone checks passed, with 78 Web and 37 Desktop unit checks. Developer ID
signatures, notarization `ba15dc66-d91e-4ea1-a64e-a6f4d232fa84`, staples,
Gatekeeper, package hashes, public DMG/ZIP hashes and production sign-in bootstrap
passed. Build 31 receives the update; build 32 returns 204. Physical permissions,
installed-app upgrade and signed-in production-account acceptance were not
repeated. Receipts: `.local/chat-day-separators-20261016/web-desktop/`.

Version **0.1.31 (31)** was published on 2026-10-16 from frozen client source
`54676d3`, matching the integrated device-recovery implementation on main.
It adds explicit recovery of supported device reads, cold-start chat restoration,
unread-message navigation and stable Gadget details, while retaining the simpler
sidebar and phone-download dialog. Developer ID signing, Apple notarization
(`43a435e5-3449-4afa-8644-0b936f140944`), staples, Gatekeeper and full remote
DMG/ZIP hashes passed. Build 30 receives the update; build 31 receives 204.
Both typechecks, 65 Web tests, 37 Desktop tests, focused Electron recovery checks,
package verification and the production sign-in bootstrap passed. Physical
permissions, production-account device actions and installed-app upgrade were
not revalidated. Receipts: `.local/device-recovery-release-20261016/web-desktop/`
and `.local/every-platform-release-20261016/`.

Version **0.1.30 (30)** was published on 2026-10-16 from `4558154`. The sidebar
keeps five daily destinations and one Settings entry; Tools and Apps contain
management, phone-download QR codes and the ready-update action. This release
also includes microphone permission recovery and native window/lifecycle fixes.
Developer ID signing, Apple notarization (`13308d19-1cc3-4709-858c-0fb4824acd34`),
staples, Gatekeeper and full remote DMG/ZIP hashes passed. Builds 28 and 29 receive
the update; build 30 receives 204. Focused Electron and light/dark/narrow browser
checks passed, as did the packaged-content and production login-bootstrap checks.
Physical microphone/TCC changes, installed-app upgrade and physical phone scans
were not tested. Receipts: `.local/sidebar-navigation-20261016/`.

Version **0.1.24 (24)** was published on 2026-10-16 from `9d21230` with Rewind
on this Mac: the Rewind page's Notes view records what plays on the Mac together
with the microphone and uploads it as a `desktop` session (below). Developer ID
signing, Apple notarization (`6fc2eff7-f2ec-45eb-b890-32d9da543736`), staples,
Gatekeeper and remote DMG/ZIP hashes passed; the packaged helper and app carry
the audio-input entitlement. Build 23 receives the update; build 24 receives
204. Both type checks, 41 Web tests, 15 Desktop tests, package verification and
a fresh-profile production sign-in bootstrap passed. Not verified: a real
recording on a Mac with Screen Recording and the microphone granted. The server
accepts the `desktop` source since the server release of `3650c1f` (API task
definition 143, 2026-10-16 15:20Z). Receipts: `.local/desktop-release-24/` and `.local/mac/releases/0.1.24-24/`.

Version **0.1.22 (22)** was published on 2026-10-16 from `c8e8a58` with Rewind
Note tables, chapter tones and the Rewind page name. Developer ID signing, Apple
notarization, staple, Gatekeeper and remote DMG/ZIP hashes passed. Build 21
receives the update; build 22 receives 204. Both type checks, 41 Web tests, 9
Desktop tests, package verification and a fresh-profile production sign-in
bootstrap passed; a real account login in the packaged app was not retested.
Receipts: `.local/desktop-release-22/` and `.local/mac/releases/0.1.22-22/`.

Version **0.1.21 (21)** was published on 2026-10-15 from `271c583`, with the
current Rewind and voice-message wording in the shared renderer. Developer ID
signing, Apple notarization, staples, Gatekeeper and remote DMG/ZIP hashes passed.
Build 20 receives the update; build 21 receives 204. Both type checks, 41 Web
tests, 9 Desktop tests and a fresh-profile production sign-in bootstrap passed;
the sign-in screenshot and packaged content were inspected. Full account login,
installed-app upgrade and OS permissions were not retested. Receipts:
`.local/desktop-release-21/` and `.local/mac/releases/0.1.21-21/`.

Version **0.1.20 (20)** was published on 2026-10-15 from `185546e`. Connections
now opens authorization links in the system browser through the native bridge,
fixing the incorrect blocked-popup error. Developer ID signing, Apple
notarization, staple, Gatekeeper, immutable DMG/ZIP hashes and the permanent
download passed. Build 19 receives the update; build 20 receives 204. The
packaged renderer and native bridge contain the fix. Synthetic Electron
authorization checks passed; real provider-account authorization and installed
app acceptance remain unverified. Receipts: `.local/desktop-connections-release-20261015/`
and `.local/mac/releases/0.1.20-20/`.

Version **0.1.17 (17)** was published on 2026-10-14 with the Rewind name and
shared feature artwork. The packaged renderer matches the deployed Web bundle.
Developer ID signing, Apple notarization, staple, Gatekeeper, immutable/permanent
DMG and updater ZIP hashes passed. Build 16 receives the update; build 17 receives
204. Physical-device and production-account behavior was not repeated. Receipts:
`.local/rewind-rename/` and `.local/mac/releases/0.1.17-17/`.

Version **0.1.15 (15)** was published on 2026-10-14 with steering for active
Main Chat and Conversation replies. Text and voice input stay available during
a reply; sending stops that reply and continues with the new instruction.
Developer ID signing, Apple notarization, staple, Gatekeeper, immutable DMG/ZIP
hashes, the permanent download and the update offer to build 14 passed.
Shared Web behavior passed automated tests and a real browser fixture check;
the packaged Mac app was not cold-launched with a production account.
Receipts: `.local/steering-release/` and `.local/mac/releases/0.1.15-15/`.

Version **0.1.16 (16)** was published on 2026-10-14 from `a263512`. Copying a
reply now works: the renderer may write to the clipboard for the bundled
client's origin (`clipboard-sanitized-write`), while every other permission
stays denied; a CDP-dispatched click in the production-mode main process put
the text on the macOS pasteboard. The bundled Web client also shows one
in-place activity line while a reply runs instead of stacked steps, and its
Rewind note reader gains People (speaker naming), the full Transcript,
Conversations from the note and "Ask about this note…". 0.1.15 (15), published
by the steering rollout, added reply steering; 0.1.14 showed the chosen agent
avatar on replies; 0.1.13 fixed the conversation start; 0.1.12 added the
device conversation cache. The existing Developer ID identity, Apple
notarization, staple, Gatekeeper checks, DMG/ZIP download hashes and the
update feed (build 15 is offered 0.1.16, build 16 receives 204) passed. Nine
Desktop tests, 37 Web tests and both type checks passed. The packaged app was
not cold-launched with a production account. Receipts:
`.local/desktop-iteration-20261014/` and `.local/mac/releases/0.1.16-16/`.

## Build and run

Run from the repository root with Node 22 or later:

```sh
npm install
npm run build:desktop
npm run desktop:mac-helper  # macOS, requires Xcode command line tools
npm run dev:desktop
npm run pack:desktop
```

The macOS helper builds arm64 and x86_64 by default. For a local Apple Silicon
build, use `ARCHS=arm64 npm run desktop:mac-helper`. The local macOS package uses
an ad-hoc signature. For public Apple Silicon distribution, use
`npm run build:mac:release` and `npm run publish:mac` from the repository root.
They require a Developer ID Application signing identity and the private ASC
environment, and publish a notarized DMG through the same Pages/R2 service as
Android. See [the release contract](../contracts/app-releases.md#mac-downloads).
Windows/Linux distribution remains unimplemented.

## Desktop interaction and recovery

Chat microphone access belongs to **Impo**, separately from the **Impo Computer
Use** helper used by Rewind. The owned main app page may request audio input;
cameras, embedded frames and foreign pages remain denied. macOS still requests
and enforces its own microphone consent. If access is blocked, the composer
offers **Open Settings** and an explicit retry. Returning from Settings checks
the permission again without starting a recording. Browser clients explain
their site and OS permission controls. Typed drafts remain account-scoped.

Native **Settings…** and Command-comma open the current page's settings overlay;
closing it preserves the conversation and draft. Initial computer connection
errors show a retry action, and old account handshakes finish cleanup before a
new account connects. Right-click menus expose native editing, link and image
actions. The Go menu and platform navigation shortcuts provide Back/Forward.

**Settings → General → Apps → Impo on your phone** opens a dialog with locally bundled iPhone/TestFlight and
Android/APK QR codes. Download links use the native browser bridge; the current
page and draft remain in place. Closing restores focus, and opening native
Settings dismisses the download dialog before showing Settings.

The app restores normal window bounds and maximized state, fitting them to the
currently connected displays. Corrupt geometry never prevents startup, and
fullscreen is not restored automatically. Renderer crashes, preload failures
and sustained hangs pause computer access and offer an explicit reload. A short
stall that resolves does not prompt; recovery cancels a pending hang dialog.

This pass reviewed the local Multica desktop implementation (`065b5c173`) for
settings navigation, window restoration, context menus and renderer recovery.
Impo implements these behaviors independently and keeps its existing native
permission boundaries. Multica's reviewed source did not contain a microphone
capture or native microphone-settings flow, so it does not validate ours.
See Desktop reliability for process boundaries,
the reference review and focused Electron verification commands.

## Updates

The installed version is visible in **Impo → About Impo** and
**Settings → General → Apps**, including the release build number.

Packaged Mac builds check `https://impo.ai/mac/update?build=<CFBundleVersion>`
10 seconds after launch and every 6 hours. Squirrel.Mac, Electron's built-in
updater, downloads a newer stapled archive in the background and rejects one
whose code signature does not match the installed app. After the download, a
**Restart to update** button appears in Settings → General → Apps and in the
menu-bar menu. The app restarts only when the user clicks it. Unpackaged and
non-Mac builds never contact the feed. Version 0.1.8 and earlier have no
updater and must be updated once from the download page.

The packaged Web client is served locally at `https://impo.ai/app/` inside
Electron. Requests outside `/app/` retain their normal HTTPS destination, so
Clerk and the fixed Impo API keep their existing origin. No arbitrary remote
page receives a privileged preload. The sign-in screen uses Clerk's Electron
provider and a bundled, sandbox-compatible preload. Google/Apple sign-in opens
the system browser and returns through `impo-desktop://app/`. The app does not
copy browser cookies. The user completed production sign-in on 2026-10-10;
the corresponding desktop installation was also confirmed in the production
device registry.

Connections opens each service's HTTPS authorization link in the system browser
through the isolated preload and main process. It does not create a renderer
popup or require browser popup permissions. The main process validates the link
and calling frame; the Connections page checks the server for completion.
Browser launch failures appear as a retryable connection error.

Clerk Native API must be enabled for the same production instance as the Web
publishable key. It must allow origin `https://impo.ai` and native redirect
`impo-desktop://app/` (including the trailing slash). With production Clerk
credentials provided securely in the server environment, run
`node scripts/configure-desktop-auth.mjs --check`; `--apply` preserves existing
entries and records the prior configuration privately. It refuses development
keys. These two production entries were configured and read back during this
implementation. The root development `.env` targets a different instance.

`npm run test:desktop:auth` checks the live Clerk sign-in bootstrap without
credentials. `IMPO_AUTH_PROBE_GOOGLE=1 npm run test:desktop:auth` also verifies
Google sign-in initiation and the native redirect. The test intercepts browser
launch and does not log in to an account. macOS callback delivery through the OS
requires a packaged app with its registered URL scheme.

## Local fixture

Use three root terminals:

```sh
npm run dev:web:fixture
VITE_IMPO_FIXTURE=1 IMPO_WEB_API_ORIGIN=http://127.0.0.1:3041 npm --workspace @impo/web run dev -- --port 5186
IMPO_DESKTOP_DEV_URL=http://127.0.0.1:5186/app/settings IMPO_DESKTOP_API_ORIGIN=http://127.0.0.1:3041 npm run dev:desktop
```

Development overrides accept loopback HTTP only and are ignored by packaged
builds. The fixture uses synthetic account data. `npm run test:desktop:ui` uses
these first two servers, a temporary profile, the real renderer and real preload.
It saves a screenshot to `.local/desktop/desktop-settings.png`. It never injects
system input or requests OS permissions.

`npm --workspace @impo/desktop run test:today` checks Today naming, Gadget status,
Rename/Remove dialogs, native back/forward navigation, narrow icon-only navigation
and recording feedback in both appearances. It uses an isolated profile and
synthetic microphone data, with no OS permission request. Its defaults are Vite
on port 5189 and the fixture on port 3047; override `IMPO_DESKTOP_DEV_URL` and
`IMPO_DESKTOP_API_ORIGIN` to use the servers above. Screenshots and the focused
check's output are saved under `.local/today-ui/`.

With the same two servers running, `npm run test:desktop:connections` checks the
real renderer, preload and main process with synthetic connector responses and
an intercepted browser launch. It covers status refresh, browser/API failures,
invalid authorization links and untrusted IPC callers, and saves
`.local/desktop/connections.png`. It does not authorize a real provider account.

## Rewind on this Mac

The Rewind page's Notes view, inside the Desktop app only, starts a Rewind
recorded on the Mac: what plays on the machine — a meeting heard in headphones
included — mixed with the microphone, for 1, 2, 3 or 8 hours (longer than an
hour needs Impo Pro, as on iPhone). The helper **Impo Computer Use** records:
the system audio comes from ScreenCaptureKit under its Screen Recording grant
(macOS 13 or later), the microphone under its own Microphone grant, which the
first start requests. Without Screen Recording the recording is the microphone
alone; without either it does not start and says why. Parts of a minute
(16 kHz mono AAC, as the iPhone writes them) go up as they finish; the live
note opens from the page while it records; stopping ends the session once the
last part has its receipt. Sign-out and quit stop the recorder and leave the
session to the server's abandonment timer; parts still on disk upload with the
next recording on this Mac. See [Rewind sessions](../contracts/echo-sessions.md),
Recording on the Mac. The helper and the app carry the audio-input entitlement
(`resources/entitlements.mac.plist`, `mac/computer-use/Entitlements.plist`) so
the hardened runtime allows the microphone.

## Computer access

Settings → This computer provides chosen folders, file access, commands, screen
sharing, keyboard/mouse control and browser links. All capabilities start off.
Access starts paused on each sign-in or app launch. Resuming restores the enabled
capabilities; enabling a capability requires a native confirmation. Keyboard and
mouse control lasts ten minutes and requires screen sharing. It is revoked by
pause, sign-out, lock, suspend or expired authentication heartbeat.

The menu-bar action and Ctrl/Command + Shift + Escape stop computer access.
Closing the window hides it; quitting stops execution. Shell cancellation kills
the process group. A short native input action already in progress may finish;
stop prevents subsequent actions. Commands run with the user's OS privileges,
not a directory sandbox, and require approval of their exact text each time.
File creation also requires approval and never replaces an existing file.

File reads accept regular UTF-8 text, bound output, resolve real paths and reject
symlinks leaving the chosen roots. These checks are not an OS sandbox against a
concurrent local process changing the directory tree. Credentials are not
forwarded to command subprocesses. Shell output is bounded to 8,000 stdout and
4,000 stderr characters, with a 30-second timeout.

On macOS the copied Swift helper, **Impo Computer Use**, owns Accessibility and
Screen Recording. The settings buttons open its OS permission request. The app
leaves Gatekeeper/quarantine decisions to macOS. Linux Wayland computer control
is rejected; the imported operator supports X11 and Windows but has not been
accepted on those platforms in this change.

The helper is bundled with Impo, not a second app to launch from Finder. Its
permission status remains unknown until the helper answers; the main app's
permissions never stand in for it. Resuming with screen sharing enabled starts
the helper before registering screen or input capabilities. Settings → This
computer shows a two-step guide with an animated example, the actual grant
status, buttons to open the matching macOS settings, and a draggable copy of
the bundled helper's icon. The drag sends only that fixed app bundle to macOS;
**Show in Finder** provides a keyboard-accessible fallback. Reduced motion
keeps the example still. The example never represents an actual grant.

After an explicit permission request, leaving and returning to Impo within
five minutes checks permission status once. A Screen Recording return restarts
the helper only when Rewind is idle. Accessibility returns and returns during
Rewind only read status. **Retry Computer Use** remains available to restart
the helper explicitly. Repeated retries share one restart, wait for a pending
permission request, and never enable a capability. Finish an active Rewind
before retrying because the same helper owns that recording. Errors and missing
permissions are shown beside the relevant controls. Download quarantine metadata remains intact;
LaunchServices applies the operating system's trust decision.

When diagnosing duplicate macOS entries, compare the running bundle path,
identifier and signing requirement. Retired local ad-hoc helpers can have the
same label as a signed release. Remove only verified inactive build artifacts
and unregister only known stale application paths; never reset all LaunchServices
or TCC permissions. Keep the installed app in Applications and preserve its data.

## Protocol and storage

The Web session renews an in-memory token. Main registers the installation's
enabled functions, polls owned invocations, claims each one, records uncertainty
before execution and saves an immutable receipt before posting its result. Lost
acknowledgements replay that receipt. A crash with uncertain side effects never
causes automatic re-execution. Receipts and preferences are stored privately
under Electron userData, scoped by account. API session tokens remain in memory.
Clerk's longer-lived client token is stored separately with Electron safeStorage
OS encryption. When secure encryption is unavailable, it stays in memory;
Linux's plaintext `basic_text` backend is never used. Corrupt or undecryptable
authentication storage returns to sign-in.

Main-chat messages capture `deviceId` in their existing durable outbox. Tasks,
scheduled runs, other browsers and other devices do not automatically gain this
computer's capabilities. Remote device selection is a separate feature.

Screenshots use owned attachment preparation and signed S3 upload, not a large
base64 tool result. The worker copies the validated image into the Rebyte
environment at the receipt's stable path before submitting the result. The agent
can inspect it with `list_files`/`read_file`. Input requires the latest capture ID,
unchanged display geometry and a capture less than 60 seconds old. One action
consumes that capture. Only the primary display is supported in this contract.

See [desktop functions](../contracts/desktop.ts) and
[native device protocol](../contracts/native-device-tools.md). Apply the new
Drizzle device capability check with root `npm run db:push` and deploy the API
and worker before distributing this client. Screenshot transport also requires
the existing attachment storage configuration. The desktop backend and expanded
capability constraint were deployed on 2026-10-10 (API revision 80, worker
revision 73). Future client distributions must keep this server prerequisite.

## Validation

```sh
npm run typecheck
npm run typecheck:web
npm run typecheck:desktop
npm run test:server
npm run test:web
npm run test:desktop
npm run test:devices
npm run test:desktop:ui
npm run test:desktop:auth
npm run test:desktop:connections
```

Tests cover strict input shapes, folder escapes, shell cancellation, durable
receipts, revocation, account isolation, owned image transfer, real
API/PostgreSQL/Rebyte-protocol dispatch and local file execution. UI acceptance
uses synthetic accounts and covers native callback routing and encrypted token
storage. Live Google sign-in initiation returns successfully, and production
sign-in was completed by the user. A production canary ran the desktop executor
against a temporary file and synthetic image, through the real API, PostgreSQL,
S3 and Rebyte agent. It verified file content, image interpretation, ownership
and cleanup. It did not capture the user's screen or inject OS input. Real OS
permission prompts and actual keyboard/mouse control remain unverified. See
[NOTICE](NOTICE) for copied code and modifications.

## Visual system

All product screens follow the Manus design language already used in Rebyte: neutral light/dark surfaces, system typography, black/near-white primary controls and blue links. System appearance remains live; explicit Light and Dark choices stay local to the device. Native permissions and application behavior are unchanged by the visual theme.

## iOS navigation and branding

Desktop and Web use the iOS names: Main Chat, Today, Gadgets and Rewind, with
Conversations as the fifth sidebar destination. A single Settings footer opens
preferences, account controls and Tools (Connections, Triggers, Browser and
authorized Admin access). General → Apps contains the phone-download popup and
the restart action when an update is ready. Rewind opens Notes first, with
Rewinds and About you alongside it. Existing Rewind bookmarks still open the same
notes. Gadget pages use the account-owned list and conversation endpoints, retain
offline conversation access, and show device details separately. Bluetooth setup
and background Rewind recording remain on iPhone.

Main Chat and every opened Conversation keep their finished messages in the
renderer's IndexedDB for the app origin, under the
[conversation cache contract](../contracts/conversation-cache.md) shared with
iOS, Android and Web. Reopening the app or returning from another page shows
the stored history at once and fetches only newer messages.

The application artwork comes from the iOS AppIcon. `npm run desktop:icons` on
macOS generates a transparent, inset macOS icon and full-color menu-bar artwork.
The Dock, Finder, About panel and computer-use helper use the same brand. The
menu-bar mark is not a monochrome template and retains its green body and orange
dot in both appearances. Generated assets are committed for packaging on all hosts.

## Device request recovery

Version 0.1.31 adds persistent Main Chat device requests, explicit continuation on the original registered computer, safe same-command retry after an uncertain response, and chat restoration. Browser clients show original-device guidance. The release also includes bounded cold-start history recovery, unread-message counts and narrow Gadget layout fixes. Server recovery endpoints must be deployed before publication.
