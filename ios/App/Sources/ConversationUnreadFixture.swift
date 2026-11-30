#if DEBUG
import SwiftUI
import ConversationUI

struct ConversationUnreadFixture: View {
    @State private var entries = Array(1...30)
    @State private var userEntries: Set<Int> = []
    @State private var expanded = false
    @State private var showConversation = true

    var body: some View {
        VStack(spacing: AppSpace.s3) {
            HStack {
                Button("Add message") { entries.append((entries.last ?? 0) + 1) }
                    .accessibilityIdentifier("unreadFixture.add").frame(minHeight: 44)
                Button("Add user message") {
                    let id = (entries.last ?? 0) + 1
                    userEntries.insert(id); entries.append(id)
                }.accessibilityIdentifier("unreadFixture.addUser").frame(minHeight: 44)
                Spacer()
                Button("Load older") { entries.insert(contentsOf: [-2, -1, 0], at: 0) }
                    .accessibilityIdentifier("unreadFixture.older").frame(minHeight: 44)
            }.padding(.horizontal, AppSpace.s4)
            HStack {
                Button("Resize replies") { expanded.toggle() }
                Spacer()
                Button(showConversation ? "Other tab" : "Return to chat") { showConversation.toggle() }
            }.padding(.horizontal, AppSpace.s4)
            if showConversation {
                ImpoConversationScrollView(rows: entries.map { entry in
                    ConversationListRow(id: String(entry), revision: expanded) {
                        Text("Message \(entry)\nA conversation entry with enough room to read.")
                            .font(AppFont.body).frame(maxWidth: .infinity, alignment: .leading)
                            .frame(height: entry.isMultiple(of: 3) ? (expanded ? 1100 : 180) : 70)
                    }
                }, unreadMessages: ConversationUnreadMessages(entries.map {
                    ChatMessage(id: String($0), role: userEntries.contains($0) ? "user" : "assistant", text: "Message \($0)")
                }), identifier: "unreadFixture.latest")
                .accessibilityIdentifier("unreadFixture.scroll")
            } else { Text("Another tab").frame(maxWidth: .infinity, maxHeight: .infinity) }
        }.background(InstantStyle.paper).foregroundStyle(InstantStyle.ink)
    }
}
#endif
