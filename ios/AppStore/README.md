# App Store preparation — 2026-10-01

## Current copy — 2026-10-16

Use **A proactive agent, always around you.** as the exact current branding
line. The App Store subtitle uses **Your proactive agent** within its character
limit; the complete line appears at the start of the description and in the
screenshot artwork. Existing feature and support copy stays unchanged.
The dated release records and uploaded screenshot receipts below describe
earlier versions; they do not confirm publication of the current copy.

App: Impo (`ai.impo`, App Store Connect ID `6816377222`). As of **2026-10-14**, formal version **1.0** is `PREPARE_FOR_SUBMISSION` with build **106** selected; the rejected submission `b24fd9e9-44b6-4158-a2f2-4bc090da1ed0` is `UNRESOLVED_ISSUES` until the owner resubmits. The release setting remains `AFTER_APPROVAL`. Earlier preparation records below are historical.

## TestFlight 1.0 (138) — 2026-10-16

Build `5b13d6f6-ce15-40f2-8ddc-52179aa09784` is `VALID` and
`IN_BETA_TESTING` for internal Team and Impo Public Beta. English test notes,
group access and the public TestFlight update feed were read back. External
beta review passed; this release did not submit formal App Store review.

The app now retains device-read recovery cards in Main Chat. Continue runs the
saved read on the original device after the user returns; an uncertain response
can retry the same command without starting a second read. Initial chat loading
recovers from delayed history and account restoration, new replies below the
viewport have a counter, and Gadget actions remain accessible at large text
sizes. The removal confirmation explains that the conversation is kept.

The archive source is `3ee96cf`; test-only followup `c8fc336` updates two stale
Today URL expectations to match the shipped API. All 810 tracked iOS files in
the frozen source matched integrated main `c5b79a8`. It preserves build 137's
Today/navigation, generic device tools, Feed, Watch and voice UI changes.
All four app/extension bundles use build 138. The matching production backend
was verified before upload: `server-v2026.10.17.2`, API 151 and Worker 143.

Validation passed: 254 native cases, then all 3 Today model cases after the
test-only correction; 6 native cases remain skipped. The 4 recovery UI cases,
large-text Gadget case, unread light/dark case and 2 recovery API cases passed.
Frozen-source comparison, secret checks, archive/export, distribution signing,
production configuration and resource checks passed. A fresh iPhone SE Release
simulator passed light/dark startup checks with screenshot inspection. Physical
device permissions, background behavior and paired Watch checks were not
repeated. Private receipts: `.local/device-recovery-release-20261016/ios/`.
IPA SHA-256: `243edbf7d746f29ea5cef5e2a6ba2654d057392b14388011f0b614251f2c5064`.

## TestFlight 1.0 (131) — 2026-10-15

Build `771577ae-bf2c-4bca-98f1-dff6742853f9` from frozen source `99f30a5` is
VALID and IN_BETA_TESTING for internal Team and Impo Public Beta. External beta
review is APPROVED; all four registered external testers have access. English
test notes and the public update feed were verified.

The iPhone tab now opens Rewind history directly; About you is on the agent
page. Notes and transcripts use regular-weight speaker badges with spacing.
The Watch app and complication share `group.ai.impo.watch`, verified in both
distribution signatures and provisioning profiles. All four app/extension
bundles use build 131.

Validation passed: 4 native speaker tests, 4 focused phone UI cases, 1 Watch
UI case, frozen-source hashes, archive/export, distribution signing, production
configuration/resource checks, and a fresh iPhone SE Release simulator cold
launch with screenshot inspection. Physical microphone/background and paired
Watch validation remain outstanding. This release did not submit formal App
Store review. Private receipts: `.local/release131/`.

## Submission prepared — 2026-10-15 (build 129, Impo Pro)

