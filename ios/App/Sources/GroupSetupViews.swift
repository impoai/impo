import SwiftUI
import InstantClient
import ImageIO
import PhotosUI
import UniformTypeIdentifiers

enum GroupPictureColors {
    private static let stops: [String: (UInt32, UInt32)] = [
        "forest": (0x3F7D5E, 0x2A5A43), "orange": (0xF4A259, 0xE07B39), "blue": (0x6FA8F5, 0x3F78D9),
        "purple": (0xA58BF0, 0x7A5AD6), "pink": (0xF59AC0, 0xE0619A), "yellow": (0xF8D66D, 0xE9B530),
        "teal": (0x5CC7C0, 0x2A9C97), "gray": (0xAEB5BE, 0x7E8691),
    ]

    static func gradient(_ key: String) -> LinearGradient {
        let (top, bottom) = stops[key] ?? stops["forest"]!
        return LinearGradient(colors: [color(top), color(bottom)], startPoint: .top, endPoint: .bottom)
    }

    private static func color(_ hex: UInt32) -> Color {
        Color(red: Double((hex >> 16) & 0xFF) / 255, green: Double((hex >> 8) & 0xFF) / 255, blue: Double(hex & 0xFF) / 255)
    }
}

struct GroupStickerPicture: View {
    let picture: GroupPicture
    var size: CGFloat
    var animated = false

    private static let cache: NSCache<NSString, UIImage> = {
        let cache = NSCache<NSString, UIImage>()
        cache.countLimit = 64
        return cache
    }()

    private var photo: UIImage? {
        guard let value = picture.photo, value.utf8.count <= 43_692 else { return nil }
        if let image = Self.cache.object(forKey: value as NSString) { return image }
        guard let bytes = Data(base64Encoded: value), let image = UIImage(data: bytes) else { return nil }
        Self.cache.setObject(image, forKey: value as NSString)
        return image
    }

    var body: some View {
        ZStack {
            if let photo {
                Image(uiImage: photo).resizable().scaledToFill()
            } else if let scene = CircleScene(picture: picture) {
                CircleSceneTile(scene: scene, size: size)
            } else {
                let emoji = StickerStore.shared.sticker(picture.sticker)?.emoji ?? ""
                GroupPictureColors.gradient(picture.background)
                StickerView(id: picture.sticker, emoji: emoji, size: size * 0.7, still: !animated)
                    .task { await StickerStore.shared.loadCatalog() }
            }
        }
        .frame(width: size, height: size)
        .clipShape(RoundedRectangle(cornerRadius: size * 0.25, style: .continuous))
        .accessibilityHidden(true)
    }
}

struct GroupSetupDraft: Equatable {
    private(set) var template: GroupTemplate?
    var name = ""
    var picture: GroupPicture?
    var personality = true
    var skills: Set<String> = []
    var schedules: Set<String> = []

    mutating func choose(_ template: GroupTemplate) {
        self.template = template
        if FamilyRules.validName(name) == nil, let suggested = template.names.first { name = suggested }
        if let suggested = template.picture { picture = suggested }
        personality = true
        skills = Set(template.skills.map(\.id))
        schedules = Set(template.schedules.map(\.id))
    }

    func input(requestID: String, name: String?, picture: GroupPicture??) -> GroupSetupInput? {
        guard let template else { return nil }
        return GroupSetupInput(clientRequestId: requestID, template: template.id, personality: personality,
                               skills: template.skills.map(\.id).filter(skills.contains),
                               schedules: template.schedules.map(\.id).filter(schedules.contains),
                               picture: picture, name: name, timeZone: TimeZone.current.identifier)
    }
}

enum GroupSetupText {
    static func when(_ schedule: GroupTemplate.Schedule.When) -> String {
        let time = clock(schedule.time)
        guard schedule.frequency == "weekly", !schedule.weekdays.isEmpty else { return String(localized: "Every day \(time)") }
        let symbols = Calendar.current.shortWeekdaySymbols
        let days = schedule.weekdays.map { symbols[$0 % 7] }.joined(separator: ", ")
        return String(localized: "Every \(days) \(time)")
    }

