#if DEBUG
import SwiftUI
import InstantClient

struct GeneratedUIFixture: View {
    @State private var lastAction = "No action sent"
    private static let cards: [GeneratedUI] = ["generated-ui-layout", "generated-ui-chart", "generated-ui-calculator", "generated-ui-v4", "generated-ui-v3", "generated-ui-v2"].map { name in
        let url = Bundle.main.url(forResource: name, withExtension: "json")!
        let data = try! String(contentsOf: url, encoding: .utf8).replacingOccurrences(of: "native-probe", with: "native-probe-\(name)")
        let payload = try! JSONDecoder().decode(JSONValue.self, from: Data(data.utf8))
        return GeneratedUI(payload)!
    }

    var body: some View {
        VStack(spacing: 0) {
            BackHeader(title: "Interactive UI", onBack: {})
            ScrollView {
                VStack(alignment: .leading, spacing: AppSpace.s4) {
                    ForEach(Self.cards) { card in GeneratedUIWidget(card: card, scope: "fixture", enabled: true) { lastAction = $0 } }
                    Text(lastAction).font(AppFont.bodySmall).accessibilityIdentifier("generated-ui.last-action")
                }.padding(AppLayout.pageInset)
            }
        }.background(InstantStyle.paper).foregroundStyle(InstantStyle.ink)
    }
}
#endif
