import SwiftUI
import InstantClient

enum BoostText {
    static let boost = String(localized: "Boost")
    static let boosted = String(localized: "Boosted")
    static let notBoosted = String(localized: "Not boosted")
    static let booster = String(localized: "Booster")
    static func boostedCount(_ count: Int) -> String { String(localized: "Boosted · \(count)") }
    static func state(_ boosts: Int) -> String { boosts > 0 ? boostedCount(boosts) : notBoosted }
    static func boosts(_ count: Int) -> String { String(localized: "\(count) Boosts") }
    static func free(_ free: Int, of total: Int) -> String { String(localized: "\(free) of \(total) Boosts available") }
    static let boostThisGroup = String(localized: "Boost this group")
    static let factPro = String(localized: "A Boosted group runs on Pro: the Power model, better images and more usage each week.")
    static let factMembers = String(localized: "Every Pro member has 2 Boosts and can put them on any group they're in.")
    static let zapMark = "\u{FFFC}"
    static let factLook = String(localized: "Look for \(zapMark) on a group's picture. Tap it to see who boosted.")
    static func pictureLabel(_ group: String) -> String { String(localized: "\(group), Boosted") }
    static let gotIt = String(localized: "Got it")
    static let openBoost = String(localized: "Open Boost")
    static func youBoosted(_ group: String) -> String { String(localized: "You boosted \(group)") }
    static func confirmTitle(_ group: String) -> String { String(localized: "Boost \(group)?") }
    static let useBoost = String(localized: "Use 1 Boost")
    static let notNow = String(localized: "Not now")
    static func confirmLeft(_ free: Int, of total: Int) -> String { String(localized: "After this, \(free) of \(total) Boosts are available.") }
    static let changed = String(localized: "This group just changed, so your Boost was not used. Check the new numbers first.")
    static let freeHint = String(localized: "Next you'll see Impo Pro. Nothing is charged yet.")
    static let confirmDetail = String(localized: "Your Boost counts right away. If you stop it later, it keeps counting until this group's weekly reset.")
    static let stop = String(localized: "Stop Boost")
    static func stopTitle(_ group: String) -> String { String(localized: "Stop boosting \(group)?") }
    static func stopDetail(_ ends: String) -> String { String(localized: "Your Boost keeps counting until \(ends). After that you can use it on another group.") }
    static let moveHere = String(localized: "Move here")
    static let moveScheduled = String(localized: "Scheduled")
    static let moveCancel = String(localized: "Cancel move")
    static func moveChoose(_ group: String) -> String { String(localized: "Choose one to move to \(group). It stays where it is until the weekly reset, then moves by itself.") }
    static func moveTitle(_ from: String, _ to: String) -> String { String(localized: "Move the Boost from \(from) to \(to)?") }
    static func moveDetail(_ from: String, _ when: String?) -> String {
        when.map { String(localized: "It moves \($0). Until then it still counts on \(from), and you can cancel.") }
            ?? String(localized: "It moves at the weekly reset. Until then it still counts on \(from), and you can cancel.")
    }
    static func movesTo(_ group: String, _ when: String) -> String { String(localized: "Moves to \(group) \(when)") }
    static func movesHere(_ when: String) -> String { String(localized: "Your Boost moves here \(when)") }
    static let allHere = String(localized: "Your Boosts are already on this group.")
    static let thisWeek = String(localized: "To get more usage this week, ask another Pro member to boost.")
    static func when(_ date: String?) -> String? { date.flatMap(ServerDate.parse).map { SettingsText.weekdayTime($0) } }
    static let allInUse = String(localized: "All your Boosts are in use")
    static let yours = String(localized: "Your Boosts")
    static func since(_ date: String) -> String { String(localized: "Since \(date)") }
    static func ends(_ date: String) -> String { String(localized: "Ends \(date)") }
    static let deletedGroup = String(localized: "Deleted group")
    static let proIncludes = String(localized: "Pro includes 2 Boosts")
    static let boostYourGroups = String(localized: "Boost your groups")
    static let benefitDetail = String(localized: "Pro includes 2 Boosts. A boosted group gets more weekly usage, the Power model and better images.")
    static let createdBoosted = String(localized: "One of your Boosts is on this group.")
    static let toUsePower = String(localized: "Boost this group to use Power")
    static let groupUsedUp = String(localized: "This group's weekly usage is used up. Impo uses a lighter model until it resets. A Boost adds more.")
    static let groupSpentImages = String(localized: "This group reached its weekly limit. Images are paused until it resets. A Boost adds more.")
    static let groupNoImage = String(localized: "There isn't enough of this week's allowance left for an image.")
    static func why(_ why: UsageWhy) -> String {
        switch why {
        case .lighter: groupUsedUp
        case .images: groupSpentImages
        case .noRoom: groupNoImage
        }
    }

    static let light = String(localized: "Light mode")
    static let notePrivate = String(localized: "Only you can see this")
    static func note(_ spent: SpentUsage, timeZone: TimeZone = .current, locale: Locale = .current) -> String {
        let when = ServerDate.parse(spent.resetsAt).map { SettingsText.weekdayTime($0, timeZone: timeZone, locale: locale) } ?? spent.resetsAt
        return spent.lighterModel
            ? String(localized: "This group reached its weekly limit, so a lighter model replied. The limit resets \(when).")
            : String(localized: "This group reached its weekly limit, so images are paused. The limit resets \(when).")
    }

    static func effect(_ effect: BoostEffect) -> (title: String, details: [String]) {
        switch effect {
        case .first(let first):
            let times = timesText(first.times)
            return (String(localized: "The first Boost gives this group \(times)× its weekly allowance"), firstLines(first))
        case .available(let what, let left):
            return (what == .both ? String(localized: "Power and images are available") : String(localized: "Images are available"),
                    [usageAfterBoost(left)])
        case .soon(let minutes):
            return (String(localized: "Resets in about \(minutes) min"), [String(localized: "You can keep chatting until then.")])
        case .one(_, _, let first?):
            let times = timesText(first.times)
            return (String(localized: "The first Boost should restore images"),
                    [String(localized: "It also gives this group \(times)× its weekly allowance.")] + firstLines(first))
        case .one(let what, let left, nil):
            let name = regained(what)
            return (String(localized: "One more Boost should restore \(name)"),
                    [usageAfterBoost(left)])
        case .more(let what, let needed, let powerOnly):
            let name = regained(what)
            return (String(localized: "It takes about \(needed) more Boosts to restore \(name)"),
                    [powerOnly ? String(localized: "With one, Power works but images do not.") : String(localized: "One is not enough.")])
        }
    }
    private static func firstLines(_ first: FirstBoost) -> [String] {
        [String(localized: "Your personal allowance stays the same."),
         first.powerChosen ? String(localized: "This group has chosen Power, which works while the group is Boosted.")
            : String(localized: "The owner or an admin can then choose Power.")]
    }
    private static func regained(_ what: BoostEffect.Regained) -> String {
        switch what {
        case .both: String(localized: "Power and images")
        case .power: String(localized: "boost.what.power", defaultValue: "Power")
        case .images: String(localized: "images")
        }
    }
    private static func timesText(_ value: Double) -> String { value.formatted(.number.precision(.fractionLength(0...1))) }
    private static func percentText(_ value: Int) -> String { (Double(value) / 100).formatted(.percent.precision(.fractionLength(0))) }
    private static func usageAfterBoost(_ left: Int) -> String {
        let percent = percentText(100 - left)
        return String(localized: "With one more Boost, about \(percent) of this week's allowance would be used.")
    }