    static func clock(_ value: String) -> String {
        let parts = value.split(separator: ":").compactMap { Int($0) }
        guard parts.count == 2, let date = Calendar.current.date(bySettingHour: parts[0], minute: parts[1], second: 0, of: Date()) else { return value }
        return date.formatted(date: .omitted, time: .shortened)
    }

    static func appName(_ toolkit: String) -> String {
        let known = ["googlecalendar": "Google Calendar", "googledrive": "Google Drive", "gmail": "Gmail", "notion": "Notion",
                     "googlesheets": "Google Sheets", "googledocs": "Google Docs", "slack": "Slack", "github": "GitHub"]
        return known[toolkit] ?? toolkit.prefix(1).uppercased() + toolkit.dropFirst()
    }

    static func summary(_ template: GroupTemplate) -> String? {
        if let first = template.schedules.first { return "\(when(first.schedule)) · \(first.title)" }
        return nil
    }
}

struct GroupSceneGrid: View {
    @Environment(AppModel.self) private var model
    @State private var catalog: [GroupTemplate]?
    let choose: (GroupTemplate) -> Void

    var body: some View {
        let templates = catalog ?? model.keptGroupTemplates()
        LazyVGrid(columns: [GridItem(.flexible(), spacing: AppSpace.s3), GridItem(.flexible(), spacing: AppSpace.s3)], spacing: AppSpace.s3) {
            ForEach(templates) { template in
                Button { choose(template) } label: {
                    card(title: template.name, detail: template.description, summary: GroupSetupText.summary(template)) {
                        if let picture = template.picture {
                            GroupStickerPicture(picture: picture, size: 44)
                        } else {
                            ImpoIcon(ImpoIconNames.assets[template.icon] == nil ? "users" : template.icon, size: 22).foregroundStyle(InstantStyle.iconStrong)
                                .frame(width: 44, height: 44).background(InstantStyle.secondary, in: RoundedRectangle(cornerRadius: 11, style: .continuous))
                        }
                    }
                }
                .buttonStyle(PressStyle())
                .accessibilityIdentifier("family.create.template.\(template.id)")
            }
        }
        .task(id: model.listeningAuthorizationID) {
            if let updated = await model.refreshGroupTemplates() { catalog = updated }
        }
    }

    private func card<Picture: View>(title: String, detail: String, summary: String?, @ViewBuilder picture: () -> Picture) -> some View {
        VStack(alignment: .leading, spacing: AppSpace.s2) {
            picture()
            Text(title).font(AppFont.rowTitle).foregroundStyle(InstantStyle.ink).lineLimit(2).fixedSize(horizontal: false, vertical: true)
            Text(detail).font(AppFont.meta).foregroundStyle(InstantStyle.muted).lineLimit(3, reservesSpace: true)
                .multilineTextAlignment(.leading)
            if let summary {
                HStack(spacing: 4) {
                    ImpoIcon("clock", size: 12)
                    Text(summary).lineLimit(1)
                }.font(AppFont.meta).foregroundStyle(InstantStyle.forest)
            }
        }
        .padding(AppSpace.s3)
        .frame(maxWidth: .infinity, minHeight: 150, maxHeight: .infinity, alignment: .topLeading)
        .paperSurface(cornerRadius: AppRadii.lg)
        .contentShape(Rectangle())
        .accessibilityElement(children: .combine)
    }
}

struct GroupSetupPlan: View {
    @Binding var draft: GroupSetupDraft
    let busy: Bool
    let error: String?
    let changeScene: () -> Void
    let submit: () -> Void
    @State private var choosingPicture = false
    @State private var roleShown = false
    @FocusState private var nameFocused: Bool

