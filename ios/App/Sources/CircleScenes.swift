import InstantClient
import SwiftUI

struct CircleScene: Hashable, Identifiable {
    let id: String
    let picture: GroupPicture?
    let template: GroupTemplate?

    static let blank = CircleScene(own: "blank")
    static let household = CircleScene(own: "household", "noto/1f3e0", "orange")
    static let couple = CircleScene(own: "couple", "noto/1f495", "purple")
    static let babyLog = CircleScene(own: "baby-log", "noto/1f423", "pink")
    static let elderCare = CircleScene(own: "elder-care", "noto/1fac2", "forest")
    static let trip = CircleScene(own: "trip", "noto/2708_fe0f", "blue")
    static let getTogether = CircleScene(own: "get-together", "noto/1f389", "purple")
    static let gameNight = CircleScene(own: "game-night", "noto/1f3b2", "pink")
    static let murderMystery = CircleScene(own: "murder-mystery", "noto/1f50e", "gray")
    static let workout = CircleScene(own: "workout", "noto/1f4aa", "forest")
    static let bookClub = CircleScene(own: "book-club", "noto/1f4da", "teal")
    static let renovation = CircleScene(own: "renovation", "noto/1f6e0_fe0f", "orange")
    static let studyGroup = CircleScene(own: "study-group", "noto/1f393", "yellow")
    static let teamWeekly = CircleScene(own: "team-weekly", "noto/1f680", "blue")
    static let coWrite = CircleScene(own: "co-write", "noto/270d_fe0f", "teal")

    static let allCases = [blank] + ownSections.flatMap(\.scenes)
    private static let ownSections: [(id: String, scenes: [CircleScene])] = [
        ("home", [household, couple, babyLog, elderCare]),
        ("friends", [trip, getTogether, gameNight, murderMystery, workout, bookClub]),
        ("projects", [renovation, studyGroup, teamWeekly, coWrite]),
    ]

    struct Section: Identifiable {
        let id: String
        let title: String
        fileprivate(set) var scenes: [CircleScene]

        static var allCases: [Section] {
            CircleScene.ownSections.map { Section(id: $0.id, title: CircleScene.localized("circleScene.section.\($0.id)"), scenes: $0.scenes) }
        }

        static func all(_ templates: [GroupTemplate]) -> [Section] {
            let own = allCases
            let more = GroupTemplate.Section(id: "more", name: String(localized: "More"))
            var sections: [Section] = []
            func add(_ scene: CircleScene, id: String, title: String) {
                if let index = sections.firstIndex(where: { $0.id == id }) { sections[index].scenes.append(scene) }
                else { sections.append(Section(id: id, title: title, scenes: [scene])) }
            }
            let scenes = templates.compactMap { template in CircleScene(template: template).map { (scene: $0, section: template.section) } }
            let grouped = scenes.contains { $0.section != nil }
            if grouped {
                for (scene, section) in scenes {
                    let home = own.first { $0.scenes.contains(scene) }
                    let section = section ?? home.map { GroupTemplate.Section(id: $0.id, name: $0.title) } ?? more
                    add(scene, id: section.id, title: section.name)
                }
            }
            let listed = Set(sections.flatMap(\.scenes))
            for section in own {
                for scene in section.scenes where !listed.contains(scene) { add(scene, id: section.id, title: section.title) }
            }
            if !grouped {
                for (scene, _) in scenes where scene.template != nil { add(scene, id: more.id, title: more.name) }
            }
            return sections
        }
    }

    private init(own id: String, _ sticker: String? = nil, _ background: String = "") {
        self.id = id
        picture = sticker.map { GroupPicture(sticker: $0, background: background) }
        template = nil
    }

    init?(template: GroupTemplate) {
        if let own = Self.allCases.first(where: { $0.id == template.id }) {
            guard own != .blank else { return nil }
            self = own
        } else {
            guard let picture = template.picture else { return nil }
            id = template.id
            self.picture = picture
            self.template = template
        }
    }

    init?(picture: GroupPicture, templates: [GroupTemplate] = []) {
        guard let scene = Self.allCases.first(where: { $0.picture == picture })
            ?? templates.first(where: { $0.picture == picture }).flatMap(CircleScene.init(template:)) else { return nil }
        self = scene
    }

