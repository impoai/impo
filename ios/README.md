# Impo for iOS

Version **1.0 (147)** was published on 2026-10-17 from `55b98d3` to internal
and public [TestFlight](https://testflight.apple.com/join/Wgkx6k3V). Gadget
connection text and dots now use the reviewed success green in light and dark;
offline and unknown states remain muted. The focused Gadget UI test passed
in both appearances. Signing, all four bundle versions, frozen source inputs
and Apple availability were verified. Physical-device behavior was not
re-tested. Receipts: `.local/release147-connection-green/`.

The native Swift client for Impo. The SwiftUI app targets iOS 18 and later;
the reusable networking package is independent of the UI.

```text
App/                       SwiftUI app, native tools, widgets, and UI tests
Brand/                     Shared iOS, Live Activity and Watch feature artwork
Packages/InstantClient/     HTTP/SSE client, device dispatch, and protocol tests
Tools/                     Isolated development and device-validation utilities
```

Start with the [app guide](App/README.md) for building, signing, local API setup,
and the boundary between live features and demos. Read the
[client package guide](Packages/InstantClient/README.md) and
[shared contract](../contracts/README.md) for the protocol implementation.

From the repository root, run `npm test` for host verification or
`npm run test:ios` for Swift protocol tests on a temporary iOS Simulator.
The Xcode scheme and Swift package retain their existing `Instant` and
`InstantClient` identifiers; the product name is Impo.

## Rewind release

Version **1.0 (119)** was published on 2026-10-14 to all internal and external
TestFlight groups. Rewind replaces the Echo feature name and uses shared artwork
in the app, Live Activity, Watch and all four watch-face complication families.
Existing recordings, shortcut identities and legacy echo links remain compatible.
Apple processing and external beta review passed; all four registered testers
have access. Distribution signatures, embedded artwork and a fresh Release
Simulator launch passed. Physical Watch faces and production-account recording
delivery remain separate checks. Receipts: `.local/release119/`.

## Rewind speakers

Rewind details also show anonymous speaker turns. Choose your voice, leave it
uncertain, mark yourself absent, or exclude individual passages. Selection is
recording-specific and is shared with Android through the
[speaker contract](../contracts/echo-speakers.md). `EchoSpeakerUITests` uses the
synthetic fixture on port 3018 to verify selection, exclusion, relaunch and
revocation. Physical microphone and real conversation accuracy remain separate
acceptance checks.

The Rewind reader also provides a **People** row for manually naming session-wide
voices. Tap a label to enter a name or search the account's saved names. The
Note, citations, shared text and full Transcription use the saved names. This
does not confirm the user's voice or enroll a voice identity. See the
[speaker-name contract](../contracts/echo-speaker-names.md).

## Brief guidance

Today uses the shared [structured content contract](../contracts/brief.md) for
action lists, ready updates and connection suggestions. Checklist completion
syncs through the server and supports undo. Item actions open a dedicated
conversation with source context; opening it does not send a message or complete
the item. Connection actions open the corresponding setup screen.

Preferences control next steps, connection suggestions and the visibility of
updates in earlier briefs. Feature and occasion preferences remain saved for
older editions, but their controls are hidden because the morning agent no longer
generates those cards. Rewind-ready posts remain visible; push alerts have a
separate Notifications setting. Morning Brief runs at most once per local date,
on the first hourly check within three hours of the selected time.

Existing suggestions retain hide-for-a-week and dismiss actions. Legacy Chat
actions fill an editable draft and preserve existing text unless the user confirms
replacement. These local changes require coordinated release; protocol and
fixture checks do not establish live model quality or real push delivery.

Mode Settings synchronize `Balanced` and `Power`. The UI describes each tier's
benefit without exposing provider or model names.
Current clients identify their catalog to the API; older builds keep their disabled
preview instead of displaying the wrong model.

## Client actions

Main Chat can offer Open link, Open video and Get directions cards. The iOS
adapter opens HTTPS links through the system and builds Apple Maps directions
from typed destinations. Cards execute only after a foreground tap and restore
from owned message history. See [capabilities v1](../contracts/capabilities.md).
Timers and additional system actions are future adapters, not enabled features.

## Visual system

All product screens follow the Manus design language already used in Rebyte: neutral light/dark surfaces, system typography, black/near-white primary controls and blue links. System appearance remains live; explicit Light and Dark choices stay local to the device. Native permissions and application behavior are unchanged by the visual theme.

## Rewind Notes

Rewind has Notes and Recordings views. Notes display a read-only overview, topic
chapters and supported decisions, actions or open questions. Each paragraph links
to original speaker text and its recording. Notes refresh on return to the screen;
pull to refresh on iOS or use Refresh on Android. Web and Desktop refresh visible
notes automatically. Only finished notes appear; generation and retry state stay
on the server. Scrolling near the end automatically appends earlier notes without
a load-more button. A failed page keeps existing notes and offers a retry at the
bottom; the list stops requesting pages when there is no next cursor.
No new recording permission is needed. See [Rewind Notes](../contracts/echo-notes.md).