    static let personalFooter = String(localized: "Only your own chats count here. Each group has its own usage.")
    static let groupFooter = String(localized: "Everyone in this group shares this usage. Boosts add more.")
    static let yourBoostStays = String(localized: "Your Boost here keeps counting until the group's weekly reset.")
    static let theirBoostStays = String(localized: "Their Boost here keeps counting until the group's weekly reset.")

    static func placed(_ boost: PlacedBoost) -> String? {
        if let next = boost.next, let name = next.name, let when = when(boost.endsAt) { return movesTo(name, when) }
        return when(since: boost.since, endsAt: boost.endsAt)
    }

    static func sinceLine(_ since: String) -> String? {
        ServerDate.parse(since).map { self.since($0.formatted(date: .abbreviated, time: .omitted)) }
    }
    static func endsLine(_ endsAt: String) -> String? { ServerDate.parse(endsAt).map { ends(SettingsText.weekdayTime($0)) } }
    static func when(since: String, endsAt: String?) -> String? { endsAt.flatMap(endsLine) ?? sinceLine(since) }
}

struct BoostBadge: View {
    let boosted: Bool
    var size: CGFloat = 14

    var body: some View {
        ImpoIcon(boosted ? "zap.fill" : "zap", size: size)
            .foregroundStyle(boosted ? InstantStyle.accent : InstantStyle.muted)
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(boosted ? BoostText.boosted : BoostText.notBoosted)
            .accessibilityIdentifier(boosted ? "group.badge.boosted" : "group.badge.notBoosted")
    }
}

struct BoostCreatedNotice: View {
    var body: some View {
        HStack(alignment: .firstTextBaseline, spacing: AppSpace.s2) {
            ImpoIcon("zap.fill", size: 15).foregroundStyle(InstantStyle.accent).accessibilityHidden(true)
            Text(BoostText.createdBoosted).font(AppFont.bodySmall).foregroundStyle(InstantStyle.ink)
                .fixedSize(horizontal: false, vertical: true)
        }
        .padding(AppSpace.s3).frame(maxWidth: .infinity, alignment: .leading)
        .background(InstantStyle.accentMuted, in: RoundedRectangle(cornerRadius: AppRadii.md, style: .continuous))
        .accessibilityElement(children: .combine).accessibilityIdentifier("family.create.boosted")
    }
}

struct BoosterMark: View {
    var size: CGFloat = 12
    var body: some View {
        ImpoIcon("zap.fill", size: size).foregroundStyle(InstantStyle.accent)
            .accessibilityLabel(BoostText.booster).accessibilityIdentifier("family.member.booster")
    }
}

struct BoostCornerBadge: View {
    let size: CGFloat

    var body: some View {
        ImpoIcon("zap.fill", size: (size * 0.6).rounded())
            .foregroundStyle(InstantStyle.onForest)
            .frame(width: size, height: size)
            .background(InstantStyle.accent, in: Circle())
            .padding(1.5)
            .background(InstantStyle.paper, in: Circle())
            .accessibilityHidden(true)
    }
}

struct BoostRing: ViewModifier {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    let boosted: Bool
    let size: CGFloat
    var round = false
    var moment: Int?

    private var badge: CGFloat {
        round ? min(22, max(14, (size * 0.36).rounded())) : min(18, max(12, (size * 0.28).rounded()))
    }
    private var corner: CGFloat { round ? BoostRingStroke.out + BoostRingStroke.line / 2 : badge / 2 + 1 }

    func body(content: Content) -> some View {
        let shown = boosted, isRound = round, side = size
        content
            .overlay {
                if let moment, !reduceMotion {
                    Color.clear.keyframeAnimator(initialValue: CGFloat(1), trigger: moment) { _, drawn in
                        BoostRingStroke(drawn: shown ? drawn : 0, round: isRound, size: side)
                    } keyframes: { _ in
                        MoveKeyframe(CGFloat.zero)
                        CubicKeyframe(1, duration: 0.45)
                    }
                } else if shown {
                    BoostRingStroke(drawn: 1, round: isRound, size: side)
                }
            }
            .overlay(alignment: .bottomTrailing) {
                if let moment, !reduceMotion {
                    BoostCornerBadge(size: badge).keyframeAnimator(initialValue: CGFloat(1), trigger: moment) { mark, scale in
                        mark.scaleEffect(scale).opacity(shown ? 1 : 0)
                    } keyframes: { _ in
                        MoveKeyframe(CGFloat.zero)
                        LinearKeyframe(CGFloat.zero, duration: 0.25)
                        SpringKeyframe(1, duration: 0.35, spring: .bouncy)
                    }
                    .offset(x: corner, y: corner)
                } else if shown {
                    BoostCornerBadge(size: badge).offset(x: corner, y: corner)
                }
            }
    }
}

struct BoostRingStroke: View {
    static let line: CGFloat = 2
    static let out: CGFloat = 3
    let drawn: CGFloat
    let round: Bool
    let size: CGFloat

    nonisolated init(drawn: CGFloat, round: Bool, size: CGFloat) {
        self.drawn = drawn
        self.round = round
        self.size = size
    }

    var body: some View {
        let out = Self.out
        RoundedRectangle(cornerRadius: round ? size / 2 + out : size * 0.28 + out, style: round ? .circular : .continuous)
            .trim(from: 0, to: drawn)
            .stroke(InstantStyle.accent, style: StrokeStyle(lineWidth: Self.line, lineCap: .round))
            .padding(-out)
            .allowsHitTesting(false)
            .accessibilityHidden(true)
    }
}

struct BoostInlineText: View {
    let text: String
    var zap: Color?
    @ScaledMetric(relativeTo: .footnote) private var zapSize: CGFloat = 13

    var body: some View {
        let parts = text.components(separatedBy: BoostText.zapMark)
        if parts.count > 1, let image = Self.zap(zapSize) {
            parts.dropFirst().reduce(Text(parts[0])) { line, part in
                let mark = Text(Image(uiImage: image)).baselineOffset(-zapSize * 0.15)
                return line + (zap.map { mark.foregroundStyle($0) } ?? mark) + Text(part)
            }
        } else {
            Text(text)
        }
    }

    private static func zap(_ size: CGFloat) -> UIImage? {
        guard let icon = ImpoIcon.image(named: "zap.fill") else { return nil }
        let frame = CGRect(origin: .zero, size: CGSize(width: size, height: size))
        return UIGraphicsImageRenderer(size: frame.size).image { _ in icon.draw(in: frame) }.withRenderingMode(.alwaysTemplate)
    }
}

