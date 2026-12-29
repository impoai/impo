import SwiftUI
import InstantClient

@MainActor @Observable
final class GroupListDrafts {
    @ObservationIgnored private var kept: [String: String?] = [:]
    private var revision = 0

    func text(scope: String) -> String? {
        _ = revision
        if let text = kept[scope] { return text }
        let text = MainChatDraftPreview.text(scope: scope)
        kept.updateValue(text, forKey: scope)
        return text
    }

    func changed(scope: String, text: String?, quietly: Bool) {
        guard kept[scope] != .some(text) else { return }
        kept.updateValue(text, forKey: scope)
        if !quietly { revision += 1 }
    }
}

extension AppModel {
    func groupDraft(_ owner: String?, active: Bool) -> String? {
        if active && viewing.mainChatOnScreen { return nil }
        guard let scope = accountScope.map({ $0 + Self.ownerSuffix(owner) }) else { return nil }
        return groupDrafts.text(scope: scope)
    }

    func groupDraftChanged(scope: String, text: String?) {
        groupDrafts.changed(scope: scope, text: text, quietly: viewing.mainChatOnScreen)
    }

    var mentionableMembers: [FamilyPerson] {
        guard let owner = activeOwnerID, family.family?.id.lowercased() == owner.lowercased() else { return [] }
        return family.members.filter { $0.status == "active" }.compactMap(\.person).filter { !$0.isSelf }
    }

    func setGroupMuted(_ owner: String, _ muted: Bool) {
        readState.showMuted(owner, muted)
        guard let client = liveClient() else {
            readState.showMuted(owner, nil)
            familyNotice = GroupMuteText.failed
            return
        }
        Task { @MainActor in
            do {
                try await client.owner(owner).setGroupMuted(muted)
            } catch {
                guard readState.isMuted(owner) == muted else { return }
                readState.showMuted(owner, nil)
                familyNotice = GroupMuteText.failed
            }
        }
    }
}

enum GroupMuteText {
    static let mute = String(localized: "Mute notifications")
    static let unmute = String(localized: "Unmute notifications")
    static let detail = String(localized: "No notifications for messages here. Mentions of you and replies to your own questions still notify you.")
    static let failed = String(localized: "Couldn't change notifications for this group. Please try again.")
    static let muted = String(localized: "Notifications muted")
    static let mentioned = String(localized: "[Mentioned]")
    static let draft = String(localized: "[Draft]")
    static let jump = String(localized: "Mentioned")
    static let jumpLabel = String(localized: "Go to the message that mentions you")
}

struct GroupMuteToggle: View {
    @Environment(AppModel.self) private var model
    let owner: String

    var body: some View {
        VStack(alignment: .leading, spacing: AppSpace.s2) {
            Toggle(GroupMuteText.mute, isOn: Binding(get: { model.readState.isMuted(owner) }, set: { model.setGroupMuted(owner, $0) }))
                .frame(minHeight: 44)
                .accessibilityIdentifier("family.mute")
            Text(GroupMuteText.detail)
                .font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
        }
    }
}

struct GroupRowPreviewText: View {
    let preview: GroupRowPreview
    let message: String?

    var body: some View {
        switch preview {
        case .mentioned: marked(GroupMuteText.mentioned, message ?? "")
        case .draft(let text): marked(GroupMuteText.draft, text)
        case .message: Text(message ?? "").font(AppFont.ui).foregroundStyle(InstantStyle.muted).lineLimit(1)
        }
    }

    private func marked(_ marker: String, _ text: String) -> some View {
        HStack(spacing: AppSpace.s1) {
            Text(marker).foregroundStyle(InstantStyle.unreadRed).fixedSize()
                .accessibilityIdentifier(marker == GroupMuteText.draft ? "group.row.draft" : "group.row.mentioned")
            Text(text).foregroundStyle(InstantStyle.muted).lineLimit(1)
        }
        .font(AppFont.ui)
    }

    static func shows(_ preview: GroupRowPreview, message: String?) -> Bool {
        if case .message = preview { return message != nil }
        return true
    }

    static func spoken(_ preview: GroupRowPreview, message: String?) -> String? {
        switch preview {
        case .mentioned: [GroupMuteText.mentioned, message].compactMap { $0 }.joined(separator: " ")
        case .draft(let text): GroupMuteText.draft + " " + text
        case .message: message
        }
    }
}

struct MentionMemberAction {
    static let hold: TimeInterval = 0.4
    let mention: (MemberMention) -> Void
    func callAsFunction(_ person: MemberMention) { mention(person) }
}

extension EnvironmentValues {
    @Entry var mentionMember: MentionMemberAction? = nil
}

struct PersonCardAction {
    let open: (FamilyPerson) -> Void
    func callAsFunction(_ person: FamilyPerson) { open(person) }
}

