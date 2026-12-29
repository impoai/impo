import InstantClient
import SwiftUI

enum GroupEventText {
    static func line(_ event: GroupEvent, author: MessageAuthor?, agent: String) -> String {
        let you = author?.isSelf == true
        let name = author?.name ?? String(localized: "Former member")
        switch event.kind {
        case .joined:
            return you ? String(localized: "You joined the group") : String(localized: "\(name) joined the group")
        case .ownerChanged:
            return you ? String(localized: "You are now the group owner") : String(localized: "\(name) is now the group owner")
        case .boosted:
            return you ? String(localized: "You boosted this group") : String(localized: "\(name) boosted this group")
        case .renamed:
            let title = event.name ?? ""
            if you { return String(localized: "You renamed the group to “\(title)”") }
            return String(localized: "\(event.userId == nil ? agent : name) renamed the group to “\(title)”")
        }
    }
}

struct GroupEventLine: View {
    let event: GroupEvent
    let author: MessageAuthor?
    @Environment(AppModel.self) private var model

    var body: some View {
        let boosted = event.kind == .boosted
        HStack(spacing: AppSpace.s1) {
            if boosted { ImpoIcon("zap.fill", size: 12).accessibilityHidden(true) }
            Text(GroupEventText.line(event, author: author, agent: model.assistantName))
        }
        .font(AppFont.meta).foregroundStyle(boosted ? InstantStyle.accent : InstantStyle.muted)
        .multilineTextAlignment(.center)
        .padding(.horizontal, 10).padding(.vertical, 4)
        .background(InstantStyle.frostedCard, in: Capsule())
        .overlay(Capsule().strokeBorder(InstantStyle.frostedCardEdge, lineWidth: 0.5))
        .frame(maxWidth: .infinity)
        .padding(.vertical, AppSpace.s1)
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier("chat.message.groupEvent")
    }
}