    var body: some View {
        VStack(alignment: .leading, spacing: AppSpace.s5) {
            header
            if let template = draft.template {
                section(String(localized: "Impo's role")) {
                    checkRow(id: "family.setup.role", kept: draft.personality, toggle: { draft.personality.toggle() }) {
                        VStack(alignment: .leading, spacing: AppSpace.s1) {
                            Text(template.name).font(AppFont.rowTitle).foregroundStyle(InstantStyle.ink)
                            Text(template.instructions).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                                .lineLimit(roleShown ? nil : 2).fixedSize(horizontal: false, vertical: true)
                            if !roleShown {
                                Button(String(localized: "Show all")) { roleShown = true }.font(AppFont.meta.weight(.semibold))
                                    .foregroundStyle(InstantStyle.forest).buttonStyle(PressStyle())
                            }
                        }
                    }
                }
                if !template.schedules.isEmpty {
                    section(String(localized: "Triggers")) {
                        ForEach(template.schedules) { schedule in
                            checkRow(id: "family.setup.schedule.\(schedule.id)", kept: draft.schedules.contains(schedule.id),
                                     toggle: { toggle(&draft.schedules, schedule.id) }) {
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(schedule.title).font(AppFont.rowTitle).foregroundStyle(InstantStyle.ink)
                                    Text(GroupSetupText.when(schedule.schedule)).font(AppFont.meta.weight(.semibold)).foregroundStyle(InstantStyle.forest)
                                    Text(schedule.goal).font(AppFont.meta).foregroundStyle(InstantStyle.muted).lineLimit(2)
                                }
                            }
                            if schedule.id != template.schedules.last?.id { divider }
                        }
                    }
                }
                if !template.skills.isEmpty {
                    section(String(localized: "Skills")) {
                        ForEach(template.skills) { skill in
                            checkRow(id: "family.create.skill.\(skill.id)", kept: draft.skills.contains(skill.id),
                                     toggle: { toggle(&draft.skills, skill.id) }) {
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(skill.command).font(AppFont.rowTitle).foregroundStyle(InstantStyle.ink)
                                    if !skill.description.isEmpty {
                                        Text(skill.description).font(AppFont.meta).foregroundStyle(InstantStyle.muted).lineLimit(2)
                                    }
                                }
                            }
                            if skill.id != template.skills.last?.id { divider }
                        }
                    }
                }
                if !template.connectors.isEmpty {
                    section(String(localized: "Apps to connect")) {
                        ForEach(template.connectors, id: \.self) { toolkit in
                            HStack(spacing: AppSpace.s3) {
                                ConnectorLogo(toolkit: toolkit, name: GroupSetupText.appName(toolkit), size: 28)
                                Text(GroupSetupText.appName(toolkit)).font(AppFont.rowTitle).foregroundStyle(InstantStyle.ink)
                                Spacer(minLength: 0)
                                Text("After setup").font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                            }.padding(.horizontal, AppSpace.s4).frame(minHeight: 52)
                            if toolkit != template.connectors.last { divider }
                        }
                    }
                }
                Text("You can change these later in Circle settings.")
                    .font(AppFont.meta).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
            }
            if busy { ProgressView(String(localized: "Setting up…")) }
            if let error {
                Text(error).font(AppFont.meta).foregroundStyle(InstantStyle.accent).fixedSize(horizontal: false, vertical: true)
                    .accessibilityIdentifier("family.setup.error")
            }
            HStack(spacing: AppSpace.s3) {
                Button(String(localized: "Other scenes"), action: changeScene).buttonStyle(SecondaryButtonStyle())
                    .accessibilityIdentifier("family.setup.scenes")
                Button(String(localized: "Set up"), action: submit)
                    .buttonStyle(PrimaryButtonStyle())
                    .disabled(FamilyRules.validName(draft.name) == nil)
                    .accessibilityIdentifier("family.setup.apply")
            }.disabled(busy)
        }
        .sheet(isPresented: $choosingPicture) {
            GroupPicturePicker(current: draft.picture, allowsFaces: true) { draft.picture = $0 }
                .presentationDetents([.large])
        }
    }

    private var header: some View {
        HStack(alignment: .top, spacing: AppSpace.s4) {
            Button { choosingPicture = true } label: {
                ZStack(alignment: .bottomTrailing) {
                    if let picture = draft.picture {
                        GroupStickerPicture(picture: picture, size: 76)
                    } else {
                        FamilyMark(size: 30).frame(width: 76, height: 76)
                            .background(InstantStyle.secondary, in: RoundedRectangle(cornerRadius: 19, style: .continuous))
                    }
                    ImpoIcon("pencil", size: 13).foregroundStyle(InstantStyle.iconStrong)
                        .frame(width: 26, height: 26).background(InstantStyle.paperElevated, in: Circle())
                        .overlay(Circle().strokeBorder(InstantStyle.border, lineWidth: 1)).offset(x: 6, y: 6)
                }
            }
            .buttonStyle(PressStyle())
            .accessibilityLabel(String(localized: "Change Circle picture"))
            .accessibilityIdentifier("family.setup.picture")
            VStack(alignment: .leading, spacing: AppSpace.s2) {
                Text("Circle name").font(AppFont.rowTitle).foregroundStyle(InstantStyle.ink).accessibilityHidden(true)
                TextField(text: $draft.name, prompt: Text("e.g. Weekend game night").foregroundStyle(InstantStyle.tertiary)) { Text("Circle name") }
                    .focused($nameFocused).submitLabel(.done)
                    .font(AppFont.ui).padding(.horizontal, AppSpace.s3).frame(minHeight: 44).fieldSurface(focused: nameFocused)
                    .accessibilityIdentifier("family.name.field")
                if let names = draft.template?.names, !names.isEmpty {
                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack(spacing: AppSpace.s2) {
                            ForEach(names, id: \.self) { suggestion in
                                Button(suggestion) { draft.name = suggestion; nameFocused = false }
                                    .font(AppFont.meta).foregroundStyle(draft.name == suggestion ? InstantStyle.paperElevated : InstantStyle.ink)
                                    .padding(.horizontal, AppSpace.s3).frame(minHeight: 30)
                                    .background(draft.name == suggestion ? InstantStyle.forest : InstantStyle.secondary, in: Capsule())
                                    .buttonStyle(PressStyle())
                            }
                        }
                    }.accessibilityIdentifier("family.setup.names")
                }
                if !draft.name.isEmpty, FamilyRules.validName(draft.name) == nil {
                    Text(FamilyText.invalidName).font(AppFont.meta).foregroundStyle(InstantStyle.destructive)
                }
            }
        }
    }

    private var divider: some View { Divider().padding(.leading, 52) }

    private func section<Content: View>(_ title: String, @ViewBuilder content: () -> Content) -> some View {
        VStack(alignment: .leading, spacing: AppSpace.s2) {
            SectionEyebrow(text: title)
            VStack(spacing: 0) { content() }.paperSurface()
        }
    }

    private func checkRow<Content: View>(id: String, kept: Bool, toggle: @escaping () -> Void, @ViewBuilder content: () -> Content) -> some View {
        Button(action: toggle) {
            HStack(alignment: .top, spacing: AppSpace.s3) {
                ImpoIcon(kept ? "square-check" : "square", size: 20)
                    .foregroundStyle(kept ? InstantStyle.forest : InstantStyle.icon).padding(.top, 1)
                content().frame(maxWidth: .infinity, alignment: .leading)
            }
            .padding(.horizontal, AppSpace.s4).padding(.vertical, AppSpace.s3)
            .contentShape(Rectangle())
        }
        .buttonStyle(RowPressStyle())
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(kept ? .isSelected : [])
        .accessibilityIdentifier(id)
    }

    private func toggle(_ set: inout Set<String>, _ id: String) {
        if set.contains(id) { set.remove(id) } else { set.insert(id) }
    }
}

