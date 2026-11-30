# Impo app contributor instructions

- Every UI or feature change covers iOS (`ios/`), Android (`android/`) and Web/Desktop (`web/` and `desktop/`) in the same change, unless a concrete platform constraint makes a target inapplicable. Say which targets you changed and how you verified each one.
- Keep product copy, documentation, commit messages and code comments in English. Use "agent" for Impo in product copy; the slogan is "agent around you", always in English. Use it in the homepage, onboarding, launch covers and Gadget introductions. The App Store description keeps "make agent real" until the owner changes it at the next store update; do not change store listings without that request.
- Original source uses the MIT License. Preserve third-party notices and the Desktop GPL license. The Impo name and logo are not licensed for reuse.
- Every app speaks the protocol in `contracts/`. Do not invent client-only API shapes; an HTTP stream is a subscription, not the lifetime of a run.
- Keep provider secrets out of the apps. Local configuration, signing files and build output stay untracked.
- Preserve native permission boundaries. Empty HealthKit results are unknown, not evidence of denial or zero activity.
- Web and Desktop use Astryx for all visible UI controls (`web/AGENTS.md`).
- Preserve the full-color Impo mark and the bundled app icons without theme tints or filters.
- Regenerate the Xcode project from `ios/App/project.yml` when adding native files.
- Verify changed behavior with relevant tests. Simulator checks do not replace physical microphone, location or background validation.
- A deployment adds its own Web pages and Settings rows in `web/src/extensions.tsx`.
