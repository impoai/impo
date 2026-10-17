#if DEBUG
import SwiftUI
import InstantClient

/// Production presentation components with deterministic live activity and no microphone use.
struct ManusStyleFixture: View {
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @State private var reducer = UIMessageReducer()
    @State private var count = 0
    @State private var running = true

    var body: some View {
        VStack(spacing: 0) {
            BackHeader(title: "Typography and activity", onBack: {})
            HStack(spacing: AppSpace.s3) {
                Button("Next activity") { advance() }.accessibilityIdentifier("style.next")
                Button("Finish") { running = false }.accessibilityIdentifier("style.finish")
            }.font(AppFont.button).frame(minHeight: 44)
            ScrollViewReader { proxy in
              ScrollView {
                VStack(alignment: .leading, spacing: AppSpace.s4) {
                    Text("A little room for today").font(AppFont.h1)
                    ConversationUserMessage(text: "Help me make room for a walk and some creative time this week.")
                    if running {
                        LiveReplyActivity(steps: reducer.state.steps)
                            .accessibilityIdentifier("style.activity")
                            .id("style.activity")
                    }
                    AssistantMarkdown(text: """
                    ## A quieter evening

                    Leave a little space between work and the rest of your evening. A short walk is enough to begin.

                    Take your time. The next step can be small, clear, and easy to return to tomorrow.

                    - Take a walk after work.
                    - Keep a little time for something creative.

                    > A useful plan leaves room to change your mind.
                    """)
                    EchoTimedText(date: Date(timeIntervalSince1970: 0), caption: "Speaker 1",
                                  text: "We could take a walk after work and leave the evening open.")
                }.padding(AppLayout.pageInset)
              }
              .onChange(of: count) { _, _ in
                  if dynamicTypeSize.isAccessibilitySize { proxy.scrollTo("style.activity", anchor: .top) }
              }
            }
        }.background(InstantStyle.paper).foregroundStyle(InstantStyle.ink)
    }

    private func advance() {
        if count == 0 { _ = try? reducer.consume(#"{"type":"start","messageId":"activity-preview"}"#) }
        if count > 0 { update(count, status: "completed") }
        count += 1; running = true
        update(count, status: "in_progress")
    }
    private func update(_ number: Int, status: String) {
        let toolFixture = ProcessInfo.processInfo.arguments.contains("--tool-activity-fixture")
        let samples = [
            ("tool", "Use tool", "calendar.search_events"),
            ("command", "Run command", "npm test\nsecond command"),
            ("reasoning", "Thinking", "Checking available dates for an afternoon walk and creative time"),
        ]
        let (kind, title, detail) = toolFixture ? samples[(number - 1) % samples.count]
            : ("tool", "Checking calendar \(number) for an afternoon walk and creative time", "Raw command arguments must stay hidden")
        let json: [String: Any] = ["type": "data-instant-step", "id": "activity-\(number)",
            "data": ["schemaVersion": 1, "kind": kind, "title": title,
                     "status": status, "detail": detail, "result": "Raw result must stay hidden"]]
        if let data = try? JSONSerialization.data(withJSONObject: json) {
            _ = try? reducer.consume(String(decoding: data, as: UTF8.self))
        }
    }
}
#endif