struct GroupSetupDone: View {
    @Environment(AppModel.self) private var model
    @State private var connectors: ConnectorsModel?
    let owner: String
    let template: GroupTemplate?
    let result: GroupSetupResult?
    var group: Family?
    var invited: [InviteOutcome] = []
    let primaryTitle: String
    var secondaryTitle: String?
    var secondary: (() -> Void)?
    let primary: () -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: AppSpace.s5) {
            VStack(alignment: .leading, spacing: AppSpace.s2) {
                Text(result == nil ? String(localized: "Your Circle is ready") : String(localized: "Your Circle’s agent is ready"))
                    .font(AppFont.h3).foregroundStyle(InstantStyle.ink).accessibilityAddTraits(.isHeader)
                if result != nil {
                    Text("Impo will follow this plan and share updates in your Circle.")
                        .font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
                }
            }
            if let result {
                VStack(spacing: 0) {
                    if result.personality {
                        done(String(localized: "Impo's role"), detail: template?.name)
                    }
                    ForEach(result.schedules, id: \.id) { outcome in
                        let schedule = template?.schedules.first { $0.id == outcome.id }
                        if outcome.error == nil {
                            done(schedule?.title ?? outcome.id, detail: schedule.map { GroupSetupText.when($0.schedule) })
                        } else {
                            failed(schedule?.title ?? outcome.id, detail: outcome.error == "schedule_limit"
                                   ? String(localized: "This Circle already has 10 triggers. No trigger was added.")
                                   : String(localized: "Not added. Try again in Triggers."))
                        }
                    }
                    ForEach(result.skills, id: \.id) { skill in
                        let command = template?.skills.first { $0.id == skill.id }?.command ?? skill.file
                        done(command, detail: skill.added ? String(localized: "Skill added to Files") : String(localized: "Already in this Circle"))
                    }
                }.paperSurface().accessibilityIdentifier("family.setup.done")
            }
            if let group, !invited.isEmpty {
                InviteOutcomeList(group: group, outcomes: invited).accessibilityIdentifier("family.setup.invited")
            }
            if let toolkits = result?.connectors, !toolkits.isEmpty, let connectors {
                VStack(alignment: .leading, spacing: AppSpace.s2) {
                    SectionEyebrow(text: String(localized: "Connect apps"))
                    VStack(spacing: 0) {
                        ForEach(toolkits, id: \.self) { toolkit in connectRow(toolkit, connectors) }
                    }.paperSurface()
                    Text("Connect your own accounts now or later in your Circle’s Apps.")
                        .font(AppFont.meta).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
                }
            }
            Button(primaryTitle, action: { connectors?.pause(); primary() }).buttonStyle(PrimaryButtonStyle())
                .accessibilityIdentifier("family.setup.next")
            if let secondaryTitle, let secondary {
                Button(secondaryTitle, action: { connectors?.pause(); secondary() }).buttonStyle(SecondaryButtonStyle())
                    .accessibilityIdentifier("family.setup.open")
            }
        }
        .task {
            guard result?.connectors.isEmpty == false else { return }
            let setup = model.groupSetupConnectors(owner: owner)
            connectors = setup
            _ = setup.reload()
        }
    }

    private func done(_ title: String, detail: String?) -> some View {
        row(icon: "circle-check", tint: InstantStyle.success, title: title, detail: detail)
    }

    private func failed(_ title: String, detail: String) -> some View {
        row(icon: "circle-alert", tint: InstantStyle.destructive, title: title, detail: detail)
    }

    private func row(icon: String, tint: Color, title: String, detail: String?) -> some View {
        HStack(alignment: .top, spacing: AppSpace.s3) {
            ImpoIcon(icon, size: 20).foregroundStyle(tint).padding(.top, 1)
            VStack(alignment: .leading, spacing: 2) {
                Text(title).font(AppFont.rowTitle).foregroundStyle(InstantStyle.ink)
                if let detail { Text(detail).font(AppFont.meta).foregroundStyle(InstantStyle.muted) }
            }.frame(maxWidth: .infinity, alignment: .leading)
        }
        .padding(.horizontal, AppSpace.s4).padding(.vertical, AppSpace.s3)
        .accessibilityElement(children: .combine)
    }

    private func connectRow(_ toolkit: String, _ connectors: ConnectorsModel) -> some View {
        @Bindable var connectors = connectors
        let summary = connectors.connector(toolkit)
        let name = summary?.name ?? GroupSetupText.appName(toolkit)
        return HStack(spacing: AppSpace.s3) {
            ConnectorLogo(toolkit: toolkit, name: name, logoURL: summary?.logoURL, size: 32)
            Text(name).font(AppFont.rowTitle).foregroundStyle(InstantStyle.ink).frame(maxWidth: .infinity, alignment: .leading)
            if summary?.status == .connected {
                HStack(spacing: 4) { ImpoIcon("check", size: 14); Text("Connected") }
                    .font(AppFont.meta.weight(.semibold)).foregroundStyle(InstantStyle.success)
            } else if connectors.busyToolkit == toolkit {
                ProgressView().controlSize(.small)
            } else {
                Button(String(localized: "Connect")) { connectors.connect(toolkit, displayName: name) }
                    .font(AppFont.meta.weight(.semibold)).foregroundStyle(InstantStyle.paperElevated)
                    .padding(.horizontal, AppSpace.s3).frame(minHeight: 32).background(InstantStyle.forest, in: Capsule())
                    .buttonStyle(PressStyle()).disabled(!connectors.isAvailable || connectors.isBusy)
                    .accessibilityIdentifier("family.setup.connect.\(toolkit)")
            }
        }
        .padding(.horizontal, AppSpace.s4).frame(minHeight: 56)
        .sheet(item: $connectors.authorization, onDismiss: { connectors.refreshStatus(toolkit, checkAuthorization: true) }) { authorization in
            ConnectorAuthorizationSheet(url: authorization.url).ignoresSafeArea().swipeToDismiss()
        }
    }
}