Formal version **1.0** now carries build **130** (`8116fe9a-eb05-4b89-a944-bce00ae4227b`,
with Impo Pro, the purchase verification fix and the Rewind wording; build 129 was selected first). A draft review submission
(`8063999d-c09e-4c2e-bd6a-2c9702a7e89d`) holds three items, all Ready to Submit:
version 1.0, the "Impo Pro" subscription group and the subscription
`ai.impo.pro.monthly` (review screenshot uploaded); **Submit for Review** is enabled. The rejected submission
`b24fd9e9-44b6-4158-a2f2-4bc090da1ed0` was canceled so the version could join the
new draft. The owner presses **Submit for Review**.

Metadata updated through the API from `metadata.en-US.json`: description with
Rewind wording, the Impo Pro paragraph (price, auto-renewal, Terms) and no
source-code line (the repository is private); promotional text; keywords;
App Review notes for build 130 (3,911 characters, Pro test path included, same
review account and HealthKit attachment). App Store Server Notifications
(production and sandbox) point at `https://api.impo.ai/apple/notifications`.

Apple required an Apple Watch screenshot because build 129 embeds the Watch app:
one `APP_WATCH_SERIES_10` capture (416 × 496) of the Watch home screen from the
watchOS 27 Simulator was uploaded. The six iPhone screenshots are still the
earlier set and remain a Guideline 2.3.3 risk. Receipts: `.local/impo-pro/`.

## TestFlight 1.0 (108) — 2026-10-14

Build `8fa5322c-0d80-4108-b269-d70bf5afc420` is `VALID` and
`IN_BETA_TESTING`, with internal Team access and English test notes verified
through App Store Connect. The frozen source is commit `5b7e24c`, with no
working-tree source overlays.

Generated UI cards in Main Chat and Conversations now show **Full screen** at
the top right. Opening and closing preserves form values and local HTML state,
dismisses the keyboard and keeps controls accessible at large text sizes.
Generated input text uses an adaptive foreground color in Dark mode.
The separate server prompt preference for UI over downloadable files is
committed but was not deployed by this TestFlight release.

Validation passed: 190 native tests (7 skipped), the two focused full-screen
UI tests before packaging, source hashes, secret scans, archive/export,
distribution signing, production configuration, resource/DEBUG exclusion
checks, and a fresh iPhone SE Release simulator cold launch with screenshot
inspection. The iPhone app, Live Activity, Watch app and Watch complication all
use build 108. Physical-device checks were not repeated.
Private artifacts and receipts: `.local/release108/`.
IPA SHA-256: `f2522c6bec6d72bd03cac1c254057a5c8283e797a80de6163532519d0693ed34`.
No external beta or App Store review was submitted by this release.

## TestFlight 1.0 (107) — 2026-10-14

Build `3f046dc1-d1b6-47fe-bd24-a9fca16f6f4e` is `VALID` and
`IN_BETA_TESTING`, with internal Team access and English test notes read back
through App Store Connect. The frozen source is commit `44df42f`, with no
working-tree source overlays. Completed code is pushed to GitHub `main` and
`account-local-isolation`.

This release aligns iOS typography and spacing with Rebyte through the shared
ManusUI package. Tool activity stays in one updating summary line; empty Rewind
sessions are hidden and the microphone notice is aligned. It also includes the
latest Watch face entry and CSV-based Health data handling. The iPhone app,
Live Activity, Watch app and Watch complication all use build 107.

Validation passed: 190 native tests (7 skipped), 13 relevant UI cases across
focused runs, public-tree/history secret scans, distribution signing and
production configuration/resource checks, and a fresh iPhone SE Release
simulator cold launch with visual inspection. Physical microphone, prolonged
background recording and paired Watch validation were not repeated.
Private artifacts and receipts: `.local/release107/`.
IPA SHA-256: `da57f33b04f99b00b3d52ac2a8f53dc7efc63d5492d53276bea90d261a72cd69`.
This release did not submit external beta or App Store review; the formal
version's separate build 106 resubmission preparation is recorded below.

## Resubmission prepared — 2026-10-14