    init(look: SwitchLook, templates: [GroupTemplate]) {
        if case .sticker(let picture) = look.picture { self = CircleScene(picture: picture, templates: templates) ?? .blank } else { self = .blank }
    }

    static func == (lhs: Self, rhs: Self) -> Bool { lhs.id == rhs.id }
    func hash(into hasher: inout Hasher) { hasher.combine(id) }

    var name: String {
        return template?.name ?? text("name")
    }
    var detail: String {
        return template?.description ?? text("detail")
    }
    var help: String { template.map { $0.help ?? $0.description } ?? text("help") }
    var openers: [String] {
        guard let template else { return (1...3).map { text("opener\($0)") } }
        return template.openers.isEmpty ? Self.blank.openers : template.openers
    }
    var role: String? {
        switch self {
        case .blank, .couple, .elderCare, .gameNight: text("role")
        default: nil
        }
    }

    static func isRole(_ personality: String) -> Bool { allCases.contains { $0.role == personality } }

    var tone: [Color] {
        let (top, bottom): (UInt32, UInt32) = switch picture?.background {
        case "orange": (0xFFEEDA, 0xFAD0A4)
        case "blue": (0xE2EFFC, 0xB7D4F4)
        case "purple": (0xECE7FC, 0xCFC3F2)
        case "pink": (0xFDE8EF, 0xF3C1D4)
        case "yellow": (0xFEF4D5, 0xF5DC95)
        case "teal": (0xDCF3EF, 0xA9DCD5)
        case "gray": (0xEEF1EE, 0xCCD5CF)
        default: (0xE3F2E5, 0xBFE0C8)
        }
        return [top, bottom].map { hex in
            Color(red: Double((hex >> 16) & 0xFF) / 255, green: Double((hex >> 8) & 0xFF) / 255, blue: Double(hex & 0xFF) / 255)
        }
    }

    private func text(_ part: String) -> String { Self.localized("circleScene.\(id).\(part)") }
    fileprivate static func localized(_ key: String) -> String { Bundle.main.localizedString(forKey: key, value: nil, table: nil) }
}

@MainActor @Observable
final class CircleCatalog {
    static let shared = CircleCatalog()

    private(set) var templates: [GroupTemplate] = []
    @ObservationIgnored private var refreshed: (language: String, at: Date)?

    func load(using model: AppModel) async {
        let language = InterfaceLanguage.current
        if refreshed?.language != language { templates = model.keptGroupTemplates() }
        if let refreshed, refreshed.language == language, Date().timeIntervalSince(refreshed.at) < 600 { return }
        guard let fresh = await model.refreshGroupTemplates() else { return }
        templates = fresh
        refreshed = (language, Date())
    }
}

struct CircleSceneTile: View {
    let scene: CircleScene
    let size: CGFloat

    var body: some View {
        if scene.template != nil, let picture = scene.picture { GroupStickerPicture(picture: picture, size: size) }
        else {
            CircleSceneArt(scene: scene, size: size)
        }
    }
}

private struct CircleSceneArt: View {
    @Environment(\.colorScheme) private var scheme
    let scene: CircleScene
    let size: CGFloat

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: size * 0.26, style: .continuous)
        Image("CircleScene-\(scene.id)").renderingMode(.original).resizable().scaledToFit()
            .frame(width: size * 0.84, height: size * 0.84)
            .frame(width: size, height: size)
            .background(LinearGradient(colors: scene.tone, startPoint: .top, endPoint: .bottom), in: shape)
            .overlay {
                shape.strokeBorder(LinearGradient(colors: [.white.opacity(0.55), .clear], startPoint: .top, endPoint: .center), lineWidth: 1)
            }
            .colorMultiply(Color(white: scheme == .dark ? 0.9 : 1))
            .overlay(shape.strokeBorder(InstantStyle.border, lineWidth: 0.6))
            .accessibilityHidden(true)
    }
}

