# Third-party notices

Original Impo source and documentation use the [MIT License](LICENSE).
The separate Gadget SDK uses MIT for original Impo contributions, with
Apache-2.0 and other upstream exceptions documented in that repository.
Bundled third-party material keeps its own license:

- [Mediabunny 1.66.7](https://registry.npmjs.org/mediabunny/-/mediabunny-1.66.7.tgz)
  and its [AAC encoder 1.66.7](https://registry.npmjs.org/@mediabunny/aac-encoder/-/aac-encoder-1.66.7.tgz)
  package voice recordings as MP4 on Web and Mac. Both use the
  [Mozilla Public License 2.0](web/public/licenses/mediabunny-mpl-2.0.txt). The linked packages contain their source.
  The fallback encoder includes [unmodified FFmpeg](https://github.com/FFmpeg/FFmpeg/tree/60a2818f76dcd1fee3155b1791304af104a0fc1b)
  under the [GNU Lesser General Public License 2.1 or later](web/public/licenses/ffmpeg-lgpl-2.1.txt).
  See the [FFmpeg notice](web/public/licenses/ffmpeg-notice.txt) and the AAC package's
  `README.md` and `src/bridge.c` for instructions and source to rebuild the WebAssembly module.

- DM Sans homepage font: SIL Open Font License 1.1. The self-hosted Latin variable
  font and complete notice are under `site/assets/fonts/`. Upstream: Google Fonts,
  `https://github.com/google/fonts/tree/main/ofl/dmsans`.

- Desktop: code adapted from nanoMuse is GPL-covered. The combined Desktop
  distribution remains GPL-3.0-only under `desktop/LICENSE`. Provenance and
  Apache-2.0 UI-TARS portions are listed in `desktop/NOTICE`. The root MIT
  license does not replace these upstream terms.

- Stickers: Google's Noto Emoji Animation, CC BY 4.0, converted to TGS (`site/stickers/v1/noto/`). Players:
  lottie-ios 4.6.1 and lottie-android 6.7.1, Apache-2.0; lottie-web 5.13.0, MIT. The notices ship in
  `ios/App/Resources/StickerLicenses.txt`, `android/app/src/main/assets/StickerLicenses.txt` and
  `web/public/licenses/stickers.txt`.
- ZXing Core 3.5.3 (Android QR generation): Apache-2.0. [Upstream license](https://github.com/zxing/zxing/blob/zxing-3.5.3/LICENSE).
- Silero VAD: MIT. The model, exact upstream version and license are under
  `ios/App/Resources/SileroVAD/`.
- DEMAND environmental-audio excerpt: CC BY-SA 3.0, credited to Joachim Thiemann,
  Nobutaka Ito and Emmanuel Vincent. Source, extraction details and license links
  are in `ios/App/NativeTests/Fixtures/README.md`.
- Native speech fixtures are synthetic test material; see the same fixture guide.
- Lucide 1.52.0 product icons: ISC, with MIT notices for Feather-derived icons.
  Native assets are generated from the Web dependency. The complete license ships
  in `ios/App/Resources/IconLicenses.txt` and `android/app/src/main/assets/IconLicenses.txt`.
- [voice-input](https://github.com/nomoat/voice-input) — Copyright (c) 2026 nomoat.
  The [MIT + NO CLAUDE License (MITNC-1.0)](android/voiceinput/LICENSE)
  (`LicenseRef-MITNC-1.0`) excludes the parties defined in Section 2.
  Copies or substantial portions must include the copyright notice, permission
  notice and Section 2. Redistributions, sublicenses and derivative works
  remain subject to Section 2. The Android library and license are vendored
  from the [upstream revision](android/voiceinput/REVISION) recorded by
  `scripts/sync-voice-input.mjs`.
- React Virtuoso 4.18.16: MIT, copyright Petyo Ivanov. Its license ships in
  `web/public/licenses/react-virtuoso.txt`. The Rebyte conversation-view adaptation
  is documented in `web/src/chat-message-list/README.md`.

- PDF.js 6.5.438 (Web and Electron PDF preview): Apache-2.0. The license ships in
  `web/public/licenses/pdfjs.txt`.

npm and Swift dependencies retain their upstream licenses. Dependency versions
are recorded in `package-lock.json` and the Swift package resolution file.

- Enriched Markdown iOS 0.3.0 and MD4C: MIT. The sources, upstream revision and
  local adaptations are in the `ResponseText` product of
  [ReByteAI/conversation-ui](https://github.com/ReByteAI/conversation-ui)
  (`Sources/ResponseText/UPSTREAM.md`), pinned in `ios/App/project.yml`.
  Their licenses also ship in `ios/App/Resources/ResponseRenderingLicenses.txt`.

- AGenUI 1.7.0: Apache-2.0. Release binaries are fetched with pinned SHA-256
  digests by `scripts/client/setup-agenui.mjs`. The upstream LICENSE and NOTICE ship in
  both native apps as `AGenUILicenses.txt`. This integration uses the iOS and
  Android SDKs; the Harmony-only libraries listed in the upstream NOTICE are
  not linked by these mobile builds.

- Native generated charts use DGCharts 5.1.0 (ChartsOrg/Charts, iOS) and
  MPAndroidChart v3.1.0 (PhilJay/MPAndroidChart, Android), both Apache-2.0.
  Their notices and the full Apache license ship in `AGenUILicenses.txt` in
  each native app. The adapters use the chart engines and data shape demonstrated
  by AGenUI's Chart playground example; Impo owns theme and local selection.

- AGenUI WebAssembly 0.1.0 (Impo fork, upstream core 1.7.0): Apache-2.0;
  Yoga 2.0.0: MIT. The pinned GitHub release and npm integrity digest are in
  `package-lock.json`. The upstream LICENSE/NOTICE and Emscripten, musl, LLVM
  runtime and Yoga notices ship in `web/public/licenses/agenui-web.txt`, including
  the bundled Desktop Web renderer.

- Noto Serif CJK Black 2.003 (Adobe, notofonts/noto-cjk): SIL Open Font License
  1.1. Sixty mini games draw their Chinese, Japanese and Korean headlines from its
  outlines, cut to the letters that a game shows. No font file ships.

- TensorFlow.js core, converter and WebGL backend 4.22.0, hand-pose-detection 2.0.1 and the MediaPipe
  handpose_3d lite models (Google LLC): Apache-2.0. long.js (Daniel Wirtz): Apache-2.0. seedrandom
  (David Bau): MIT. They run only inside the camera toys. Each pack carries the notices in
  `licenses/vision.json`. `scripts/mini-games/vision/build.mjs` pins the versions of `mini-games/parts/vision.js`.

- MoveNet SinglePose Lightning, version 4 (Google LLC): Apache-2.0. The five toys that follow the upper body
  carry the model as `assets/vision-body.bin`.