Formal version **1.0** now carries build **106** (`cf8d180a-ca54-45ea-acdf-9098c267180f`,
`VALID`, not expired, pre-release version 1.0) instead of the rejected build 60;
Apple moved the version from `REJECTED` to `PREPARE_FOR_SUBMISSION` on that change.
Submission `b24fd9e9-44b6-4158-a2f2-4bc090da1ed0` remains `UNRESOLVED_ISSUES`
and was **not** resubmitted; the owner resubmits from App Store Connect.

Both rejection items are addressed in build 106:

- Guideline 4: the frozen 106 source has no `SoftUpgrade` and nothing in the
  app target references the release feed; only the client package keeps the
  parser for older installed builds.
- Guideline 2.5.1: the Apple Health card (Settings → Connections, and the
  first-time Connections step) is titled "Apple Health" with the subtitle
  "HealthKit · Read-only", lists the readable categories and states that Impo
  never writes to Health.

App Review Information now has the build 106 notes from `metadata.en-US.json`
(3,960 characters; read back) and one attachment, `healthkit-identification.png`
(Apple allows a single attachment): the Connections card in light and dark
appearance captured by `HealthConnectionUITests` on the iOS 26.5 simulator, and
the owner's physical-iPhone screenshot of a heart-rate answer. The notes
describe the 106 navigation (Main Chat, Feed, Rewind button, Gadgets, Memories;
sidebar Conversations and Triggers; gear Settings). Reviewer credentials are
unchanged. Private receipts: `.local/app-store-resubmit-106/`.

Still open before resubmitting: the six store screenshots were rendered from
the pre-restyle UI (serif paper theme, Chat/Brief/Rewind/Tasks/Memories bar) and
no longer match build 106; Guideline 2.3.3 asks for screenshots that show the
app as it is. Re-capture and re-render them, or accept the risk. Apple also
asked for a physical-device screen recording; a screenshot composite was
provided instead.

## TestFlight 1.0 (100) — 2026-10-13

Build `2f2173dc-eab7-45a3-aedf-e2ec6ee75a11` is `VALID` and
`IN_BETA_TESTING`, with internal Team access verified through App Store Connect.
The iPhone app, embedded independent Watch app and Live Activity all use build
100. This release combines Recordings notes and complete transcription, records
locally until the session ends, and imports queued Watch recordings as separate
sessions. It includes the notification-opening crash fix and the UI fixes below.
App and TestFlight feedback contact email is `info@impo.ai`.

Release archive/export, distribution signatures, production configuration,
embedded Watch permissions, source hashes and Release simulator cold launches
passed. Existing native and Recordings UI tests cover the changed behavior; the Rewind
contract suite passed again. Matching production API 98 and worker 90 are live.
Physical long background recording and paired Watch transfer remain unverified.
Private artifacts and receipts: `.local/release100/` and
`.local/echo-completed-release/`. No external beta review or App Store review was
submitted, and no source commit was created.

## UI fixes — 2026-10-13 (included in TestFlight)

Removed the automatic iOS update check, startup alert and its Update button for
all users. Updates are managed through the App Store or TestFlight. The existing
public release feeds remain available to earlier installed builds.

Settings now uses `info@impo.ai` and provides a Discord support link. Android,
Web/Desktop and the public support/privacy/terms source use the same email.
The iOS changes are in TestFlight 100, and the website/Web email update is live.
Android 0.1.34 (35) and Apple Silicon Desktop 0.1.10 (10) now include the contact
changes in their published native downloads. Apple Health
controls identify HealthKit and read-only access; final disclosure copy,
physical-device validation and App Review resubmission remain pending.

## Rejection investigation — 2026-10-13

App Review tested **1.0 (60)** on **iPad Air 11-inch (M3)** and reported two issues:

- **Guideline 4 — Design:** the update button does not open the app's App Store page directly. At investigation time, `SoftUpgrade.swift` mapped the verified StoreKit sandbox environment to the TestFlight channel, whose destination is a public beta invitation. The update code and release parser had identical hashes in build 60, build 96 and local source. The live TestFlight feed advertised build 96; the App Store feed had `latest: null`. This is a likely explanation for the reported destination; the review device's StoreKit environment was not observed. The local removal is described above.
- **Guideline 2.5.1 — Software Requirements:** the interface does not clearly identify its HealthKit functionality. The Apple Health card lists steps, active energy, heart rate and sleep, but does not name HealthKit or clearly connect those data to the app's health functionality. Its copy is unchanged from build 60. The implementation uses HealthKit, not CareKit. Apple's message permits a physical-device screen recording showing an existing disclosure and asks that the recording be included in review notes for future submissions.

Before resubmission, verify the removal of the update prompt, make the HealthKit purpose explicit in the visible connection/onboarding UI, and verify both flows on a physical device. Update the review walkthrough and screenshots for the chosen replacement build. TestFlight approval of build 96 does not resolve the formal submission's rejection.

The public API confirmed the version, selected build, submission state and beta status. The rejection text was read from the signed-in App Review page. No Apple settings, reply or submission were changed, and no product fix was made during this investigation. Private evidence: `.local/app-review-audit-2026-10-13/`.

## Submission fields completed — 2026-10-04

Selected the latest uploaded build, **1.0 (60)**, after verifying `VALID`,
`APP_STORE_ELIGIBLE` and not expired. The owner confirmed free download pricing
and permission to use the third-party content the app displays. Saved
`USES_THIRD_PARTY_CONTENT` and a permanent free price with USA as the existing
base territory. API readbacks confirmed the selected build, content declaration,
one free base price and 174 free automatic territory prices. Review credentials
and notes remain populated and match the dedicated account.

The live version was already configured for automatic release after approval;
this operation preserved that setting. No review submission was created.
Availability still returns HTTP 404 through the public API and remains a
separate unverified setting. Private receipts: `.local/app-store-submit-setup/`.

## TestFlight 1.0 (60) — 2026-10-04

Build **60** is `VALID` and `IN_BETA_TESTING` for the internal **Team** group.
It includes email/password sign-in, password reset, Device Trust/MFA continuation
and the personal agent wording. English test notes and group membership were read
back through App Store Connect. Signing, production configuration, entitlements,
minimum OS versions and release resource checks passed for the archive and IPA.
The uploaded IPA is SHA-256 `9d6962ff55fd751c9ebf2d9ea0764298a604b1c15628112f6fbf2d60ecd82e6e`.
Private source snapshot and receipts: `.local/release60/`. External beta review,
the public update feed and formal App Store submission were not changed.

## Dedicated review account — 2026-10-04

Created a production account reserved for Apple review, `appreview@impo.ai`, with
a generated password and no connected personal accounts. App Review and
TestFlight Beta App Review both have `demoAccountRequired` enabled and the same
username/password in their private sign-in fields. Exact API readbacks matched.
The public App Store and TestFlight descriptions now explain email/password
sign-in for existing accounts; review notes describe build 60, login, optional
setup and city prompts, and the feature walkthrough. Credentials are excluded
from public descriptions and tracked files.

Clerk Client Trust is bypassed only for this dedicated review account, so a
reviewer does not need access to an email inbox. Global production authentication
settings remain unchanged. A fresh iOS Simulator running a Release build of the
frozen build 60 source passed production password login, a real Chat reply,
sign-out and repeat login without a verification code. Production profile,
conversation and task API access also passed, including the completed reply.
This was not a physical-device TestFlight test. The account remains available;
private credentials and evidence are in `.local/app-review/`.

## Product terminology update — 2026-10-04

This earlier release used **personal agent** consistently. Its English subtitle was **Your personal agent**; the description, keywords, review notes and TestFlight description were updated through the Apple API and read back. Posters 01 and 05 were rendered with that wording; the Connections screen was recaptured from the original native screenshot checkout with the matching copy change for poster 06. All six uploaded screenshots were `COMPLETE`, in numbered order, with checksums matching the local files. Visual inspection and OCR found no older product terminology in the six posters.