struct CircleCreateForm: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dynamicTypeSize) private var typeSize
    @Binding var draft: GroupCreationDraft
    @FocusState private var naming: Bool
    @FocusState private var enteringContact: Bool
    @State private var choosingCountry = false

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            Text("What will you do together?").font(AppFont.h1).foregroundStyle(InstantStyle.ink)
                .fixedSize(horizontal: false, vertical: true).accessibilityAddTraits(.isHeader)
            Text("Pick a scene and Impo knows how to help. You can leave the name empty.")
                .font(AppFont.ui).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
                .padding(.top, AppSpace.s2)
            nameCard.padding(.top, AppSpace.s4)
            invitation.padding(.top, AppSpace.s5)
            VStack(alignment: .leading, spacing: 0) {
                wideCard(.blank).padding(.top, AppSpace.s5)
                ForEach(CircleScene.Section.all(CircleCatalog.shared.templates)) { section in
                    Text(section.title).font(AppFont.bodySmall.weight(.semibold)).foregroundStyle(InstantStyle.muted)
                        .padding(.horizontal, AppSpace.s1).padding(.top, AppSpace.s6).padding(.bottom, AppSpace.s2)
                        .accessibilityAddTraits(.isHeader)
                    LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 10), count: typeSize.isAccessibilitySize ? 1 : 2), spacing: 10) {
                        ForEach(section.scenes) { card($0) }
                    }
                }
            }
            .accessibilityElement(children: .contain).accessibilityLabel("Scenes")
        }
        .task(id: model.listeningAuthorizationID) { await CircleCatalog.shared.load(using: model) }
    }

    private var invitation: some View {
        VStack(alignment: .leading, spacing: AppSpace.s3) {
            Text(GroupCreationDraft.inviteRequired).font(AppFont.ui.weight(.medium))
                .foregroundStyle(InstantStyle.ink).fixedSize(horizontal: false, vertical: true)
            HStack(spacing: 0) {
                if PersonInviteInput.showsCountry(draft.contact), !draft.contact.isEmpty, let country = PhoneNumbers.country(draft.region) {
                    Button { choosingCountry = true } label: {
                        HStack(spacing: AppSpace.s1) {
                            Text(country.flag)
                            Text(verbatim: "+\(country.dialCode)").monospacedDigit()
                            ImpoIcon("chevron-down", size: 14)
                        }.padding(.horizontal, AppSpace.s3).frame(minHeight: 48)
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("Country: \(country.name), +\(String(country.dialCode))")
                    Rectangle().fill(InstantStyle.borderStrong).frame(width: 1, height: 24)
                }
                TextField("Email or phone number", text: $draft.contact)
                    .focused($enteringContact).textInputAutocapitalization(.never).autocorrectionDisabled()
                    .submitLabel(.done).padding(.horizontal, AppSpace.s3).frame(minHeight: 48)
                    .accessibilityIdentifier("family.create.contact")
            }
            .font(AppFont.body).foregroundStyle(InstantStyle.ink).fieldSurface(focused: enteringContact)
            .sheet(isPresented: $choosingCountry) { CountryPicker(selected: draft.region) { draft.region = $0 } }
            if let error = draft.selection(using: model).error, !enteringContact || error == GroupCreationDraft.cannotInviteSelf {
                Text(error).font(AppFont.meta).foregroundStyle(InstantStyle.destructive)
            }
            KnownPeoplePicker(people: draft.choices(using: model), chosen: $draft.people)
        }
        .disabled(!draft.invited.isEmpty)
    }

    private var nameCard: some View {
        HStack(alignment: .top, spacing: AppSpace.s3) {
            CircleSceneTile(scene: draft.scene, size: 64)
            VStack(alignment: .leading, spacing: AppSpace.s1) {
                HStack(spacing: AppSpace.s2) {
                    Text("Circle name").font(AppFont.rowTitle).foregroundStyle(InstantStyle.ink).accessibilityHidden(true)
                    Spacer(minLength: 0)
                    if draft.usesSceneName {
                        Text("Auto name").font(AppFont.meta.weight(.medium)).foregroundStyle(InstantStyle.forest)
                            .padding(.horizontal, AppSpace.s2).padding(.vertical, 1)
                            .background(InstantStyle.accentMuted, in: Capsule())
                    }
                }
                HStack(spacing: 0) {
                    TextField(text: $draft.typedName, prompt: Text(draft.scene.name).foregroundStyle(InstantStyle.muted)) { Text("Circle name") }
                        .focused($naming).submitLabel(.done).font(AppFont.scaled(17))
                        .padding(.leading, AppSpace.s3).frame(minHeight: 46)
                        .accessibilityIdentifier("family.name.field")
                    if !draft.typedName.isEmpty {
                        Button { draft.typedName = ""; naming = true } label: {
                            ImpoIcon("x", size: 17).foregroundStyle(InstantStyle.icon).frame(width: 44, height: 44).contentShape(Rectangle())
                        }
                        .buttonStyle(PressStyle()).accessibilityLabel("Clear and use the automatic name")
                        .accessibilityIdentifier("family.name.clear")
                    }
                }
                .fieldSurface(focused: naming)
                Group {
                    if draft.usesSceneName {
                        Text("Leave it empty to use “\(draft.scene.name)”")
                    }
                    else if draft.name == nil { Text(FamilyText.invalidName).foregroundStyle(InstantStyle.destructive) }
                    else { Text("Your own name stays when you change the scene") }
                }
                .font(AppFont.meta).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
            }
        }
        .padding(14).paperSurface(cornerRadius: 22)
    }

    private func wideCard(_ scene: CircleScene) -> some View {
        choice(scene) {
            HStack(spacing: AppSpace.s3) {
                CircleSceneTile(scene: scene, size: 46)
                words(scene).padding(.trailing, 30)
            }
        } badge: { $0.frame(maxHeight: .infinity, alignment: .center) }
    }

    private func card(_ scene: CircleScene) -> some View {
        choice(scene) {
            VStack(alignment: .leading, spacing: 9) {
                CircleSceneTile(scene: scene, size: 46)
                words(scene)
            }
            .frame(maxWidth: .infinity, minHeight: 114, maxHeight: .infinity, alignment: .topLeading)
        } badge: { $0 }
    }

    private func words(_ scene: CircleScene) -> some View {
        VStack(alignment: .leading, spacing: 3) {
            Text(scene.name).font(AppFont.rowTitle.weight(.semibold)).foregroundStyle(InstantStyle.ink)
            Text(scene.detail).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
        }
        .multilineTextAlignment(.leading).fixedSize(horizontal: false, vertical: true)
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    private func choice<Content: View, Badge: View>(_ scene: CircleScene, @ViewBuilder content: () -> Content,
                                                    badge: (AnyView) -> Badge) -> some View {
        let chosen = draft.scene == scene
        let shape = RoundedRectangle(cornerRadius: 18, style: .continuous)
        return Button {
            Haptics.tap()
            naming = false
            draft.scene = scene
        } label: {
            content()
                .padding(AppSpace.s3)
                .background { if chosen { shape.fill(InstantStyle.accentMuted) } }
                .paperSurface(cornerRadius: 18)
                .overlay { if chosen { shape.strokeBorder(InstantStyle.forest, lineWidth: 1.5) } }
                .overlay(alignment: .topTrailing) {
                    if chosen {
                        badge(AnyView(ImpoIcon("check", size: 14).foregroundStyle(InstantStyle.onForest)
                            .frame(width: 24, height: 24).background(InstantStyle.forest, in: Circle())))
                            .padding(11)
                    }
                }
                .contentShape(shape)
        }
        .buttonStyle(PressStyle())
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(chosen ? .isSelected : [])
        .accessibilityIdentifier(scene == .blank ? "family.create.blank" : "family.create.template.\(scene.id)")
    }
}

struct CircleCreateDock: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dynamicTypeSize) private var typeSize
    let draft: GroupCreationDraft
    let busy: Bool
    let create: () -> Void

    var body: some View {
        HStack(spacing: 10) {
            if !typeSize.isAccessibilitySize {
                CircleSceneTile(scene: draft.scene, size: 40)
                Text(draft.name ?? draft.typedName).font(AppFont.rowTitle.weight(.semibold)).foregroundStyle(InstantStyle.ink)
                    .lineLimit(1).frame(maxWidth: .infinity, alignment: .leading)
            }
            Button {
                create()
            } label: {
                if busy { ProgressView().tint(InstantStyle.onForest).accessibilityLabel("Creating…") }
                else {
                    Text("Create a Circle").lineLimit(1)
                }
            }
            .buttonStyle(PrimaryButtonStyle())
            .fixedSize(horizontal: !typeSize.isAccessibilitySize, vertical: false)
            .disabled(busy || draft.name == nil || draft.selection(using: model).people.isEmpty)
            .accessibilityIdentifier("family.create")
        }
        .padding(.leading, 10).padding([.vertical, .trailing], 8)
        .instantGlass(cornerRadius: 30)
    }
}
struct CircleWelcome: View {
    let scene: CircleScene
    let used: Set<String>
    let boosted: Bool
    let ask: (String) -> Bool
    let change: () -> Void
    let invite: (() -> Void)?
    let retry: (() -> Void)?
    @State private var sent: Set<String> = []

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            ImpoHomeMark(size: 68)
                .overlay(alignment: .bottomTrailing) {
                    CircleSceneTile(scene: scene, size: 36)
                        .padding(2.5)
                        .background(InstantStyle.paperElevated, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                        .offset(x: 19, y: 9)
                }
            Text("Just you and Impo here").font(AppFont.h2).foregroundStyle(InstantStyle.ink)
                .accessibilityAddTraits(.isHeader).padding(.top, AppSpace.s5)
            Text(scene.help).font(AppFont.body).foregroundStyle(InstantStyle.ink).padding(.top, AppSpace.s2)
            if boosted { BoostCreatedNotice().padding(.top, AppSpace.s4) }
            Text("Start with one of these").font(AppFont.bodySmall.weight(.medium)).foregroundStyle(InstantStyle.muted)
                .padding(.top, AppSpace.s5).padding(.bottom, AppSpace.s2)
            VStack(spacing: 9) {
                ForEach(Array(scene.openers.enumerated()), id: \.offset) { index, opener in row(opener, index: index) }
            }
            WrappingFlow(spacing: AppSpace.s4) {
                quiet("Change template", icon: "refresh-cw", id: "chat.circle.template", action: change)
                if let invite { quiet("Invite people", icon: "user-plus", id: "chat.invite.share", action: invite) }
                else if let retry { quiet("Try again", icon: "refresh-cw", id: "chat.invite.retry", action: retry) }
            }
            .padding(.top, AppSpace.s1)
        }
        .fixedSize(horizontal: false, vertical: true)
        .frame(maxWidth: .infinity, alignment: .leading)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("chat.inviteRequired")
    }

    private func row(_ opener: String, index: Int) -> some View {
        let done = used.contains(opener) || sent.contains(opener)
        return Button {
            guard !done, ask(opener) else { return }
            Haptics.action()
            sent.insert(opener)
        } label: {
            HStack(spacing: AppSpace.s3) {
                Text(opener).font(AppFont.scaled(16, weight: .medium)).foregroundStyle(done ? InstantStyle.muted : InstantStyle.ink)
                    .multilineTextAlignment(.leading).frame(maxWidth: .infinity, alignment: .leading)
                ImpoIcon(done ? "check" : "arrow-up", size: 17).foregroundStyle(InstantStyle.forest)
                    .frame(width: 34, height: 34).background(InstantStyle.accentMuted, in: Circle())
                    .accessibilityHidden(true)
            }
            .padding(.leading, AppSpace.s4).padding(.trailing, 10).padding(.vertical, 10)
            .frame(minHeight: 56)
            .paperSurface(cornerRadius: 18, shadow: !done)
            .contentShape(Rectangle())
        }
        .buttonStyle(PressStyle()).disabled(done)
        .accessibilityIdentifier("chat.circle.opener.\(index)")
    }

    private func quiet(_ title: LocalizedStringKey, icon: String, id: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack(spacing: AppSpace.s2) {
                ImpoIcon(icon, size: 17).accessibilityHidden(true)
                Text(title).font(AppFont.bodySmall.weight(.medium))
            }
            .foregroundStyle(InstantStyle.forest).frame(minHeight: 44).contentShape(Rectangle())
        }
        .buttonStyle(PressStyle()).accessibilityIdentifier(id)
    }
}