struct GroupHeaderLightMode: View {
    let usage: SpaceUsage

    var body: some View {
        TimelineView(.everyMinute) { clock in
            if GroupUsageRules.lightMode(usage, now: clock.date) {
                Text(BoostText.light).foregroundStyle(InstantStyle.attention).fixedSize().modifier(GroupHeaderStatusPill())
            }
        }
    }
}

@MainActor @Observable final class GroupUsageModel {
    struct Note: Equatable {
        let submissionID: String
        let spent: SpentUsage
        let askedAt: Date
    }

    private var scope: String?
    private var usage: SpaceUsage?
    private var readAt: Date?
    private var pending: Note?
    private(set) var noteBoosts: MyBoosts?
    @ObservationIgnored private var drawn: Note?
    @ObservationIgnored private var readingScope: String?

    func usage(in scope: String?) -> SpaceUsage? { scope != nil && scope == self.scope ? usage : nil }

    func note(in scope: String?, now: Date = .now) -> Note? {
        guard scope != nil, scope == self.scope, let pending, shows(pending, now: now) else { return nil }
        return pending
    }

    func close() {
        scope = nil; usage = nil; readAt = nil; readingScope = nil
        dropNote()
    }

    func dismiss(_ note: Note) { if pending == note { dropNote() } }

    func take(_ read: SpaceUsage, startedAt: Date, scope: String) {
        open(scope)
        if let readAt, readAt > startedAt { return }
        usage = read; readAt = startedAt
        if let pending, !shows(pending, now: .now) { dropNote() }
    }

    func refresh(using model: AppModel, ifStale: Bool = false) async {
        guard model.isFamilyContext, let scope = model.listeningScope, let client = model.familyClient() else { return }
        let started = Date()
        if ifStale {
            if readingScope == scope { return }
            if self.scope == scope, let readAt, (0..<GroupUsageRules.freshFor).contains(started.timeIntervalSince(readAt)) { return }
        }
        readingScope = scope
        defer { if readingScope == scope { readingScope = nil } }
        if let read = try? await client.usage(), model.listeningScope == scope { take(read, startedAt: started, scope: scope) }
        if let note = self.note(in: scope), drawn == note { await readBoosts(note, using: model) }
    }

    func asked(_ submissionID: String, spent: SpentUsage?, shownFor: String?, scope: String, now: Date = .now) -> Bool {
        open(scope)
        dropNote()
        if let spent, GroupUsageRules.noteDue(spent, shownFor: shownFor, now: now) {
            pending = Note(submissionID: submissionID, spent: spent, askedAt: now)
        }
        return GroupUsageRules.receiptCallsForRead(usage, spent: spent, now: now)
    }

    func wasDrawn(_ note: Note, using model: AppModel) async {
        guard self.note(in: model.listeningScope) == note else { return }
        if drawn != note {
            drawn = note
            UsageNoteSeen.keep(note.spent.resetsAt, account: model.accountScope, owner: model.activeOwnerID ?? "personal")
            if model.isFamilyContext { await readBoosts(note, using: model) }
        }
        guard let resets = GroupUsageRules.date(note.spent.resetsAt) else { return }
        try? await Task.sleep(for: .seconds(max(0, resets.timeIntervalSinceNow)))
        if !Task.isCancelled { dismiss(note) }
    }

    private func readBoosts(_ note: Note, using model: AppModel) async {
        let read = try? await model.familyClient()?.familyBoosts().mine
        if pending == note, scope == model.listeningScope { noteBoosts = read }
    }

    private func shows(_ note: Note, now: Date) -> Bool {
        GroupUsageRules.noteShows(resetsAt: note.spent.resetsAt, usage: usage, readAfter: readAt.map { $0 > note.askedAt } ?? false, now: now)
    }

    private func open(_ scope: String) { if self.scope != scope { close(); self.scope = scope } }
    private func dropNote() { pending = nil; noteBoosts = nil; drawn = nil }
}

extension AppModel {
    var usageNote: (note: GroupUsageModel.Note, replyID: String)? {
        guard let note = groupUsage.note(in: listeningScope), note.spent.applies(inGroup: isFamilyContext),
              isFamilyContext || personalPlan?.isPro != true, let reply = conversation.reply(to: note.submissionID) else { return nil }
        return (note, reply)
    }

    func questionAccepted(_ submissionID: String, spent: SpentUsage?) {
        guard let scope = listeningScope else { return }
        let applicable = spent.flatMap { $0.applies(inGroup: isFamilyContext) ? $0 : nil }
        let shownFor = applicable == nil ? nil : UsageNoteSeen.shownFor(account: accountScope, owner: activeOwnerID ?? "personal")
        if groupUsage.asked(submissionID, spent: applicable, shownFor: shownFor, scope: scope), isFamilyContext {
            background { await $0.groupUsage.refresh(using: $0) }
        }
    }
}

enum UsageNoteSeen {
    static let prefix = "usage.noteShownFor."

    private static func key(_ account: String?, _ owner: String) -> String? {
        guard let account, !account.isEmpty else { return nil }
        return prefix + account + "|" + owner.lowercased()
    }
    static func shownFor(account: String?, owner: String, defaults: UserDefaults = .standard) -> String? {
        key(account, owner).flatMap { defaults.string(forKey: $0) }
    }
    static func keep(_ resetsAt: String, account: String?, owner: String, defaults: UserDefaults = .standard) {
        if let key = key(account, owner) { defaults.set(resetsAt, forKey: key) }
    }
}

struct UsageNoteRow: View {
    @Environment(AppModel.self) private var model
    let note: GroupUsageModel.Note
    let openBoost: () -> Void