The website, privacy policy and terms now use the same terminology. Native iOS labels and accessibility text ship in TestFlight 1.0 (60); Android and server copy still require their next release or deployment. Reviewer access, review notes, build selection, Content Rights and pricing from the historical audit below are now resolved; the remaining submission checks still apply. Build 60 is selected but has not been submitted for formal review.

## Read-only readiness audit — 2026-10-03

Live App Store Connect API reads confirm that the listing is prepared, but the app is not ready to submit:

| Area | Verified state |
| --- | --- |
| Formal version | `1.0`, `PREPARE_FOR_SUBMISSION`, manual release; selected build is null and there are no review submissions. |
| Latest uploaded candidate | `1.0 (59)`, `VALID`, `APP_STORE_ELIGIBLE`, internal `IN_BETA_TESTING`, non-exempt encryption false. This is not an App Review approval. |
| Screenshots | Six English 1320 × 2868 images in `APP_IPHONE_67`, all `COMPLETE`, with no delivery errors. Every source checksum and file size matches the committed artwork. The build 59 archive targets iPhone only. |
| Listing | English name, subtitle, description, keywords, promotional text, copyright, Productivity/Lifestyle categories, support and privacy URLs are present. Public website, support, privacy and terms pages return HTTP 200. |
| Icon and age rating | Apple exposes a 1024 × 1024 App Store icon. Age answers and the 13+ override are saved; territory ratings vary. |
| Review access | Contact fields are populated. `demoAccountRequired` is true, but both credential fields are empty. A working reviewer access path remains unresolved. |
| Review notes | Still contain preparation text, refer to build 48 and incorrectly say scheduled tasks are not implemented. Replace with verified instructions for the chosen build. |
| Content Rights | `contentRightsDeclaration` is null. |
| Price and territories | Availability and detailed price reads return HTTP 404. The API exposes a price-schedule wrapper and USA base territory, but no actual configured prices could be verified. Confirm and complete these settings before submission. |
| App Privacy and account agreements | The October 1 evidence records publication of 16 data types. Current publication and account agreement status were not verified: the public API schema has no App Privacy questionnaire endpoint, and the supplementary browser session requires login. |

No App Store Connect data was changed during this audit. No in-app purchases or subscription groups are configured. Screenshot artwork was visually inspected, but a complete comparison with the final submission build and physical-device sign-in, deletion, microphone/background and notification acceptance remain outstanding. Private API receipts are in `.local/app-store-audit-2026-10-03/`.

## Listing and artwork

The English listing in `metadata.en-US.json` is the source for name, subtitle, description, keywords, promotional text, URLs and review notes. Slogan: **A proactive agent, always around you.** The character-limited subtitle is **Your proactive agent**. Product categories are Productivity and Lifestyle. Support and privacy pages are public on impo.ai.

Six 1320 × 2868 iPhone screenshots use the paper/forest-green brand and actual native app screens populated with synthetic review-safe content. `screenshots/source` contains the original simulator captures; `render-screenshots.swift` composes the phone frames and editorial copy. Run `swift ios/AppStore/render-screenshots.swift` from the repository root. `screenshots/contact-sheet.png` is the overview. The earlier six-asset set was uploaded in numbered order to App Store Connect and all reached `COMPLETE`. The current local artwork uses “A proactive agent, always around you.” and has not been uploaded by this change. The source captures were refreshed on 2026-10-16 from the current build 141 source on an iPhone 17 Pro iOS 26.5 simulator. They use existing native UI tests with synthetic content and show the current icon-only navigation, Today, Rewind, Conversations and About you. The Conversations poster uses the current sidebar capture; the separately retained task-detail capture visibly identifies offline Demo mode and is not rendered into the poster set. The initial capture suite passed 3 of 4 cases; an outdated full-screen About you dismissal in the existing navigation test was corrected and that case passed on rerun. These captures do not validate a production account, physical permissions or background behavior.