struct CircleSceneSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let owner: String
    let name: String
    let current: CircleScene
    @State private var choosing: CircleScene?

    var body: some View {
        VStack(spacing: 0) {
            TopBar(title: String(localized: "Change template"), onBack: nil, wrapsTitle: true) {
                Button { dismiss() } label: {
                    ImpoIcon("x", size: 20).foregroundStyle(InstantStyle.iconStrong).frame(width: 44, height: 44).contentShape(Rectangle())
                }
                .buttonStyle(PressStyle()).accessibilityLabel("Close")
            }
            Text("Your chat stays. The starting points change.")
                .font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted).multilineTextAlignment(.center)
                .padding(.horizontal, AppLayout.pageInset).padding(.bottom, AppSpace.s2)
            if let error = model.family.actionError {
                Text(error).font(AppFont.meta).foregroundStyle(InstantStyle.accent).multilineTextAlignment(.center)
                    .padding(.horizontal, AppLayout.pageInset).padding(.bottom, AppSpace.s2)
                    .accessibilityIdentifier("family.setup.error")
            }
            ScrollViewReader { reader in
                ScrollView {
                    VStack(alignment: .leading, spacing: 0) {
                        row(.blank)
                        ForEach(CircleScene.Section.all(CircleCatalog.shared.templates)) { section in
                            Text(section.title).font(AppFont.bodySmall.weight(.semibold)).foregroundStyle(InstantStyle.muted)
                                .padding(.horizontal, AppSpace.s2).padding(.top, AppSpace.s4).padding(.bottom, AppSpace.s1)
                                .accessibilityAddTraits(.isHeader)
                            ForEach(section.scenes) { row($0) }
                        }
                    }
                    .padding(.horizontal, 14).padding(.bottom, AppSpace.s6)
                }
                .onAppear { reader.scrollTo(current, anchor: .center) }
            }
            .disabled(choosing != nil)
        }
        .padding(.top, AppSpace.s2)
        .background { InstantBackground() }
        .foregroundStyle(InstantStyle.ink).tint(InstantStyle.forest)
        .presentationDragIndicator(.visible)
        .interactiveDismissDisabled(choosing != nil)
        .onDisappear { model.family.actionError = nil }
        .onChange(of: model.activeOwnerID) { _, _ in dismiss() }
    }

    private func row(_ scene: CircleScene) -> some View {
        Button { choose(scene) } label: {
            HStack(spacing: AppSpace.s3) {
                CircleSceneTile(scene: scene, size: 44)
                VStack(alignment: .leading, spacing: 2) {
                    Text(scene.name).font(AppFont.rowTitle.weight(.semibold)).foregroundStyle(InstantStyle.ink)
                    Text(scene.detail).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                }
                .multilineTextAlignment(.leading).frame(maxWidth: .infinity, alignment: .leading)
                if choosing == scene { ProgressView().controlSize(.small) }
                else if scene == current { ImpoIcon("check", size: 19).foregroundStyle(InstantStyle.forest).accessibilityHidden(true) }
            }
            .padding(.horizontal, 10).padding(.vertical, AppSpace.s2).frame(minHeight: 62)
            .background { if scene == current { RoundedRectangle(cornerRadius: 16, style: .continuous).fill(InstantStyle.accentMuted) } }
        }
        .buttonStyle(RowPressStyle(cornerRadius: 16))
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(scene == current ? .isSelected : [])
        .accessibilityIdentifier("chat.circle.template.\(scene.id)")
        .id(scene)
    }

    private func choose(_ scene: CircleScene) {
        guard scene != current else { dismiss(); return }
        guard choosing == nil else { return }
        choosing = scene
        Task {
            let changed = await model.family.use(scene, replacing: current, name: name == current.name ? scene.name : nil,
                                                 requestID: UUID().uuidString.lowercased(), owner: owner, using: model)
            choosing = nil
            if changed { dismiss() }
        }
    }
}
