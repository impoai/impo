<p align="center">
  <img src="web/public/assets/instant-mark.svg" alt="Impo" width="80" height="80">
</p>

# Impo apps

**agent around you**

Explore the open source for Impo's iPhone and Apple Watch apps (SwiftUI),
Android app (Kotlin and Compose), Web app (React), and Mac app (Electron).
They share the same [client API](contracts/README.md). Impo hosts the agent
service separately.

[Website](https://impo.ai) · [Web app](https://impo.ai/app/) · [Gadget SDK](https://github.com/impoai/impo-gadget-sdk) · [Discord](https://discord.gg/84ZYn3xcGV)

## What the apps do

- **Main Chat** – your primary conversation with your agent, streamed and resumable.
- **Conversations** – separate threads for your ideas, ongoing work and gadgets.
- **Triggers** – start a conversation at a chosen time, even when the app is closed.
- **Today and Moments** – briefings, suggestions and highlights from your day.
- **Rewind** – capture conversations and read source-backed Rewind Notes.
- **Memory** – browse what your agent remembers and forget what you no longer want kept.
- **Connections** – external apps, plus calendar, health, reminders and contacts on the phone.
- **Gadgets** – pair ESP32 or Linux hardware over Bluetooth.

Desktop adds local device functions for files, commands, screenshots and
keyboard/mouse input. Download the signed [Mac app](https://impo.ai/mac.dmg)
for Apple Silicon on macOS 13 or later.

## Repository layout

```text
ios/             iOS and watchOS apps, Swift client package
android/         Android app and Kotlin client
web/             Web app, shared with Desktop
desktop/         Electron shell and native Mac helpers
contracts/       Client protocol shared by every app
scripts/client/  Build, icon and dependency scripts for the apps
```

Impo was previously named Instant; identifiers such as `InstantClient` and
`INSTANT_*` remain for compatibility.

## Use Impo

This is a source snapshot. The apps depend on a hosted Impo API and platform
services for features such as sign-in. For ready-to-use versions, open the
[Web app](https://impo.ai/app/) or find the latest client downloads on
[impo.ai](https://impo.ai).

## Community

Questions, ideas and contributions are welcome in the
[Impo Discord](https://discord.gg/84ZYn3xcGV). Read [SECURITY.md](SECURITY.md)
before reporting a vulnerability.

## License

Impo's original source code and documentation are available under the
[MIT License](LICENSE). The Impo name and logo are not licensed for reuse.

Third-party material keeps its original license; see
[third-party notices](THIRD_PARTY_NOTICES.md). In particular, the
[Desktop client](desktop/NOTICE) includes nanoMuse-derived GPL code and its
combined distribution remains GPL-3.0-only.
