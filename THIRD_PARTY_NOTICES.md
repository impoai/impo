# Third-party notices

Original Impo source and documentation use the [MIT License](LICENSE).
The separate Gadget SDK uses MIT for original Impo contributions, with
Apache-2.0 and other upstream exceptions documented in that repository.
Bundled third-party material keeps its own license:

- DM Sans homepage font: SIL Open Font License 1.1. The self-hosted Latin variable
  font and complete notice are under `site/assets/fonts/`. Upstream: Google Fonts,
  `https://github.com/google/fonts/tree/main/ofl/dmsans`.

- Desktop: code adapted from nanoMuse is GPL-covered. The combined Desktop
  distribution remains GPL-3.0-only under `desktop/LICENSE`. Provenance and
  Apache-2.0 UI-TARS portions are listed in `desktop/NOTICE`. The root MIT
  license does not replace these upstream terms.

- Silero VAD: MIT. The model, exact upstream version and license are under
  `ios/App/Resources/SileroVAD/`.
- DEMAND environmental-audio excerpt: CC BY-SA 3.0, credited to Joachim Thiemann,
  Nobutaka Ito and Emmanuel Vincent. Source, extraction details and license links
  are in `ios/App/NativeTests/Fixtures/README.md`.
- Native speech fixtures are synthetic test material; see the same fixture guide.
- Lucide 1.52.0 product icons: ISC, with MIT notices for Feather-derived icons.
  Native assets are generated from the Web dependency. The complete license ships
  in `ios/App/Resources/IconLicenses.txt` and `android/app/src/main/assets/IconLicenses.txt`.
- React Virtuoso 4.18.16: MIT, copyright Petyo Ivanov. Its license ships in
  `web/public/licenses/react-virtuoso.txt`. The Rebyte conversation-view adaptation
  is documented in `web/src/chat-message-list/README.md`.

npm and Swift dependencies retain their upstream licenses. Dependency versions
are recorded in `package-lock.json` and the Swift package resolution file.

- Enriched Markdown iOS 0.3.0 and MD4C: MIT. Vendored sources, upstream revision
  and local adaptations are recorded in `ios/Vendor/EnrichedMarkdown/UPSTREAM.md`.
  Their licenses also ship in `ios/App/Resources/ResponseRenderingLicenses.txt`.

- AGenUI 1.6.0: Apache-2.0. Release binaries are fetched with pinned SHA-256
  digests by `scripts/client/setup-agenui.mjs`. The upstream LICENSE and NOTICE ship in
  both native apps as `AGenUILicenses.txt`. This integration uses the iOS and
  Android SDKs; the Harmony-only libraries listed in the upstream NOTICE are
  not linked by these mobile builds.