    var body: some View {
        let personal = note.spent.action == "upgrade"
        HStack(alignment: .top, spacing: AppSpace.s2) {
            VStack(alignment: .leading, spacing: 0) {
                if !personal {
                    Text(BoostText.note(note.spent)).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
                        .fixedSize(horizontal: false, vertical: true)
                }
                HStack(spacing: AppSpace.s3) {
                    Text(personal ? String(localized: "Weekly limit reached") : BoostText.notePrivate)
                        .font(AppFont.meta).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
                    TimelineView(.everyMinute) { clock in
                        if personal || GroupUsageRules.noteLinks(model.groupUsage.noteBoosts, resetsAt: note.spent.resetsAt, now: clock.date) {
                            Button {
                                guard model.usageNote?.note == note else { return }
                                if personal { model.paywall = .plan } else { openBoost() }
                            } label: {
                                Text(personal ? String(localized: "Upgrade to Pro") : BoostText.boostThisGroup)
                                    .font(AppFont.meta.weight(.medium)).foregroundStyle(InstantStyle.ink)
                                    .fixedSize(horizontal: false, vertical: true).frame(minHeight: 44).contentShape(Rectangle())
                            }
                            .buttonStyle(.plain).accessibilityIdentifier(personal ? "chat.usageNote.upgrade" : "chat.usageNote.boost")
                        }
                    }
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            Button { model.groupUsage.dismiss(note) } label: {
                ImpoIcon("x", size: 15).foregroundStyle(InstantStyle.muted).frame(width: 44, height: 44).contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Close").accessibilityIdentifier("chat.usageNote.close")
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .accessibilityElement(children: .contain).accessibilityIdentifier("chat.usageNote")
        .task(id: note.submissionID) { await model.groupUsage.wasDrawn(note, using: model) }
    }
}

struct BoostStatePill: View {
    let boosted: Bool
    let count: Int?

    var body: some View {
        HStack(spacing: AppSpace.s1) {
            if boosted { ImpoIcon("zap.fill", size: 12).accessibilityHidden(true) }
            Text(!boosted ? BoostText.notBoosted : (count ?? 0) > 0 ? BoostText.boostedCount(count ?? 0) : BoostText.boosted)
                .lineLimit(1)
        }
        .font(AppFont.meta.weight(.semibold))
        .foregroundStyle(boosted ? InstantStyle.onForest : InstantStyle.muted)
        .padding(.horizontal, 10).padding(.vertical, 3)
        .background {
            if boosted { Capsule().fill(InstantStyle.accent) }
            else { Capsule().strokeBorder(InstantStyle.borderStrong, lineWidth: 1) }
        }
        .fixedSize()
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier(boosted ? "family.boost.pill.boosted" : "family.boost.pill.notBoosted")
    }
}

struct BoostFacts: View {
    var body: some View {
        VStack(alignment: .leading, spacing: AppSpace.s3) {
            fact("sparkles", BoostText.factPro)
            fact("users", BoostText.factMembers)
            fact("eye", BoostText.factLook)
        }
        .accessibilityElement(children: .contain).accessibilityIdentifier("boost.facts")
    }

    private func fact(_ icon: String, _ text: String) -> some View {
        HStack(alignment: .firstTextBaseline, spacing: AppSpace.s2) {
            ImpoIcon(icon, size: 15).foregroundStyle(InstantStyle.muted).accessibilityHidden(true)
                .alignmentGuide(.firstTextBaseline) { $0[.bottom] - 2 }
            BoostInlineText(text: text, zap: InstantStyle.accent)
                .font(AppFont.bodySmall).foregroundStyle(InstantStyle.ink)
                .frame(maxWidth: .infinity, alignment: .leading)
                .fixedSize(horizontal: false, vertical: true)
        }
        .accessibilityElement(children: .combine)
    }
}

struct BoostToast: View {
    let text: String

    var body: some View {
        HStack(spacing: AppSpace.s2) {
            ImpoIcon("zap.fill", size: 15).foregroundStyle(InstantStyle.accent).accessibilityHidden(true)
            Text(text).font(AppFont.meta.weight(.medium)).foregroundStyle(InstantStyle.ink).lineLimit(2)
        }
        .padding(.horizontal, AppSpace.s4).padding(.vertical, AppSpace.s2)
        .background(.regularMaterial, in: Capsule())
        .overlay(Capsule().strokeBorder(InstantStyle.border, lineWidth: 0.5))
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier("boost.toast")
    }
}

struct BoostIntroVisit: Identifiable, Equatable {
    let account: String
    let owner: String
    var id: String { account + "|" + owner }
}

enum BoostIntro {
    static let prefix = "boost.introSeen."

    static func shouldShow(account: String?, defaults: UserDefaults = .standard) -> Bool {
        guard let account = account?.lowercased(), !account.isEmpty else { return false }
        return !defaults.bool(forKey: prefix + account)
    }

    static func markSeen(account: String?, defaults: UserDefaults = .standard) {
        guard let account = account?.lowercased(), !account.isEmpty else { return }
        defaults.set(true, forKey: prefix + account)
    }

    static func reset(_ defaults: UserDefaults = .standard) {
        for key in defaults.dictionaryRepresentation().keys where key.hasPrefix(prefix) { defaults.removeObject(forKey: key) }
    }
}

struct BoostIntroSheet: View {
    let picture: SwitchLook.Picture
    let shown: () -> Void
    let close: () -> Void
    let openBoost: () -> Void

    var body: some View {
        ScrollView {
            VStack(spacing: AppSpace.s4) {
                GroupListPicture(picture: picture, personal: false, size: 64, boosted: true)
                    .accessibilityHidden(true).padding(.top, AppSpace.s5)
                Text(BoostText.boostYourGroups).font(AppFont.h2).foregroundStyle(InstantStyle.ink)
                    .multilineTextAlignment(.center).accessibilityAddTraits(.isHeader)
                BoostFacts()
                VStack(spacing: AppSpace.s2) {
                    Button(BoostText.gotIt, action: close).buttonStyle(PrimaryButtonStyle())
                        .accessibilityIdentifier("boost.intro.gotIt")
                    Button(BoostText.openBoost, action: openBoost).buttonStyle(TextButtonStyle())
                        .accessibilityIdentifier("boost.intro.open")
                }
                .padding(.top, AppSpace.s2)
            }
            .padding(.horizontal, AppSpace.s5).padding(.bottom, AppSpace.s4)
            .frame(maxWidth: 480)
            .frame(maxWidth: .infinity)
        }
        .scrollBounceBehavior(.basedOnSize)
        .presentationDetents([.medium])
        .presentationDragIndicator(.visible)
        .presentationBackground(InstantStyle.paper)
        .accessibilityIdentifier("boost.intro")
        .onAppear(perform: shown)
    }
}

struct BoostEffectBox: View {
    let effect: BoostEffect

    var body: some View {
        let text = BoostText.effect(effect)
        VStack(alignment: .leading, spacing: AppSpace.s1) {
            Text(text.title).font(AppFont.rowTitle).foregroundStyle(InstantStyle.ink).fixedSize(horizontal: false, vertical: true)
            ForEach(text.details, id: \.self) { line in
                Text(line).font(AppFont.meta).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
            }
        }
        .padding(AppSpace.s4).frame(maxWidth: .infinity, alignment: .leading).paperSurface()
        .accessibilityElement(children: .combine).accessibilityIdentifier("boost.effect")
    }
}

struct UsageCard: View {
    let usage: SpaceUsage
    let group: Bool
    var now = Date()

    private var notice: String? {
        if group { return GroupUsageRules.why(usage, now: now).map(BoostText.why) }
        return usage.usesLighterModel ? String(localized: "This week's usage is used up. Impo uses a lighter model until it resets.") : nil
    }

    var body: some View {
        VStack(alignment: .leading, spacing: AppSpace.s3) {
            HStack(spacing: AppSpace.s3) {
                Text(String(localized: "This week")).font(AppFont.rowTitle)
                Spacer(minLength: 4)
                Text(SettingsText.usage(usage, loading: false)).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
            }
            ProgressView(value: Double(min(max(usage.percent, 0), 100)), total: 100).progressViewStyle(.linear)
                .tint(usage.usesLighterModel ? InstantStyle.attention : InstantStyle.accent)
                .accessibilityLabel("Usage this week").accessibilityValue("\(String(describing: usage.percent))% used")
            if let resets = SettingsText.usageResets(usage.resetsAt) {
                Text(resets).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
            }
            if let notice { Text(notice).font(AppFont.meta).fixedSize(horizontal: false, vertical: true) }
        }.padding(AppSpace.s4).frame(maxWidth: .infinity, alignment: .leading).paperSurface()
            .accessibilityIdentifier("settings.usage.card")
    }
}

struct UsageUnavailable: View {
    let busy: Bool
    let retry: () -> Void
    var body: some View {
        VStack(alignment: .leading, spacing: AppSpace.s3) {
            Text("Usage is unavailable right now.").font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
            Button("Try again", action: retry)
                .buttonStyle(SecondaryButtonStyle()).fixedSize().disabled(busy)
                .accessibilityIdentifier("settings.usage.retry")
        }
    }
}

struct BoostersList: View {
    let boosts: [GroupBoost]

    var body: some View {
        let boosters = BoostRules.boosters(boosts)
        if !boosters.isEmpty {
            VStack(spacing: 0) {
                ForEach(Array(boosters.enumerated()), id: \.offset) { index, booster in
                    HStack(spacing: AppSpace.s3) {
                        PersonAvatar(name: booster.person.name, imageURL: booster.person.imageUrl, size: 36, isSelf: booster.person.isSelf)
                        VStack(alignment: .leading, spacing: 2) {
                            Text(booster.person.isSelf ? String(localized: "\(booster.person.name) (you)") : booster.person.name)
                                .font(AppFont.ui).foregroundStyle(InstantStyle.ink).lineLimit(1)
                            let detail = [booster.count > 1 ? BoostText.boosts(booster.count) : nil, booster.endsAt.flatMap(BoostText.endsLine)]
                                .compactMap { $0 }.joined(separator: " · ")
                            if !detail.isEmpty { Text(detail).font(AppFont.meta).foregroundStyle(InstantStyle.muted) }
                        }.frame(maxWidth: .infinity, alignment: .leading)
                        BoosterMark(size: 14)
                    }.padding(.horizontal, AppSpace.s3).padding(.vertical, AppSpace.s2)
                        .accessibilityElement(children: .combine).accessibilityIdentifier("boost.booster")
                    if index < boosters.count - 1 { Divider().padding(.leading, 60) }
                }
            }.paperSurface().accessibilityIdentifier("boost.boosters")
        }
    }
}

struct PlacedBoostRows: View {
    @Environment(AppModel.self) private var model
    let placed: [PlacedBoost]
    let busy: Bool
    let stop: (PlacedBoost) -> Void

    var body: some View {
        VStack(spacing: 0) {
            ForEach(placed) { boost in
                HStack(spacing: AppSpace.s3) {
                    GroupListPicture(picture: boost.picture.map { SwitchLook.Picture.sticker($0) } ?? (boost.name == nil ? SwitchLook.Picture.none : model.spaceLook(boost.ownerId).picture),
                                     personal: false, size: 36)
                    VStack(alignment: .leading, spacing: 2) {
                        Text(boost.name ?? BoostText.deletedGroup).font(AppFont.ui).foregroundStyle(InstantStyle.ink).lineLimit(1)
                        if let when = BoostText.placed(boost) {
                            Text(when).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                        }
                    }.frame(maxWidth: .infinity, alignment: .leading)
                    if boost.stoppable {
                        Button(BoostText.stop) { stop(boost) }
                            .buttonStyle(TextButtonStyle()).disabled(busy || model.listeningAuthorizationID == nil)
                            .accessibilityIdentifier("boost.stop")
                    }
                }.padding(.horizontal, AppSpace.s3).padding(.vertical, AppSpace.s2)
                    .accessibilityElement(children: .contain).accessibilityIdentifier("boost.placed")
                if boost.id != placed.last?.id { Divider().padding(.leading, 60) }
            }
        }.paperSurface()
    }
}

struct PersonalBoostsSection: View {
    let mine: MyBoosts
    let busy: Bool
    let openPlan: () -> Void
    let stop: (PlacedBoost) -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: AppSpace.s3) {
            SectionEyebrow(text: BoostText.yours)
            if mine.total <= 0 {
                Button(action: openPlan) { ListRowLabel(icon: "zap", title: BoostText.proIncludes) }
                    .buttonStyle(RowPressStyle()).paperSurface().accessibilityIdentifier("settings.usage.boosts.plan")
            } else {
                Text(BoostText.free(mine.free, of: mine.total)).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
                if !mine.placed.isEmpty { PlacedBoostRows(placed: mine.placed, busy: busy, stop: stop) }
            }
        }.accessibilityIdentifier("settings.usage.boosts")
    }
}

struct BoostStopChoice: Identifiable, Equatable {
    let boost: PlacedBoost
    let group: String
    let ends: String?
    var id: String { boost.id }

    @MainActor static func make(_ boost: PlacedBoost, knownReset: String?, model: AppModel) async -> BoostStopChoice {
        var reset = knownReset
        let listed = model.family.contexts.contains { $0.isFamily && $0.ownerId.lowercased() == boost.ownerId.lowercased() }
        if reset == nil, boost.name != nil, listed, let client = model.accountClient()?.owner(boost.ownerId) {
            reset = try? await client.usage().resetsAt
        }
        return BoostStopChoice(boost: boost, group: boost.name ?? BoostText.deletedGroup,
                               ends: reset.flatMap(ServerDate.parse).map { SettingsText.weekdayTime($0) })
    }
}

extension View {
    func boostStopConfirmation(_ choice: Binding<BoostStopChoice?>, stop: @escaping (PlacedBoost) -> Void) -> some View {
        alert(choice.wrappedValue.map { BoostText.stopTitle($0.group) } ?? "",
              isPresented: Binding(get: { choice.wrappedValue != nil }, set: { if !$0 { choice.wrappedValue = nil } }),
              presenting: choice.wrappedValue) { value in
            Button(BoostText.stop, role: .destructive) { stop(value.boost) }
            Button("Cancel", role: .cancel) {}
        } message: { value in
            Text(value.ends.map(BoostText.stopDetail) ?? BoostText.yourBoostStays)
        }
    }
}

@MainActor enum BoostStop {
    static func run(_ boost: PlacedBoost, model: AppModel) async throws -> MyBoosts? {
        guard let client = model.accountClient(), let login = model.listeningAuthorizationID else { return nil }
        let mine = try await client.stopBoost(id: boost.id)
        guard model.listeningAuthorizationID == login else { return nil }
        model.background { await $0.family.refresh(using: $0) }
        return mine
    }
}

struct BoostMoveSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let owner: String
    let group: String
    let mine: MyBoosts
    let spent: Bool
    let busy: Bool
    let error: String?
    let move: (PlacedBoost) -> Void
    let cancel: (BoostMove) -> Void
    @State private var asking: BoostStopChoice?

    var body: some View {
        let movable = BoostRules.movable(mine, to: owner)
        ScrollView {
            VStack(alignment: .leading, spacing: AppSpace.s4) {
                Text(BoostText.allInUse).font(AppFont.h3).foregroundStyle(InstantStyle.ink).accessibilityAddTraits(.isHeader)
                Text(movable.isEmpty ? BoostText.allHere : BoostText.moveChoose(group)).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
                    .fixedSize(horizontal: false, vertical: true)
                if !movable.isEmpty {
                    VStack(spacing: 0) {
                        ForEach(movable) { boost in
                            row(boost)
                            if boost.id != movable.last?.id { Divider().padding(.leading, 60) }
                        }
                    }.paperSurface()
                }
                if spent {
                    Text(BoostText.thisWeek).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                        .fixedSize(horizontal: false, vertical: true).accessibilityIdentifier("boost.move.thisWeek")
                }
                if let error { StatusLine(text: error, tone: .attention).accessibilityIdentifier("boost.move.error") }
                Button("Done") { dismiss() }.buttonStyle(SecondaryButtonStyle()).accessibilityIdentifier("boost.move.done")
            }
            .padding(.horizontal, AppSpace.s5).padding(.top, AppSpace.s5).padding(.bottom, AppSpace.s4)
        }
        .scrollBounceBehavior(.basedOnSize)
        .presentationDetents([.medium, .large]).presentationDragIndicator(.visible).presentationBackground(InstantStyle.paper)
        .accessibilityIdentifier("boost.move")
        .alert(asking.map { BoostText.moveTitle($0.group, group) } ?? "",
               isPresented: Binding(get: { asking != nil }, set: { if !$0 { asking = nil } }), presenting: asking) { choice in
            Button(BoostText.moveHere) { move(choice.boost) }
            Button("Cancel", role: .cancel) {}
        } message: { Text(BoostText.moveDetail($0.group, $0.ends)) }
    }

    private func row(_ boost: PlacedBoost) -> some View {
        HStack(spacing: AppSpace.s3) {
            GroupListPicture(picture: boost.picture.map { SwitchLook.Picture.sticker($0) } ?? (boost.name == nil ? SwitchLook.Picture.none : model.spaceLook(boost.ownerId).picture),
                             personal: false, size: 36)
            VStack(alignment: .leading, spacing: 2) {
                Text(boost.name ?? BoostText.deletedGroup).font(AppFont.ui).foregroundStyle(InstantStyle.ink).lineLimit(1)
                if let when = BoostText.placed(boost) { Text(when).font(AppFont.meta).foregroundStyle(InstantStyle.muted) }
            }.frame(maxWidth: .infinity, alignment: .leading)
            if let next = boost.next, next.isTo(owner) {
                Button(BoostText.moveCancel) { cancel(next) }.buttonStyle(TextButtonStyle()).fixedSize().disabled(busy).accessibilityIdentifier("boost.move.cancel")
            } else {
                Button(BoostText.moveHere) { Task { asking = await BoostStopChoice.make(boost, knownReset: boost.endsAt, model: model) } }
                    .buttonStyle(TextButtonStyle()).fixedSize().disabled(busy).accessibilityIdentifier("boost.move.here")
            }
        }.padding(.horizontal, AppSpace.s3).padding(.vertical, AppSpace.s2)
            .accessibilityElement(children: .contain).accessibilityIdentifier("boost.move.row")
    }
}

struct GroupBoostView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.scenePhase) private var phase
    let owner: String?
    var card: Card?
    @State private var picking = false
    @State private var usage: SpaceUsage?
    @State private var usageFailed = false
    @State private var boosts: FamilyBoosts?
    @State private var boostsFailed = false
    @State private var loading = false
    @State private var busy = false
    @State private var error: String?
    @State private var asking: Asking?
    @State private var changed = false
    @State private var now = Date()
    @State private var stopping: BoostStopChoice?
    @State private var paywall: ProPaywallReason?
    @State private var moment = 0
    @State private var toast: String?
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    struct Card {
        let short: Bool
        let openDetails: () -> Void
    }

    private struct Asking {
        let usage: SpaceUsage
        let free: Int
        let total: Int
        let own: Int
        let login: String?
    }

    private var open: Bool { owner != nil && owner?.lowercased() == model.activeOwnerID?.lowercased() }
    private var groupName: String { model.activeFamilyName ?? FamilyText.family }
    private var count: Int { boosts?.boosts.count ?? usage?.boosts ?? model.family.openFamily(owner)?.boosts ?? 0 }
    private var boosted: Bool {
        boosts.map { !$0.boosts.isEmpty } ?? model.family.openFamily(owner)?.boosted ?? model.groupBoosted(owner) ?? false
    }

    var body: some View {
        content
        .task(id: "\(owner ?? "")|\(model.listeningAuthorizationID ?? "")") {
            usage = nil; boosts = nil; usageFailed = false; boostsFailed = false; error = nil; changed = false; asking = nil; picking = false
            await load()
            while !Task.isCancelled {
                try? await Task.sleep(for: .seconds(30))
                if !Task.isCancelled { now = .now }
            }
        }
        .onChange(of: phase) { _, phase in if phase == .active { Task { await load() } } }
        .onChange(of: model.personalPlan?.isPro) { _, pro in if pro == true { Task { await load() } } }
        .syncs([SyncResource.family]) { await load() }
        .alert(BoostText.confirmTitle(groupName), isPresented: Binding(get: { asking != nil }, set: { if !$0 { asking = nil } }), presenting: asking) { asked in
            Button(BoostText.useBoost) { boost(asked) }
            Button(BoostText.notNow, role: .cancel) {}
        } message: { asked in Text(confirmation(asked)) }
        .boostStopConfirmation($stopping, stop: stop)
        .sheet(item: $paywall, onDismiss: { Task { await load() } }) { ProPaywallView(reason: $0) }
        .sheet(isPresented: $picking) {
            if let owner, let mine = boosts?.mine {
                BoostMoveSheet(owner: owner, group: groupName, mine: mine, spent: GroupUsageRules.lightMode(shownUsage, now: now), busy: busy, error: error,
                               move: move, cancel: cancelMove)
            }
        }
    }

    @ViewBuilder private var content: some View {
        if let card { cardView(card) } else { page }
    }

    private var shownUsage: SpaceUsage? { usage ?? model.groupUsage.usage(in: model.listeningScope) }

    private func cardView(_ card: Card) -> some View {
        let usage = shownUsage
        let spent = GroupUsageRules.lightMode(usage, now: now)
        let coming = owner.flatMap { group in boosts.flatMap { BoostRules.coming($0.mine, to: group) } }
        let main = !boosted && coming == nil || spent && coming == nil
        return VStack(alignment: .leading, spacing: AppSpace.s2) {
            HStack(spacing: AppSpace.s3) {
                Button(action: card.openDetails) {
                    HStack(spacing: AppSpace.s2) {
                        ImpoIcon(boosted ? "zap.fill" : "zap", size: card.short ? 13 : 17)
                            .foregroundStyle(boosted ? InstantStyle.onForest : InstantStyle.accent)
                            .frame(width: card.short ? 24 : 34, height: card.short ? 24 : 34)
                            .background(boosted ? InstantStyle.accent : InstantStyle.hover, in: Circle())
                        VStack(alignment: .leading, spacing: 2) {
                            HStack(spacing: AppSpace.s1) {
                                Text(spent ? String(localized: "Weekly limit reached") : BoostText.state(count)).font(AppFont.rowTitle)
                                    .foregroundStyle(spent ? InstantStyle.attention : InstantStyle.ink).lineLimit(1)
                                if card.short, !spent, let usage {
                                    Text("· " + SettingsText.usage(usage, loading: false)).font(AppFont.meta).foregroundStyle(InstantStyle.muted).lineLimit(1)
                                }
                                ImpoIcon("chevron-right", size: 13).foregroundStyle(InstantStyle.icon)
                            }
                            if !card.short, let detail = cardDetail(coming, usage: usage) {
                                Text(detail).font(AppFont.meta).foregroundStyle(InstantStyle.muted).lineLimit(2).multilineTextAlignment(.leading)
                            }
                        }
                        Spacer(minLength: 0)
                    }.frame(minHeight: 44).contentShape(Rectangle())
                }.buttonStyle(PressStyle()).accessibilityElement(children: .combine).accessibilityHint(BoostText.openBoost).accessibilityIdentifier("group.boost.details")
                Button(action: ask) {
                    Text(coming == nil ? BoostText.boost : BoostText.moveScheduled).font(AppFont.ui.weight(.semibold)).lineLimit(1)
                        .foregroundStyle(main ? InstantStyle.onForest : InstantStyle.forest)
                        .padding(.horizontal, AppSpace.s4).frame(minHeight: card.short ? 36 : 44)
                        .background(main ? InstantStyle.accent : InstantStyle.hover, in: Capsule())
                        .padding(.vertical, card.short ? 4 : 0).contentShape(Rectangle())
                }.buttonStyle(PressStyle()).fixedSize().disabled(busy || model.listeningAuthorizationID == nil)
                    .accessibilityLabel(coming == nil ? BoostText.boostThisGroup : BoostText.moveScheduled).accessibilityIdentifier("group.boost.add")
            }
            if !card.short, let usage {
                ProgressView(value: Double(min(max(usage.percent, 0), 100)), total: 100).progressViewStyle(.linear)
                    .tint(spent ? InstantStyle.attention : InstantStyle.accent).accessibilityHidden(true)
                Text([SettingsText.usage(usage, loading: false), SettingsText.usageResets(usage.resetsAt)].compactMap { $0 }.joined(separator: " · "))
                    .font(AppFont.meta).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
            }
            if changed { StatusLine(text: BoostText.changed, tone: .attention).accessibilityIdentifier("group.boost.changed") }
            if let error, !picking { StatusLine(text: error, tone: .attention).accessibilityIdentifier("group.boost.error") }
            if let toast {
                BoostToast(text: toast).task(id: moment) {
                    try? await Task.sleep(for: .seconds(3))
                    if !Task.isCancelled { self.toast = nil }
                }
            }
        }
        .padding(.horizontal, card.short ? AppSpace.s2 : AppSpace.s3).padding(.vertical, card.short ? 0 : AppSpace.s3).paperSurface()
        .accessibilityElement(children: .contain).accessibilityIdentifier("group.boost.card")
    }

    private func cardDetail(_ coming: PlacedBoost?, usage: SpaceUsage?) -> String? {
        if let coming, let when = BoostText.when(coming.endsAt) { return BoostText.movesHere(when) }
        if let effect = GroupUsageRules.effect(usage, now: now), !boosted || GroupUsageRules.boostIsMain(effect) { return BoostText.effect(effect).title }
        let names = BoostRules.boosters(boosts?.boosts ?? []).map(\.person.name)
        return names.isEmpty ? nil : names.formatted(.list(type: .and))
    }

    private var page: some View {
        SettingsPage(title: BoostText.boost, space: true) {
            PanelScroll {
                if open {
                    VStack(alignment: .leading, spacing: AppSpace.s4) {
                        HStack(spacing: AppSpace.s4) {
                            GroupListPicture(picture: owner.map { model.spaceLook($0).picture } ?? SwitchLook.Picture.none, personal: false, size: 56,
                                             boosted: boosted, moment: moment)
                                .accessibilityElement(children: .ignore)
                                .accessibilityLabel(boosted ? BoostText.pictureLabel(groupName) : groupName)
                                .accessibilityIdentifier(boosted ? "boost.picture.boosted" : "boost.picture")
                            Text(BoostText.state(count)).font(AppFont.h3).foregroundStyle(InstantStyle.ink)
                                .accessibilityIdentifier("boost.state")
                        }
                        BoostFacts()
                    }
                    if let usage { UsageCard(usage: usage, group: true, now: now) }
                    else if usageFailed { UsageUnavailable(busy: loading) { Task { await load() } } }
                    else { Text("Loading…").font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted) }
                    if let effect = GroupUsageRules.effect(usage, now: now) { BoostEffectBox(effect: effect) }
                    if let boosts {
                        BoostersList(boosts: boosts.boosts)
                        readerPart(boosts.mine)
                    } else if boostsFailed {
                        Button("Try again") { Task { await load() } }.buttonStyle(SecondaryButtonStyle()).fixedSize().disabled(loading)
                            .accessibilityIdentifier("boost.retry")
                    }
                    if changed { StatusLine(text: BoostText.changed, tone: .attention).accessibilityIdentifier("boost.changed") }
                    if let error { StatusLine(text: error, tone: .attention).accessibilityIdentifier("boost.error") }
                }
            }
        }
        .accessibilityIdentifier("boost.page")
        .overlay(alignment: .bottom) {
            ZStack {
                if let toast {
                    BoostToast(text: toast).padding(.horizontal, AppSpace.s4).padding(.bottom, AppSpace.s5)
                        .transition(.opacity)
                        .task(id: moment) {
                            try? await Task.sleep(for: .seconds(3))
                            if !Task.isCancelled { self.toast = nil }
                        }
                }
            }
            .animation(reduceMotion ? nil : .easeOut(duration: 0.2), value: toast)
        }
    }

    @ViewBuilder private func readerPart(_ mine: MyBoosts) -> some View {
        let offer = BoostOffer(mine)
        let here = owner.map { BoostRules.mine(mine, on: $0) } ?? []
        VStack(alignment: .leading, spacing: AppSpace.s3) {
            switch offer {
            case .paywall:
                boostButton { paywall = .boost }
                Text(BoostText.freeHint).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                    .fixedSize(horizontal: false, vertical: true).accessibilityIdentifier("boost.freeHint")
            case .boost(let free, let total):
                boostButton(ask).disabled(busy || model.listeningAuthorizationID == nil)
                Text(BoostText.free(free, of: total)).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
            case .allInUse:
                if let owner, !BoostRules.movable(mine, to: owner).isEmpty { boostButton(ask).disabled(busy || model.listeningAuthorizationID == nil) }
                Text(BoostText.allInUse).font(AppFont.rowTitle).foregroundStyle(InstantStyle.ink)
            }
            let shown = offer == .allInUse ? mine.placed : here
            if !shown.isEmpty {
                SectionEyebrow(text: BoostText.yours)
                PlacedBoostRows(placed: shown, busy: busy, stop: askStop)
            }
        }.accessibilityIdentifier("boost.mine")
    }

    @ViewBuilder private func boostButton(_ action: @escaping () -> Void) -> some View {
        let button = Button(BoostText.boostThisGroup, action: action).accessibilityIdentifier("boost.add")
        if GroupUsageRules.boostIsMain(GroupUsageRules.effect(usage, now: now)) { button.buttonStyle(PrimaryButtonStyle()) }
        else { button.buttonStyle(SecondaryButtonStyle()) }
    }

    private func confirmation(_ asked: Asking) -> String {
        let effect = GroupUsageRules.effect(asked.usage, now: now).map(BoostText.effect)
        let lines = effect.map { [$0.title] + $0.details } ?? []
        return (lines + [BoostText.confirmLeft(asked.free - 1, of: asked.total), BoostText.confirmDetail]).joined(separator: "\n")
    }

    private func current(_ target: String?, _ login: String?) -> Bool {
        target?.lowercased() == model.activeOwnerID?.lowercased() && login == model.listeningAuthorizationID
    }

    private func load() async {
        guard open, let client = model.familyClient() else { return }
        let target = owner, login = model.listeningAuthorizationID, started = Date()
        loading = true
        defer { loading = false }
        let readUsage = try? await client.usage()
        guard !Task.isCancelled, current(target, login) else { return }
        usage = readUsage; usageFailed = readUsage == nil; now = .now
        if let readUsage { keep(readUsage, startedAt: started) }
        let readBoosts = try? await client.familyBoosts()
        guard !Task.isCancelled, current(target, login) else { return }
        if let readBoosts { boosts = readBoosts }
        boostsFailed = readBoosts == nil && boosts == nil
    }

    private func keep(_ read: SpaceUsage, startedAt: Date) {
        if let scope = model.listeningScope { model.groupUsage.take(read, startedAt: startedAt, scope: scope) }
    }

    private func readBoth(_ client: InstantClient) async throws -> (usage: SpaceUsage, boosts: FamilyBoosts) {
        async let usage = client.usage()
        async let boosts = client.familyBoosts()
        return try await (usage, boosts)
    }

    private func show(_ read: (usage: SpaceUsage, boosts: FamilyBoosts), startedAt: Date) {
        usage = read.usage; usageFailed = false; boosts = read.boosts; boostsFailed = false; now = .now
        keep(read.usage, startedAt: startedAt)
    }

    private func own(_ mine: MyBoosts) -> Int { owner.map { BoostRules.mine(mine, on: $0).count } ?? 0 }

    private func ask() {
        guard open, !busy, asking == nil, let client = model.familyClient() else { return }
        let target = owner, login = model.listeningAuthorizationID, started = Date()
        busy = true; error = nil; changed = false
        Task {
            defer { busy = false }
            do {
                let read = try await readBoth(client)
                guard current(target, login) else { return }
                show(read, startedAt: started)
                switch BoostOffer(read.boosts.mine) {
                case .paywall: paywall = .boost
                case .allInUse: picking = true
                case .boost(let free, let total):
                    if let target, BoostRules.coming(read.boosts.mine, to: target) != nil { picking = true }
                    else { asking = Asking(usage: read.usage, free: free, total: total, own: own(read.boosts.mine), login: login) }
                }
            } catch {
                guard current(target, login) else { return }
                self.error = FamilyText.message(for: error)
            }
        }
    }

    private func placed(_ answer: FamilyBoosts) {
        boosts = answer
        moment += 1
        let notice = BoostText.youBoosted(groupName)
        toast = notice
        UIAccessibility.post(notification: .announcement, argument: notice)
        model.background { await $0.family.refresh(using: $0) }
    }

    private func settle(_ failure: any Error, asked: Asking, client: InstantClient) async {
        let target = owner, started = Date()
        let read = try? await readBoth(client)
        guard current(target, asked.login) else { return }
        if let read { show(read, startedAt: started) }
        switch GroupUsageRules.answer(failure, ownBefore: asked.own, ownAfter: read.map { own($0.boosts.mine) }) {
        case .placed: if let read { placed(read.boosts) }
        case .changed: changed = true
        case .error: error = FamilyText.message(for: failure)
        }
    }

    private func boost(_ asked: Asking) {
        guard open, !busy, let client = model.familyClient() else { return }
        let target = owner, login = model.listeningAuthorizationID
        guard asked.login == login else { return }
        busy = true; error = nil; changed = false
        Task {
            defer { busy = false }
            do {
                let answer = try await client.boostFamily(expected: ExpectedBoosts(asked.usage))
                guard current(target, login) else { return }
                placed(answer)
                await load()
            } catch let failure as InstantAPIError where failure.code == "subscription_required" {
                guard current(target, login) else { return }
                paywall = .boost
                await load()
            } catch {
                guard current(target, login) else { return }
                await settle(error, asked: asked, client: client)
            }
        }
    }

    private func move(_ boost: PlacedBoost) {
        change { client in try await client.moveBoost(id: boost.id) }
    }

    private func cancelMove(_ next: BoostMove) {
        change { client in
            _ = try await client.stopBoost(id: next.id)
            return try await client.familyBoosts()
        }
    }

    private func change(_ request: @escaping @Sendable (InstantClient) async throws -> FamilyBoosts) {
        guard open, !busy, let client = model.familyClient() else { return }
        let target = owner, login = model.listeningAuthorizationID
        busy = true; error = nil; changed = false
        Task {
            defer { busy = false }
            do {
                let answer = try await request(client)
                guard current(target, login) else { return }
                boosts = answer
                model.background { await $0.family.refresh(using: $0) }
            } catch {
                guard current(target, login) else { return }
                self.error = FamilyText.message(for: error)
                await load()
            }
        }
    }

    private func askStop(_ boost: PlacedBoost) {
        let reset = owner.map(boost.isOn) == true ? usage?.resetsAt : nil
        Task { stopping = await BoostStopChoice.make(boost, knownReset: reset, model: model) }
    }

    private func stop(_ boost: PlacedBoost) {
        guard !busy else { return }
        let target = owner, login = model.listeningAuthorizationID
        busy = true; error = nil
        Task {
            defer { busy = false }
            do {
                guard let mine = try await BoostStop.run(boost, model: model), current(target, login) else { return }
                if let shown = boosts { boosts = FamilyBoosts(boosts: shown.boosts, mine: mine) }
                await load()
            } catch {
                guard current(target, login) else { return }
                self.error = FamilyText.message(for: error)
            }
        }
    }
}
