# ManusUI

Reusable SwiftUI typography, spacing and a single-line activity summary. Values
match the active Rebyte iOS `KamiFont`, `KamiMetrics` and `StreamingActivityRow`
reference from 2026-10-14. This package has no account, provider, persistence,
microphone, network or application-model dependencies.

Impo consumes the package through `ios/App/project.yml`. Rebyte can add the same
package product and adapt its `KamiFont`/`Space` aliases and streaming state to
these APIs. Rebyte's repository has not been changed by this integration; both
apps currently retain their independent native Markdown rendering integrations.
The host supplies colors, icons and the progress indicator, preserving each
product's original brand artwork.

Use `ManusTypography` roles with `.manusText(...)`; font size and multiline
leading scale together with Dynamic Type. `ManusActivitySummary` displays one
truncated line and exposes the full summary to accessibility. Update its summary
in place, and remove it when the run completes.

`navigationTitle` and `tabLabel` provide restrained semibold inline titles and
medium-weight bottom navigation labels. They are separate from content headings
and small section labels, so navigation does not inherit bold content styling.

The package follows the repository's MIT License.
