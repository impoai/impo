# Contributing

Start with the [README](README.md) and the guide for the app you change.
Keep changes focused and include the checks needed to verify the behavior.

- A UI or feature change covers iOS, Android and Web/Desktop, or says why a target does not apply.
- Run `npm run typecheck:web`, `npm run test:web` and `npm run test:desktop` for Web and Desktop changes.
- Run the Android and iOS tests for native changes, and state physical-device limits.
- Regenerate the Xcode project with `npm run generate:ios` when adding native files.
- Keep product copy and documentation in English.
- Keep credentials, local state and screenshots out of Git.

Discuss larger changes in an issue or the [community Discord](https://discord.gg/84ZYn3xcGV).
Report security-sensitive issues privately as described in [SECURITY.md](SECURITY.md).