private enum GroupPhotoSource: Equatable {
    case library(PhotosPickerItem)
    case file(URL)

    func load() async -> AvatarCropSource? {
        let image: UIImage?
        switch self {
        case .library(let selection):
            guard let data = try? await selection.loadTransferable(type: Data.self), !Task.isCancelled else { return nil }
            image = await Task.detached(priority: .userInitiated) {
                Self.thumbnail(CGImageSourceCreateWithData(data as CFData, nil))
            }.value
        case .file(let url):
            image = await Task.detached(priority: .userInitiated) {
                let scoped = url.startAccessingSecurityScopedResource()
                defer { if scoped { url.stopAccessingSecurityScopedResource() } }
                return Self.thumbnail(CGImageSourceCreateWithURL(url as CFURL, nil))
            }.value
        }
        return image.flatMap(AvatarCropSource.init)
    }

    nonisolated private static func thumbnail(_ source: CGImageSource?) -> UIImage? {
        guard let source, let image = CGImageSourceCreateThumbnailAtIndex(source, 0, [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceThumbnailMaxPixelSize: 2048,
            kCGImageSourceShouldCacheImmediately: true
        ] as CFDictionary) else { return nil }
        return UIImage(cgImage: image)
    }
}

struct GroupPicturePicker: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let current: GroupPicture?
    var allowsFaces = true
    let done: (GroupPicture?) -> Void
    @State private var choice: GroupPicture?
    @State private var choosingFile = false
    @State private var choosingPhoto = false
    @State private var selection: PhotosPickerItem?
    @State private var source: GroupPhotoSource?
    @State private var crop: AvatarCropSource?
    @State private var failed = false

    private var picture: GroupPicture {
        choice ?? current ?? GroupPicture(sticker: "impo/hello", background: "forest")
    }

    var body: some View {
        VStack(spacing: 0) {
            TopBar(title: String(localized: "Circle picture"), onBack: nil) {
                Button(String(localized: "Done")) {
                    done(picture)
                    dismiss()
                }
                .font(AppFont.ui.weight(.semibold)).foregroundStyle(InstantStyle.forest).buttonStyle(PressStyle())
                .accessibilityIdentifier("group.picture.done")
            }
            ScrollView {
                VStack(spacing: AppSpace.s4) {
                    GroupStickerPicture(picture: picture, size: 120, animated: true)
                        .id(picture).padding(.top, AppSpace.s2)
                    imageButtons
                    if source != nil { ProgressView() }
                    if failed { Text(String(localized: "Couldn’t use this picture. Choose another image.")).font(AppFont.body) }
                    if picture.photo == nil { colors }
                    StickerPanel(account: model.accountScope, identifier: "group.picture.stickers", choosing: true) { chosen in
                        choice = GroupPicture(sticker: chosen.id, background: picture.background)
                        failed = false
                        return true
                    }
                    if allowsFaces {
                        Button(String(localized: "Use members' photos")) {
                            done(nil)
                            dismiss()
                        }
                        .buttonStyle(TextButtonStyle()).accessibilityIdentifier("group.picture.faces")
                    }
                }.padding(.horizontal, AppLayout.pageInset).padding(.bottom, AppSpace.s6)
            }.scrollIndicators(.hidden)
        }
        .disabled(source != nil)
        .background { InstantBackground() }
        .foregroundStyle(InstantStyle.ink).tint(InstantStyle.forest)
        .photosPicker(isPresented: $choosingPhoto, selection: $selection, matching: .images)
        .onChange(of: selection) { _, item in
            if let item { source = .library(item); selection = nil }
        }
        .fileImporter(isPresented: $choosingFile, allowedContentTypes: [.image]) { result in
            switch result {
            case .success(let url): source = .file(url)
            case .failure(let error): failed = (error as NSError).code != NSUserCancelledError
            }
        }
        .task(id: source) {
            guard let source else { return }
            let scope = model.accountScope
            let loaded = await source.load()
            guard !Task.isCancelled, self.source == source else { return }
            self.source = nil
            guard model.accountScope == scope else { return }
            failed = loaded == nil
            crop = loaded
        }
        .fullScreenCover(item: Binding(get: { choosingPhoto || choosingFile ? nil : crop }, set: { crop = $0 })) { image in
            let scope = model.accountScope
            AvatarCropView(source: image, groupPicture: true) { data in
                guard crop?.id == image.id, scope == model.accountScope else { return }
                guard !data.isEmpty, data.count <= 32_768 else { failed = true; return }
                failed = false
                choice = GroupPicture(sticker: "impo/hello", background: "forest", photo: data.base64EncodedString())
            }
        }
    }

    private var imageButtons: some View {
        HStack(spacing: AppSpace.s4) {
            Button(String(localized: "Choose a photo")) { choosingPhoto = true }
                .accessibilityIdentifier("group.picture.photos")
            Button(String(localized: "Browse files")) { choosingFile = true }
                .accessibilityIdentifier("group.picture.files")
        }.buttonStyle(TextButtonStyle())
    }

    private var colors: some View {
        HStack(spacing: AppSpace.s2) {
            ForEach(GroupPicture.backgrounds, id: \.self) { key in
                let selected = picture.background == key
                Button { choice = GroupPicture(sticker: picture.sticker, background: key) } label: {
                    Circle().fill(GroupPictureColors.gradient(key)).frame(width: 32, height: 32)
                        .overlay(Circle().strokeBorder(InstantStyle.paperElevated, lineWidth: selected ? 3 : 0))
                        .overlay(Circle().strokeBorder(InstantStyle.forest, lineWidth: selected ? 1.5 : 0).padding(-3))
                }
                .buttonStyle(PressStyle())
                .accessibilityLabel(key)
                .accessibilityAddTraits(selected ? .isSelected : [])
                .accessibilityIdentifier("group.picture.color.\(key)")
            }
        }.frame(maxWidth: .infinity)
    }
}