extension EnvironmentValues {
    @Entry var personCard: PersonCardAction? = nil
}

struct PersonCardTarget: Identifiable {
    let person: FamilyPerson
    var id: String { person.userId }
}

enum PersonCardText {
    static func startGroup(_ name: String) -> String { String(localized: "Create a Circle with \(name)") }

    static func groupName(_ me: String, _ them: String) -> String {
        FamilyRules.validName(String(localized: "\(me) & \(them)")) ?? String(them.prefix(FamilyRules.nameLimit))
    }
}

@MainActor @Observable final class MemberPresence {
    private(set) var online: Set<String> = []
    private(set) var generation = 0
    @ObservationIgnored private var off = false

    func refresh(_ client: InstantClient?) async {
        guard !off, let client else { return }
        do {
            for person in try await client.groupPresence().people { apply(person) }
        } catch let error as InstantAPIError where error.code == "presence_off" {
            off = true
            online = []
        } catch {}
    }

    func apply(_ change: PresenceChange) {
        if change.online { online.insert(change.userId) } else { online.remove(change.userId) }
    }

    func reconnected() { generation += 1 }

    func reset() {
        online = []
        off = false
        generation += 1
    }
}

struct OnlineDot: View {
    var body: some View {
        Circle().fill(InstantStyle.success)
            .frame(width: 12, height: 12)
            .padding(2)
            .background(InstantStyle.paper, in: Circle())
            .accessibilityHidden(true)
    }
}

enum ProMarkText {
    static var label: String { String(localized: "Impo Pro member") }
}

struct ProMark: View {
    @ScaledMetric private var size: CGFloat

    init(textSize: CGFloat, relativeTo style: Font.TextStyle) {
        _size = ScaledMetric(wrappedValue: (textSize * 0.85).rounded(), relativeTo: style)
    }

    var body: some View {
        ImpoIcon("crown", size: size).foregroundStyle(InstantStyle.proMark)
            .alignmentGuide(.firstTextBaseline) { $0.height * 22 / 24 }
            .alignmentGuide(.lastTextBaseline) { $0.height * 22 / 24 }
            .accessibilityLabel(ProMarkText.label)
            .accessibilityIdentifier("person.pro")
    }
}

struct PersonCardSheet: View {
    let person: FamilyPerson
    var presence: MemberPresence?
    var client: () -> InstantClient? = { nil }
    let startGroup: () -> Void
    @State private var photo: PersonPhoto?

    private var online: Bool { presence?.online.contains(person.userId) == true }

    @ViewBuilder private var picture: some View {
        let face = PersonAvatar(name: person.name, imageURL: person.imageUrl, size: 72, isSelf: false)
        if let shown = PersonPhoto(person) {
            Button { photo = shown } label: { face.contentShape(Circle()) }
                .buttonStyle(PressStyle())
                .accessibilityLabel(Text("Open image \(String(describing: 1)) of \(String(describing: 1)): \(person.name)"))
                .accessibilityIdentifier("person.card.picture")
        } else { face }
    }

    var body: some View {
        VStack(spacing: AppSpace.s4) {
            picture
                .overlay(alignment: .bottomTrailing) {
                    if online { OnlineDot().offset(x: -3, y: -3).transition(.opacity) }
                }
                .animation(.easeOut(duration: 0.2), value: online)
            HStack(alignment: .lastTextBaseline, spacing: 4) {
                Text(person.name).font(AppFont.h3).foregroundStyle(InstantStyle.ink)
                    .multilineTextAlignment(.center).lineLimit(2)
                if person.isPro { ProMark(textSize: 19, relativeTo: .title3) }
            }
            .accessibilityElement(children: .combine)
            .accessibilityAddTraits(.isHeader)
            Button(PersonCardText.startGroup(person.name), action: startGroup)
                .buttonStyle(PrimaryButtonStyle())
                .accessibilityIdentifier("person.card.startGroup")
        }
        .padding(AppSpace.s5)
        .frame(maxWidth: .infinity)
        .presentationDetents([.medium])
        .presentationDragIndicator(.visible)
        .presentationBackground(InstantStyle.paper)
        .accessibilityIdentifier("person.card")
        .task(id: presence?.generation) { await presence?.refresh(client()) }
        .fullScreenCover(item: $photo) { PersonPhotoViewer(photo: $0) }
    }
}

struct PersonPhoto: Identifiable, Equatable {
    let name: String
    let address: String
    var id: String { address }

    init?(_ person: FamilyPerson) {
        guard let address = person.imageUrl, !address.isEmpty else { return nil }
        name = person.name
        self.address = address
    }
}

