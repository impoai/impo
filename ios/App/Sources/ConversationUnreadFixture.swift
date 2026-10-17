#if DEBUG
import SwiftUI

struct ConversationUnreadFixture: View {
    @State private var entries = Array(1...30)

    var body: some View {
        VStack(spacing: AppSpace.s3) {
            HStack {
                Button("Add message") { entries.append((entries.last ?? 0) + 1) }
                    .accessibilityIdentifier("unreadFixture.add").frame(minHeight: 44)
                Spacer()
                Button("Load older") { entries.insert(contentsOf: [-2, -1, 0], at: 0) }
                    .accessibilityIdentifier("unreadFixture.older").frame(minHeight: 44)
            }.padding(.horizontal, AppSpace.s4)
            ScrollViewReader { proxy in
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: AppSpace.s4) {
                        ForEach(entries, id: \.self) { entry in
                            Text("Message \(entry)\nA conversation entry with enough room to read.")
                                .font(AppFont.body).frame(maxWidth: .infinity, minHeight: 100, alignment: .leading)
                                .id(String(entry))
                        }
                        Color.clear.frame(height: 1).id("bottom")
                    }.scrollTargetLayout().padding(AppSpace.s4)
                }
                .accessibilityIdentifier("unreadFixture.scroll")
                .followsBottom(proxy, content: entries.count, messageIDs: entries.map(String.init), identifier: "unreadFixture.latest")
            }
        }.background(InstantStyle.paper).foregroundStyle(InstantStyle.ink)
    }
}
#endif