## Privacy and age rating

The published privacy questionnaire declares 16 data types, linked to the user, used for App Functionality; relevant context types also have Product Personalization. No tracking or advertising purpose is declared. Types: name, email address, health, fitness, coarse location, contacts, emails/text messages, photos/videos, audio, customer support, other user content, search history, user ID, device ID, product interaction and other diagnostics. Reassess when providers or collection change.

The native privacy manifest describes these categories and required-reason uses for app-private UserDefaults, container file timestamps and elapsed event timing. Both clients disclose AI processing before onboarding proceeds. Age answers include health/wellness and infrequent medical information, with a 13+ override matching the terms. These are disclosures, not an assurance of App Review acceptance.

## Account-deletion delivery

Account deletion is committed as `9073c14`. It passed real PostgreSQL and Temporal integration checks, native iOS confirmation/isolation tests, both client build/test suites, and a production synthetic-account cleanup canary across PostgreSQL, S3, Turso, Rebyte and Temporal. The initial backend rollout used `instant-api:46` / `instant-worker:44`; the subsequent file-download release is live as `instant-api:47` / `instant-worker:45`. The native change, explicit AI-processing consent, and delivered-file previews are included in **TestFlight 1.0 (48)**, source `c548657`. Apple processed this build as VALID and it is available to Team; it is attached to Impo Public Beta with external beta review pending. This is a TestFlight release, not an App Store submission.

## Password login preparation — 2026-10-04

- Source now includes native email/password sign-in and password reset on iOS and
  Android, plus Device Trust and MFA continuation. Apple/Google signup remains.
- Clerk production and development configuration was read back: password and
  email reset strategies are already enabled. Production Device Trust is enabled;
  instance settings remain unchanged. The dedicated review account now has the
  per-user Client Trust bypass described above.
- iOS development-account authentication and reset are validated separately from
  production review access. TestFlight **1.0 (60)** includes this change and is
  available to the internal Team group.
- The production reviewer account and private Apple sign-in fields are complete.
  The fresh-client password and returning-account flows passed against production
  on iOS Simulator. Physical-device TestFlight acceptance remains outstanding.

## Remaining submission checks

- Build **1.0 (60)** is selected at the owner's request and includes account deletion, explicit AI-processing consent, file downloads and password login. The existing live release setting is automatic after approval.
- Content Rights and free pricing are complete with owner confirmation. Confirm release availability separately; the public API still returns HTTP 404 for that resource.
- Keep the dedicated review account active and its credentials synchronized in both App Review and TestFlight Beta App Review. If deletion is exercised with this account, recreate and revalidate reviewer access before review continues.
- Verify two-step deletion with a disposable account on physical iOS and Android, including Apple authorization revocation or the documented manual fallback, stopping an active Rewind recording, relaunch after a lost response, and completed cloud cleanup. Automated checks cover confirmation, ownership, receipts and cleanup retry; physical OAuth remains unverified.
- Verify final production login, background microphone/Live Activity, optional permissions, notifications and final screenshot-to-binary accuracy. New users may need account context and the next background cycle before Brief and Memories have content.
- Keep secrets in server-side Secrets Manager. Signing files, API tokens, reviewer passwords and release logs remain untracked. Do not put them in this directory.

Official review references: [Review Guidelines](https://developer.apple.com/app-store/review/guidelines/), [account deletion](https://developer.apple.com/support/offering-account-deletion-in-your-app/), [Apple token revocation and missing grants](https://developer.apple.com/documentation/technotes/tn3194-handling-account-deletions-and-revoking-tokens-for-sign-in-with-apple), [App Privacy](https://developer.apple.com/app-store/app-privacy-details/), and [screenshot specifications](https://developer.apple.com/help/app-store-connect/reference/app-information/screenshot-specifications/).