struct GroupSetupSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let group: Family
    @State private var draft = GroupSetupDraft()
    @State private var step = Step.scene
    @State private var requestID = UUID().uuidString.lowercased()
    @State private var result: GroupSetupResult?

    private enum Step { case scene, plan, done }

    var body: some View {
        VStack(spacing: 0) {
            TopBar(title: title, onBack: step == .plan ? { step = .scene } : nil) {
                if step != .done {
                    Button(String(localized: "Cancel")) { dismiss() }.font(AppFont.ui).foregroundStyle(InstantStyle.muted).buttonStyle(PressStyle())
                }
            }
            PanelScroll {
                switch step {
                case .scene:
                    Text("Choose a role for your Circle’s agent. You can change its tasks and skills later.")
                        .font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
                    GroupSceneGrid { template in
                        draft.name = group.name
                        draft.picture = group.picture
                        draft.choose(template)
                        requestID = UUID().uuidString.lowercased()
                        step = .plan
                    }
                case .plan:
                    GroupSetupPlan(draft: $draft, busy: model.family.busy == "setup", error: model.family.actionError,
                                   changeScene: { step = .scene }, submit: apply)
                case .done:
                    GroupSetupDone(owner: group.id, template: draft.template, result: result, primaryTitle: String(localized: "Done")) { dismiss() }
                }
            }
        }
        .padding(.top, AppSpace.s2)
        .background { InstantBackground() }
        .foregroundStyle(InstantStyle.ink).tint(InstantStyle.forest)
        .interactiveDismissDisabled(model.family.busy == "setup")
        .onDisappear { model.family.actionError = nil }
    }

    private var title: String {
        switch step {
        case .scene: String(localized: "Set up with a scene")
        case .plan: draft.template?.name ?? String(localized: "Set up with a scene")
        case .done: String(localized: "All set")
        }
    }

    private func apply() {
        let name = FamilyRules.validName(draft.name)
        let picture: GroupPicture?? = draft.picture == group.picture ? nil : .some(draft.picture)
        guard let input = draft.input(requestID: requestID, name: name == group.name ? nil : name, picture: picture) else { return }
        Task {
            if let done = await model.family.setUp(input, owner: group.id, using: model) {
                result = done
                step = .done
            }
        }
    }
}

