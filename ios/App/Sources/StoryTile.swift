#if IMPO_STORY_PREVIEW
import SwiftUI

enum StoryPalette {
    static let background = Color(red: 0.06, green: 0.10, blue: 0.13)
    static let bubble = Color(red: 0.10, green: 0.16, blue: 0.20)
    static let gold = Color(red: 0.92, green: 0.76, blue: 0.51)
}

struct StoryInvitation {
    let title, role, book, instanceId: String

    static func text(for room: StoryViewState) -> String {
        func line(_ text: String) -> String {
            String(text.split(whereSeparator: \.isNewline).joined(separator: " ").prefix(140))
                .replacingOccurrences(of: "@", with: "＠")
        }
        let role = room.book.roles.first { $0.id == room.me }?.name ?? storyText("Host")
        return "📖 \(line(room.book.title))\n\(line(role))\nimpo-story:\(room.book.id):\(room.id)"
    }

    init?(message: ChatMessage) {
        guard message.role == "user", !message.bodyUnavailable, message.text.hasPrefix("📖 "),
              !message.startsAgentTurn, message.gadget == nil, message.call == nil, message.author?.kind != "gadget",
              message.driveFile == nil, message.miniGameMessage == nil, message.files.isEmpty,
              message.mentions.isEmpty, message.addressedTo == nil else { return nil }
        let lines = message.text.split(separator: "\n", omittingEmptySubsequences: false)
        guard lines.count == 3, (3...142).contains(lines[0].count), (1...140).contains(lines[1].count) else { return nil }
        let fields = lines[2].split(separator: ":", omittingEmptySubsequences: false)
        guard fields.count == 3, fields[0] == "impo-story", (1...64).contains(fields[1].count),
              fields[1].utf8.allSatisfy({ (97...122).contains($0) || (48...57).contains($0) || $0 == 45 }),
              let id = UUID(uuidString: String(fields[2])) else { return nil }
        title = String(lines[0].dropFirst(2))
        role = String(lines[1])
        book = String(fields[1])
        instanceId = id.uuidString.lowercased()
    }
}

struct StoryTicket: View {
    let invitation: StoryInvitation
    let own: Bool
    let open: () -> Void

    private var cover: some View {
        Color.black.opacity(0.2).frame(width: 87, height: 128)
            .overlay {
                if let path = Bundle.main.path(forResource: invitation.book, ofType: "webp", inDirectory: "StoryStage/art"),
                   let image = UIImage(contentsOfFile: path) {
                    Image(uiImage: image).resizable().scaledToFill()
                } else {
                    ImpoIcon("book-open", size: 31).foregroundStyle(StoryPalette.gold)
                }
            }
            .clipShape(RoundedRectangle(cornerRadius: 11))
            .accessibilityHidden(true)
    }

    var body: some View {
        let shape = UnevenRoundedRectangle(cornerRadii: (own ? MessageSide.own : .others).corners)
        Button(action: open) {
            HStack(spacing: 12) {
                cover
                VStack(alignment: .leading, spacing: 5) {
                    HStack(spacing: 6) {
                        ImpoIcon("book-open", size: 14)
                        Text(storyText("Play together")).font(.caption2)
                    }
                    .foregroundStyle(.white.opacity(0.7))
                    Text(verbatim: invitation.title).font(.headline).lineLimit(2)
                    Text(storyText("Host") + " · " + invitation.role)
                        .font(.caption).foregroundStyle(.white.opacity(0.7)).lineLimit(2)
                    HStack(spacing: 6) {
                        Text(storyText(own ? "View play" : "Join this play"))
                        ImpoIcon("arrow-right", size: 15)
                    }
                    .font(.subheadline.bold()).foregroundStyle(StoryPalette.background)
                    .padding(.horizontal, 12).padding(.vertical, 7)
                    .background(StoryPalette.gold, in: Capsule()).padding(.top, 5)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            .padding(9).frame(maxWidth: 262)
            .foregroundStyle(.white)
            .background(StoryPalette.bubble, in: shape)
            .overlay(shape.strokeBorder(.white.opacity(0.1), lineWidth: 1))
            .shadow(color: .black.opacity(0.12), radius: 8, y: 4)
            .contentShape(shape)
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier("chat.message.story")
    }
}
#endif
