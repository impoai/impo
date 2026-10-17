#if DEBUG
import SwiftUI
import InstantClient

struct GeneratedUIFixture: View {
    @State private var lastAction = "No action sent"
    private static let card: GeneratedUI = {
        let surface = "fullscreen-preview"
        let commands: [[String: Any]] = [
            ["version": "v0.9", "createSurface": ["surfaceId": surface, "catalogId": "urn:impo:catalog:mobile:v1"]],
            ["version": "v0.9", "updateDataModel": ["surfaceId": surface, "path": "/", "value": ["city": "Tokyo"]]],
            ["version": "v0.9", "updateComponents": ["surfaceId": surface, "components": [
                ["id": "root", "component": "Column", "children": ["city", "go", "chart"], "styles": ["gap": "12px", "padding": "16px"]],
                ["id": "city", "component": "TextField", "label": "City", "value": ["path": "/city"], "variant": "shortText",
                 "styles": ["font-size": "34px", "min-height": "96px"]],
                ["id": "go", "component": "Button", "child": "label", "action": ["event": ["name": "Plan trip", "context": ["city": ["path": "/city"]]]],
                 "styles": ["min-height": "88px", "padding": "16px", "border-radius": "16px"]],
                ["id": "label", "component": "Text", "text": "Plan trip", "styles": ["font-size": "34px", "line-clamp": 0]],
                ["id": "chart", "component": "ImpoHTML", "height": 220, "styles": ["height": "440px", "width": "100%"], "html": """
                <style>body{margin:8px;font:16px system-ui}svg{display:block;width:100%;height:100px}button{padding:8px 16px;border-radius:12px}</style>
                <p>Hourly activity</p><svg viewBox="0 0 300 100" role="img" aria-label="Hourly activity chart"><g fill="#E0914D"><rect x="12" y="45" width="40" height="55"/><rect x="70" y="10" width="40" height="90"/><rect x="128" y="30" width="40" height="70"/><rect x="186" y="5" width="40" height="95"/><rect x="244" y="25" width="40" height="75"/></g></svg>
                <button onclick="this.textContent='Count: '+(++window.count)">Count: 0</button><script>window.count=0</script>
                """]
            ]]]
        ]
        let document = commands.map { String(decoding: try! JSONSerialization.data(withJSONObject: $0), as: UTF8.self) }.joined(separator: "\n")
        let payload: [String: Any] = ["kind": "generated_ui", "schemaVersion": 1, "catalog": "impo.mobile.v1", "surfaceId": surface,
            "title": "Interactive chart and trip planner", "summary": "Choose a city and explore the chart.", "height": 360, "document": document]
        return GeneratedUI(try! JSONDecoder().decode(JSONValue.self, from: JSONSerialization.data(withJSONObject: payload)))!
    }()

    var body: some View {
        VStack(spacing: 0) {
            BackHeader(title: "Interactive UI", onBack: {})
            ScrollView {
                VStack(alignment: .leading, spacing: AppSpace.s4) {
                    GeneratedUICards(cards: [Self.card], enabled: true) { lastAction = $0 }
                    Text(lastAction).font(AppFont.bodySmall).accessibilityIdentifier("generated-ui.last-action")
                }.padding(AppLayout.pageInset)
            }
        }.background(InstantStyle.paper).foregroundStyle(InstantStyle.ink)
    }
}
#endif