enum KnownPeopleText {
    static func groups(_ names: [String]) -> String {
        let shown = names.count > 2 ? Array(names.prefix(2)) + [String(localized: "\(names.count - 2) more")] : names
        return String(localized: "In \(ListFormatter.localizedString(byJoining: shown)) with you")
    }
}

struct KnownPersonLabel: View {
    let known: KnownPerson

    var body: some View {
        HStack(spacing: AppSpace.s3) {
            PersonAvatar(name: known.person.name, imageURL: known.person.imageUrl, size: 36)
            VStack(alignment: .leading, spacing: 2) {
                Text(known.person.name).font(AppFont.rowTitle).foregroundStyle(InstantStyle.ink).lineLimit(1)
                if !known.groups.isEmpty {
                    Text(KnownPeopleText.groups(known.groups)).font(AppFont.meta).foregroundStyle(InstantStyle.muted).lineLimit(1)
                }
            }.frame(maxWidth: .infinity, alignment: .leading)
        }
    }
}

struct KnownPeoplePicker: View {
    let people: [KnownPerson]
    @Binding var chosen: Set<String>
    @State private var showsAll = false

    private var shown: [KnownPerson] { showsAll || people.count <= 5 ? people : Array(people.prefix(5)) }

    var body: some View {
        if !people.isEmpty {
            VStack(alignment: .leading, spacing: AppSpace.s2) {
                SectionEyebrow(text: String(localized: "People you know"))
                VStack(spacing: 0) {
                    ForEach(shown) { known in
                        let kept = chosen.contains(known.id)
                        Button {
                            if kept { chosen.remove(known.id) } else { chosen.insert(known.id) }
                        } label: {
                            HStack(spacing: AppSpace.s3) {
                                ImpoIcon(kept ? "square-check" : "square", size: 20)
                                    .foregroundStyle(kept ? InstantStyle.forest : InstantStyle.icon).accessibilityHidden(true)
                                KnownPersonLabel(known: known)
                            }
                            .padding(.horizontal, AppSpace.s4).padding(.vertical, AppSpace.s2)
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(RowPressStyle())
                        .accessibilityElement(children: .combine)
                        .accessibilityAddTraits(kept ? .isSelected : [])
                        .accessibilityIdentifier("family.people.\(known.id)")
                        if known.id != shown.last?.id { Divider().padding(.leading, 84) }
                    }
                    if shown.count < people.count {
                        Divider()
                        Button(String(localized: "Show all (\(people.count))")) { showsAll = true }
                            .font(AppFont.meta.weight(.semibold)).foregroundStyle(InstantStyle.forest)
                            .frame(maxWidth: .infinity, minHeight: 44).buttonStyle(PressStyle())
                            .accessibilityIdentifier("family.people.all")
                    }
                }.paperSurface()
                Text("They get an invite in Impo and join when they accept.")
                    .font(AppFont.meta).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
            }
            .accessibilityElement(children: .contain)
            .accessibilityIdentifier("family.people")
        }
    }
}