struct PersonPhotoViewer: View {
    let photo: PersonPhoto
    @Environment(\.dismiss) private var dismiss
    @State private var picture: UIImage?
    @State private var failed = false
    @State private var attempt = 0

    var body: some View {
        VStack(spacing: 0) {
            ZStack(alignment: .leading) {
                Text(photo.name).font(AppFont.rowTitle).lineLimit(1)
                    .frame(maxWidth: .infinity).padding(.horizontal, 56)
                    .accessibilityAddTraits(.isHeader)
                Button { dismiss() } label: {
                    ImpoIcon("x", size: 20).accessibilityHidden(true)
                        .frame(width: 44, height: 44).contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .background(InstantStyle.paperElevated, in: Circle())
                .accessibilityLabel("Close")
                .accessibilityIdentifier("image.close")
            }
            .frame(minHeight: 52).padding(.horizontal, AppSpace.s3)
            Group {
                if let picture {
                    ZoomableDeliveredImage(image: picture).accessibilityLabel(photo.name)
                } else if failed {
                    VStack(spacing: AppSpace.s3) {
                        ImpoIcon("photo", size: 32)
                        Text("Couldn't preview this image.").font(AppFont.body)
                        Text("Check your connection and try again.").font(AppFont.bodySmall)
                            .foregroundStyle(InstantStyle.muted).multilineTextAlignment(.center)
                        Button("Try again") { attempt += 1 }.buttonStyle(.bordered)
                    }.padding()
                } else { ProgressView("Loading image…") }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .overlay(alignment: .bottom) {
                if picture != nil, failed {
                    Button("Retry full image") { attempt += 1 }
                        .buttonStyle(.borderedProminent).padding(AppSpace.s3)
                        .accessibilityIdentifier("image.retryOriginal")
                }
            }
        }
        .foregroundStyle(InstantStyle.ink)
        .background(Color.black.ignoresSafeArea())
        .preferredColorScheme(.dark)
        .task(id: attempt) {
            failed = false
            if picture == nil { picture = FaceImages.shared.cached(photo.address) }
            do {
                let full = try await FaceImages.shared.full(photo.address)
                try Task.checkCancellation()
                picture = full
            } catch { if !Task.isCancelled { failed = true } }
        }
    }
}

extension View {
    func mentionsAuthor(_ author: MessageAuthor, with mention: MentionMemberAction?, card: PersonCardAction? = nil) -> some View {
        modifier(AuthorMentionGesture(author: author, mention: mention, card: card))
    }
}

private struct AuthorMentionGesture: ViewModifier {
    let author: MessageAuthor
    let mention: MentionMemberAction?
    let card: PersonCardAction?

    @ViewBuilder func body(content: Content) -> some View {
        if let card, !author.isGadget, !author.isSelf, let userId = author.userId {
            let shown = FamilyPerson(userId: userId, name: author.name, imageUrl: author.imageUrl, isPro: author.isPro)
            let person = MemberMention(userId: userId, name: author.name)
            content
                .onTapGesture { card(shown) }
                .onLongPressGesture(minimumDuration: MentionMemberAction.hold) {
                    guard let mention else { return }
                    Haptics.action(); mention(person)
                }
                .accessibilityElement()
                .accessibilityLabel(author.name)
                .accessibilityAddTraits(.isButton)
                .accessibilityAction { card(shown) }
                .accessibilityActions {
                    if let mention { Button(String(localized: "Mention \(author.name)")) { mention(person) } }
                }
                .accessibilityIdentifier("chat.message.author.picture")
        } else if let mention, !author.isGadget, !author.isSelf, let userId = author.userId {
            let person = MemberMention(userId: userId, name: author.name)
            content
                .onLongPressGesture(minimumDuration: MentionMemberAction.hold) { Haptics.action(); mention(person) }
                .accessibilityElement()
                .accessibilityLabel(String(localized: "Mention \(author.name)"))
                .accessibilityAddTraits(.isButton)
                .accessibilityAction { mention(person) }
                .accessibilityIdentifier("chat.message.author.picture")
        } else {
            content
        }
    }
}

struct MentionJumpButton: View {
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            Text(GroupMuteText.jump).font(AppFont.meta).lineLimit(1)
            .foregroundStyle(InstantStyle.unreadRed)
            .padding(.horizontal, AppSpace.s3).frame(minHeight: 36)
            .paperSurface(cornerRadius: 18)
            .contentShape(Capsule())
        }
        .buttonStyle(.plain)
        .frame(minWidth: 44, minHeight: 44)
        .accessibilityLabel(GroupMuteText.jumpLabel)
        .accessibilityIdentifier("chat.mentionJump")
    }
}

extension ChatMessage {
    var mentionsReader: Bool { (role == "assistant" || othersAuthor != nil) && mentions.contains(where: \.isSelf) }
}
