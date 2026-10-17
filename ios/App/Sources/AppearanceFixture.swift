#if DEBUG
import SwiftUI

/// Uses production components to inspect theme changes and motion without network timing.
struct AppearanceFixture: View {
    @Environment(\.colorScheme) private var colorScheme
    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 24) {
                Text("A little room for today").font(AppFont.h1)
                AppearancePicker().paperSurface()
                Text(colorScheme == .dark ? "Dark appearance" : "Light appearance")
                    .accessibilityIdentifier("appearance.resolved")
                ProgressView("Finding a little room…")
                    .accessibilityIdentifier("appearance.loading")
                AssistantMarkdown(text: """
                ## A quieter evening

                A readable reply with **a useful next step**, an [Impo link](https://impo.ai), and `inline code`.

                | Plan | Time |
                | --- | --- |
                | Focus | 25 minutes |

                ```swift
                let nextStep = "Make a little room"
                ```

                \\[x^2 + y^2 = r^2\\]
                """)
            }.padding(24)
        }.background(InstantStyle.paper)
    }
}
#endif
