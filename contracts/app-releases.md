# Optional app updates

The current iOS app does not check for updates or show an update prompt. Users
manage updates through the App Store or TestFlight. The iOS feeds and publisher
below remain available for older installed builds that still check them.

On each process's first foreground launch, Android checks public release
metadata once. Navigation, login, activity recreation and foreground return do
not repeat the check. A higher build number shows **Update available**, with
**Update** and **Later**. Back/outside dismissal is also supported on Android.
Dismissal lasts for the process lifetime; a new cold launch checks again.
No update is downloaded or installed automatically. There is no minimum allowed
app build, forced update, blocking loader or account dependency.

The public release service runs in the existing Cloudflare Pages download
Worker on `impo.ai`, backed by the private release R2 bucket. It is independent
of the authenticated conversation API and sends no account token or identifier.
These GET routes return JSON with `Cache-Control: no-store`:

- `/app-releases/android-apk.json`
- `/app-releases/ios-testflight.json`
- `/app-releases/ios-app-store.json`

```json
{
  "schemaVersion": 1,
  "platform": "ios",
  "channel": "testflight",
  "latest": {
    "version": "1.0",
    "build": 49,
    "minimumSystemVersion": "18.0",
    "url": "https://testflight.apple.com/join/Wgkx6k3V",
    "expiresAt": "2026-12-30T00:00:00Z"
  }
}
```

This is an example, not a claim that build 49 is externally available. `latest`
is null for an unpublished channel or expired beta. Build numbers are positive
integers up to 2,147,483,647 and must increase across marketing versions on each
platform. Older iOS builds read CFBundleVersion; Android reads VERSION_CODE. Marketing
versions are only for display. `minimumSystemVersion` is an iOS version or an
Android SDK level (e.g. `28`). The clients ignore incompatible releases,
same/older builds, malformed/unknown schema, wrong platform/channel, expired
betas, and URLs outside the exact Impo download/store destinations. All network
and decoding failures silently leave the app usable; the public request has a
five-second timeout and no retry until the next cold launch.

Older iOS builds choose the channel from the verified StoreKit AppTransaction
environment (sandbox / production). That sandbox-to-TestFlight mapping can
misclassify an App Review installation, so the iOS prompt and its startup check
were removed on 2026-10-13. Existing installed binaries keep their earlier
behavior until replaced. TestFlight metadata expires with its Apple build.
Android debug builds skip live checks and accept debug-only synthetic fixtures.
Android opens the existing signed APK URL in the browser; the OS/user continues
to control installation and its permissions.

## Publication

Deploy endpoint changes with `npm run deploy:android:downloads`. This updates the
existing public release service; no ECS or database change is required.

`npm run publish:android` inspects the signed APK's version, signing certificate
and minimum SDK, verifies the immutable artifact, then promotes `android/latest.json`.
The update endpoint derives its response from that same pointer and checks the
artifact exists, so no second Android version setting can get out of sync.

For older iOS clients that still use the feeds, publication remains available
after each iOS release is processed:

```sh
# Set ASC_KEY_ID, ASC_ISSUER_ID, ASC_PRIVATE_KEY_PATH in the private release environment.
npm run publish:ios:update -- --testflight --check
npm run publish:ios:update -- --testflight
# Only after the app is actually released through the App Store:
npm run publish:ios:update -- --app-store
```

The publisher reads Apple state before choosing the newest available build.
It queries beta details directly for each eligible candidate because collection
responses can omit a newly approved build's details.
TestFlight requires an unexpired, valid, approved build in the enabled public
group; internal-only or pending-review builds are not advertised. App Store
requires a released version. It refuses lower build numbers and verifies the
public result. Re-run after beta review approval, not just upload. Serialize
release publication between operators. R2 stores only public version metadata;
Apple credentials remain in the private operator environment, never Git, R2 or
either client. A rollback may suppress a channel by setting `latest: null`, but
must not tell users to downgrade.

Publishing metadata does not add, remove or change the update UI in installed
binaries. Removing the iOS prompt takes effect when users install the new build.

## Mac downloads

Mac uses the same Pages worker and private `impo-android-releases` R2 bucket.
`/mac.dmg` serves the current Apple Silicon disk image; `/mac/latest.json` holds
its version, build, architecture, minimum macOS version, byte count, SHA-256,
Developer ID team and notarization submission ID. Immutable artifacts live at
`/mac/releases/<version>-<build>/impo-arm64.dmg`. Latest responses are uncached;
versioned downloads support HEAD, conditional requests and byte ranges.

Run `npm run build:mac:release` with `IMPO_MAC_SIGNING_IDENTITY`, an increasing
`IMPO_MAC_BUILD`, and the same private ASC key environment described above. It
requires the full `Developer ID Application: Company (TEAMID)` identity and its
private key in the keychain, signs the native helper and Electron app, builds a
DMG, notarizes it
and staples the ticket. Certificate creation may require the Apple Account Holder.

Deploy the download routes with `npm run deploy:web`, then run
`npm run publish:mac -- --check` and `npm run publish:mac`. The publisher validates
the notarized disk image and mounted application, preserves the signing team,
verifies the immutable download before promoting `mac/latest.json`, and verifies
the permanent URL afterward. It refuses unsigned/ad-hoc releases and downgrades.
Add the website download link only after publication succeeds. The release also contains
`/mac/releases/<version>-<build>/impo-arm64.zip`, the stapled app archive for
in-app updates. `mac/latest.json` lists it in `updateObjectKey`, `updateSha256`
and `updateSize`. `/mac/update?build=<n>` is the uncached Squirrel.Mac feed: it
returns 204 when build `n` is current and otherwise the archive URL, version name
and publication time. Deploy the Worker before publishing a release with these
fields, because an older Worker rejects them. Intel Mac packages remain
outside the current Apple Silicon release workflow.
