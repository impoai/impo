import SwiftUI
import PhotosUI
import UniformTypeIdentifiers
import InstantClient

struct DriveView: View {
    @Environment(AppModel.self) private var model
    let onBack: () -> Void
    let embedded: Bool
    let openPhotos: (() -> Void)?
    let openSharedLinks: (() -> Void)?
    @Environment(\.dynamicTypeSize) private var typeSize
    @State private var highlight: DriveItem?
    @State private var drive = DriveModel()
    @State private var opener = DriveOpener()
    @State private var tab: Tab = .files
    @State private var skillsFailed = false
    @State private var folders: [DriveFolderStep] = []
    @State private var filter: DriveFilter = .all
    @State private var naming: DriveNaming?
    @State private var nameDraft = ""
    @State private var moving: DriveItem?
    @State private var hiding: DriveItem?
    @State private var versions: DriveItem?
    @State private var importing = false
    @State private var skillImportContext: DriveLinkContext?
    @State private var pickingPhotos = false
    @State private var photoItems: [PhotosPickerItem] = []
    @State private var uploads = 0
    @State private var failedUploads: [DriveUploadAttempt] = []
    @State private var notice: String?
    @State private var editing: DriveEditing?
    @State private var discarding: DriveWriting?
    @State private var revealing: String?

    private enum Tab: Hashable {
        case files, skills
    }

    init(onBack: @escaping () -> Void, start: DriveFolderDestination? = nil, embedded: Bool = false,
         openPhotos: (() -> Void)? = nil, openSharedLinks: (() -> Void)? = nil) {
        self.onBack = onBack
        self.embedded = embedded
        self.openPhotos = openPhotos
        self.openSharedLinks = openSharedLinks
        _highlight = State(initialValue: start?.highlighted)
        _folders = State(initialValue: start?.path ?? [])
    }

    private enum DriveNaming: Identifiable {
        case folder
        case document
        case rename(DriveItem)

        var id: String {
            switch self {
            case .folder: "folder"
            case .document: "document"
            case .rename(let item): item.id
            }
        }

        func accepts(_ name: String) -> Bool {
            if case .document = self { return DriveRules.documentName(name) != nil }
            return DriveRules.validName(name) != nil
        }
    }

    private var pending: [DriveWriting] {
        filter == .all || filter == .files ? model.driveWriting.newDocuments(in: model.driveWritingSpace, parentId: folders.last?.id) : []
    }

    private struct Load: Equatable {
        let scope: String?
        let location: DriveLocation
    }

    private var location: DriveLocation { DriveLocation(parentId: folders.last?.id, filter: filter) }
    private var viewingFolder: Bool { tab == .files && !folders.isEmpty }

    private var highlightedItem: DriveItem? {
        guard tab == .files, filter == .all, let highlight, highlight.parentId == location.parentId else { return nil }
        return highlight
    }

    private var shownItems: [DriveItem] {
        guard let highlightedItem, !drive.items.contains(where: { $0.id == highlightedItem.id }),
              !drive.answered || drive.nextCursor != nil else { return drive.items }
        return [highlightedItem] + drive.items
    }

    private var driveTitle: String { DriveText.title(inGroup: model.isFamilyContext) }

    @ViewBuilder private var shortcuts: some View {
        if let openPhotos {
            let layout = typeSize.isAccessibilitySize ? AnyLayout(VStackLayout(spacing: AppSpace.s2))
                                                      : AnyLayout(HStackLayout(spacing: AppSpace.s2))
            layout {
                Button(action: openPhotos) {
                    ListRowLabel(icon: "image", title: FeatureNames.photoRecap, trailing: openSharedLinks == nil ? "chevron-right" : nil)
                }.buttonStyle(RowPressStyle()).paperSurface().accessibilityIdentifier("drive.photos")
                if let openSharedLinks {
                    Button(action: openSharedLinks) {
                        ListRowLabel(icon: "link-2", title: String(localized: "Shared links"), trailing: nil)
                    }.buttonStyle(RowPressStyle()).paperSurface().accessibilityIdentifier("drive.sharedLinks")
                }
            }
            .padding(.horizontal, AppLayout.pageInset).padding(.bottom, AppSpace.s2)
        }
    }

    var body: some View {
        ZStack {
            if !embedded || viewingFolder { InstantBackground() }
            VStack(spacing: 0) {
                if !embedded || viewingFolder {
                    BackHeader(title: viewingFolder ? folders.last.map(DriveText.name) ?? driveTitle : driveTitle,
                               onBack: back, wrapsTitle: true) {
                        if tab == .skills { skillMenu } else { addMenu }
                    }
                }
                HStack(spacing: AppSpace.s2) {
                    Picker(driveTitle, selection: $tab) {
                        Text(driveTitle).tag(Tab.files)
                        Text(DriveText.skills).tag(Tab.skills)
                    }
                    .pickerStyle(.segmented)
                    .accessibilityIdentifier("drive.tabs")
                    if embedded, !viewingFolder {
                        if tab == .skills { skillMenu } else { addMenu }
                    }
                }
                .padding(.horizontal, AppLayout.pageInset).padding(.bottom, AppSpace.s2)
                if tab == .files {
                    if folders.isEmpty, filter == .all {
                        shortcuts
                    }
                    chips
                }
                if let message = notice ?? opener.error {
                    Text(message).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .padding(.horizontal, AppLayout.pageInset).padding(.bottom, AppSpace.s2)
                        .accessibilityIdentifier("drive.notice")
                }
                if tab == .skills { skillsContent } else { content }
            }.padding(.top, AppSpace.s2)
        }
        .foregroundStyle(InstantStyle.ink)
        .onChange(of: model.driveLinkContext) { _, _ in failedUploads = [] }
        .preference(key: GroupInPlaceBack.self, value: viewingFolder)
        .swipeBack(enabled: embedded && viewingFolder, coordinateSpace: .local, back)
        .task(id: tab == .files ? Load(scope: model.listeningScope, location: location) : nil) {
            model.resumeDriveWriting()
            guard tab == .files else { return }
            if drive.location != location || !drive.answered { drive.show(location, kept: model.keptDrive(location)) }
            await refresh()
        }
        .task(id: tab == .skills ? model.driveLinkContext : nil) {
            if tab == .skills { await refreshSkills() }
        }
        .onChange(of: tab) { _, _ in notice = nil }
        .syncs([SyncResource.drive]) { await refreshVisibleTab() }
        .driveOpener(opener)
        .fullScreenCover(item: $editing) { DriveEditorView(editing: $0) }
        .onChange(of: pending.map(\.itemId)) { _, _ in Task { await refresh() } }
        .onChange(of: model.driveChatDraft?.id) { _, draft in if draft != nil { opener.dismiss() } }
        .confirmationDialog(discarding.map { String(localized: "Discard \($0.name)?") } ?? "",
                            isPresented: Binding(get: { discarding != nil }, set: { if !$0 { discarding = nil } }),
                            titleVisibility: .visible, presenting: discarding) { writing in
            Button(String(localized: "Discard"), role: .destructive) {
                if let space = model.driveWritingSpace { model.driveWriting.discard(writing.itemId, in: space) }
            }
        } message: { _ in
            Text("It is only on this device.")
        }
        .alert(namingTitle, isPresented: Binding(get: { naming != nil }, set: { if !$0 { naming = nil } }), presenting: naming) { choice in
            TextField(String(localized: "Name"), text: $nameDraft)
            Button(choice.id == "folder" || choice.id == "document" ? String(localized: "Create") : String(localized: "Save")) { commitName(choice) }
                .disabled(!choice.accepts(nameDraft))
            Button("Cancel", role: .cancel) { naming = nil }
        }
        .confirmationDialog(hidingTitle, isPresented: Binding(get: { hiding != nil }, set: { if !$0 { hiding = nil } }),
                            titleVisibility: .visible, presenting: hiding) { item in
            Button(String(localized: "Hide"), role: .destructive) { hide(item) }
        } message: { _ in
            Text("It no longer shows in Files. A chat message that sent it still shows it.")
        }
        .sheet(item: $moving) { item in
            DriveMoveSheet(item: item) {
                if highlight?.id == item.id { highlight = nil }
                await refreshAfterChange()
            }
        }
        .sheet(item: $versions) { item in DriveVersionsSheet(item: item) { Task { await refreshAfterChange() } } }
        .fileImporter(isPresented: $importing, allowedContentTypes: importContentTypes, allowsMultipleSelection: true) { result in
            let context = skillImportContext
            skillImportContext = nil
            guard context == nil || model.driveLinkContext == context else { return }
            guard let urls = try? result.get() else { notice = String(localized: "Couldn't open that file. Try choosing it again."); return }
            uploadFiles(urls, toSkills: context != nil)
        }
        .photosPicker(isPresented: $pickingPhotos, selection: $photoItems, maxSelectionCount: 20, matching: .images)
        .onChange(of: photoItems) { _, picked in
            guard !picked.isEmpty else { return }
            photoItems = []
            uploadPhotos(picked)
        }
        .accessibilityIdentifier("drive.page")
    }

    private var namingTitle: String {
        if case .rename = naming { return String(localized: "Rename") }
        if case .document = naming { return String(localized: "New document") }
        return String(localized: "New folder")
    }

    private var hidingTitle: String {
        hiding.map { String(localized: "Hide \(DriveText.name($0))?") } ?? String(localized: "Hide")
    }

    private var addMenu: some View {
        Menu {
            Button { nameDraft = ""; naming = .document } label: { ImpoLabel(String(localized: "New document"), icon: "square-pen") }
                .accessibilityIdentifier("drive.add.document")
            Button { nameDraft = ""; naming = .folder } label: { ImpoLabel(String(localized: "New folder"), icon: "folder") }
            Button { pickingPhotos = true } label: { ImpoLabel(String(localized: "Upload photos"), icon: "image") }
            Button { skillImportContext = nil; importing = true } label: { ImpoLabel(String(localized: "Upload files"), icon: "upload") }
        } label: {
            ImpoIcon("plus", size: 20).foregroundStyle(InstantStyle.iconStrong).frame(width: 44, height: 44).contentShape(Rectangle())
        }
        .accessibilityLabel(String(localized: "Add to Files"))
        .accessibilityIdentifier("drive.add")
    }

    private var skillMenu: some View {
        Menu {
            Button(action: newSkill) { ImpoLabel(DriveText.newSkill, icon: "square-pen") }
            Button {
                guard let context = model.driveLinkContext else { return }
                skillImportContext = context
                importing = true
            } label: { ImpoLabel(String(localized: "Upload"), icon: "upload") }
        } label: {
            ImpoIcon("plus", size: 20).foregroundStyle(InstantStyle.iconStrong).frame(width: 44, height: 44).contentShape(Rectangle())
        }
        .accessibilityLabel(String(localized: "Add a skill"))
        .accessibilityIdentifier("drive.skills.add")
    }

    private var importContentTypes: [UTType] {
        guard skillImportContext != nil else { return [.data] }
        guard let markdown = UTType(filenameExtension: "md"), markdown != .plainText else { return [.plainText] }
        return [markdown, .plainText]
    }

    private func newSkill() {
        guard let context = model.driveLinkContext else { return }
        onBack()
        model.pendingSkillDraft = context
    }

    private var chips: some View {
        ScrollView(.horizontal) {
            HStack(spacing: AppSpace.s2) {
                chip(.all)
                chip(.photos)
                chip(.files)
                if model.isFamilyContext { personChip }
            }.padding(.horizontal, AppLayout.pageInset).padding(.vertical, AppSpace.s2)
        }.scrollIndicators(.hidden)
    }

    private func chip(_ option: DriveFilter) -> some View {
        Button(DriveText.filter(option)) { filter = option }
            .buttonStyle(ChoiceChipStyle(selected: filter == option)).fixedSize()
            .accessibilityAddTraits(filter == option ? .isSelected : [])
            .accessibilityIdentifier("drive.filter.\(option.key)")
    }

    private var personChip: some View {
        let selected: DrivePerson? = if case .person(let id, let name) = filter { DrivePerson(id: id, name: name) } else { nil }
        let people = DriveRules.people(members: model.drivePeople, items: drive.items)
        let listed = selected.map { chosen in people.contains(chosen) ? people : [chosen] + people } ?? people
        return Menu {
            ForEach(listed) { person in
                Button(person.name) { filter = .person(id: person.id, name: person.name) }
            }
        } label: {
            HStack(spacing: AppSpace.s1) {
                Text(selected?.name ?? String(localized: "By person"))
                ImpoIcon("chevron-down", size: 13).accessibilityHidden(true)
            }
        }
        .menuStyle(.button)
        .buttonStyle(ChoiceChipStyle(selected: selected != nil)).fixedSize()
        .disabled(listed.isEmpty)
        .accessibilityAddTraits(selected != nil ? .isSelected : [])
        .accessibilityIdentifier("drive.filter.person")
    }

    @ViewBuilder private var content: some View {
        let items = shownItems
        let pending = pending
        if items.isEmpty && pending.isEmpty && uploads == 0 && failedUploads.isEmpty {
            VStack(spacing: AppSpace.s3) {
                if drive.failed {
                    Text("Couldn't load these files.").font(AppFont.body)
                    Button("Try again") { Task { await refresh() } }.buttonStyle(SecondaryButtonStyle()).fixedSize()
                } else if !drive.answered {
                    ProgressView()
                } else {
                    ImpoIcon("folder", size: 32).foregroundStyle(InstantStyle.muted).accessibilityHidden(true)
                    Text("Nothing here yet").font(AppFont.rowTitle)
                    if folders.isEmpty && filter == .all {
                        Text("Photos and files sent in chat show up here.").font(AppFont.bodySmall)
                            .foregroundStyle(InstantStyle.muted).multilineTextAlignment(.center)
                    }
                }
            }
            .padding(AppSpace.s5).frame(maxWidth: .infinity, maxHeight: .infinity)
            .accessibilityIdentifier("drive.empty")
        } else {
            ScrollViewReader { reader in
                ScrollView {
                    LazyVStack(spacing: 0) {
                        uploadProgress
                        ForEach(pending) { writing in
                            pendingRow(writing)
                            Divider().padding(.leading, 70)
                        }
                        ForEach(items) { item in
                            row(item).id(item.id)
                            if item.id != items.last?.id { Divider().padding(.leading, 70) }
                        }
                        if drive.nextCursor != nil {
                            Group {
                                if drive.loadingMore { ProgressView().frame(minHeight: 44) }
                                else { Button("Load more") { Task { await loadMore() } }.frame(minHeight: 44) }
                            }
                            .padding(.horizontal, AppSpace.s3)
                                .onAppear { Task { await loadMore() } }
                        }
                    }
                    .paperSurface(cornerRadius: AppRadii.lg)
                    .padding(.horizontal, AppLayout.pageInset).padding(.top, AppSpace.s2).padding(.bottom, AppSpace.s8)
                }
                .scrollIndicators(.hidden)
                .refreshable { await refresh() }
                .onChange(of: highlightedItem.flatMap { item in items.firstIndex { $0.id == item.id } }, initial: true) { _, index in
                    if index != nil, let id = highlightedItem?.id { reader.scrollTo(id, anchor: .center) }
                }
            }
        }
    }

    private func pendingRow(_ writing: DriveWriting) -> some View {
        let space = model.driveWritingSpace
        return HStack(spacing: 0) {
            Button { edit(writing) } label: {
                HStack(spacing: AppSpace.s3) {
                    FileTypeTile(name: writing.name, mediaType: "text/markdown")
                    VStack(alignment: .leading, spacing: 2) {
                        Text(writing.name).font(AppFont.rowTitle).foregroundStyle(InstantStyle.ink)
                            .lineLimit(2).multilineTextAlignment(.leading)
                        Text(DriveText.state(writing, sending: model.driveWriting.isSending(writing.itemId, in: space)) ?? "")
                            .font(AppFont.meta).foregroundStyle(InstantStyle.muted).lineLimit(1)
                    }.frame(maxWidth: .infinity, alignment: .leading)
                }
                .padding(.leading, AppSpace.s3).padding(.vertical, AppSpace.s2).frame(minHeight: 60)
                .contentShape(Rectangle())
            }
            .buttonStyle(RowPressStyle())
            .accessibilityElement(children: .combine)
            .accessibilityIdentifier("drive.file.pending")
            Menu {
                Button(role: .destructive) { discarding = writing } label: { ImpoLabel(String(localized: "Discard"), icon: "trash-2") }
            } label: {
                ImpoIcon("ellipsis", size: 18).foregroundStyle(InstantStyle.icon).frame(width: 44, height: 44).contentShape(Rectangle())
            }
            .accessibilityLabel(String(localized: "More actions for \(writing.name)"))
            .accessibilityIdentifier("drive.pending.menu")
        }
    }

    private func edit(_ writing: DriveWriting) {
        guard let space = model.driveWritingSpace else { return }
        editing = DriveEditing(space: space, seed: writing, text: writing.draft ?? writing.unsaved ?? "", shown: nil,
                               continued: writing.draft != nil || writing.refusal != nil)
    }

    @ViewBuilder private var uploadProgress: some View {
        if uploads > 0 {
            HStack(spacing: AppSpace.s3) {
                ProgressView().controlSize(.small)
                Text("Uploading…").font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
            }.frame(maxWidth: .infinity, alignment: .leading).padding(AppSpace.s3)
        }
        ForEach(failedUploads) { attempt in
            VStack(alignment: .leading, spacing: AppSpace.s1) {
                Text(attempt.file.name).font(AppFont.rowTitle)
                Text("Upload failed").font(AppFont.meta).foregroundStyle(InstantStyle.destructive)
                HStack(spacing: AppSpace.s4) {
                    Button("Retry") {
                        upload([attempt])
                    }
                    Button("Remove") { failedUploads.removeAll { $0.id == attempt.id } }
                }.frame(minHeight: 44)
            }
            .frame(maxWidth: .infinity, alignment: .leading).padding(AppSpace.s3)
            .accessibilityIdentifier("drive.upload.failed")
        }
    }

    private var skillsContent: some View {
        let listing = model.keptDriveSkills
        let skills = listing?.skills ?? []
        return ScrollView {
            if skills.isEmpty && uploads == 0 && failedUploads.isEmpty {
                VStack(spacing: AppSpace.s3) {
                    if listing != nil {
                        ImpoIcon("file-code", size: 32).foregroundStyle(InstantStyle.muted).accessibilityHidden(true)
                        Text("Skills are Markdown files in Files › docs › skills. Impo follows them when you type their command.")
                            .font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted).multilineTextAlignment(.center)
                        Button(DriveText.newSkill, action: newSkill).buttonStyle(SecondaryButtonStyle())
                            .accessibilityIdentifier("drive.skills.new")
                    } else if skillsFailed {
                        Text("Couldn't load the skills.").font(AppFont.body)
                        Button("Try again") { Task { await refreshSkills() } }.buttonStyle(SecondaryButtonStyle())
                    } else {
                        ProgressView()
                    }
                }
                .padding(AppSpace.s5).frame(maxWidth: .infinity)
                .accessibilityIdentifier("drive.skills.empty")
            } else {
                LazyVStack(spacing: 0) {
                    uploadProgress
                    ForEach(skills) { skill in
                        row(skill.item, skill: skill)
                        if skill.id != skills.last?.id { Divider().padding(.leading, 70) }
                    }
                }
                .paperSurface(cornerRadius: AppRadii.lg)
                .padding(.horizontal, AppLayout.pageInset).padding(.top, AppSpace.s2).padding(.bottom, AppSpace.s8)
            }
        }
        .scrollIndicators(.hidden)
        .refreshable { await refreshSkills() }
        .accessibilityIdentifier("drive.skills")
    }

    private func row(_ item: DriveItem, skill: DriveSkill? = nil) -> some View {
        let space = model.driveWritingSpace
        let state = item.isFolder ? nil : DriveText.state(model.driveWriting.writing(item.id, in: space),
                                                          sending: model.driveWriting.isSending(item.id, in: space))
        return HStack(spacing: 0) {
            Button { open(item) } label: {
                HStack(spacing: AppSpace.s3) {
                    if skill != nil {
                        FileTypeTile(name: item.name, mediaType: "text/markdown").accessibilityHidden(true)
                    } else {
                        DriveItemIcon(item: item)
                    }
                    VStack(alignment: .leading, spacing: 2) {
                        Text(skill?.command ?? DriveText.name(item)).font(AppFont.rowTitle).foregroundStyle(InstantStyle.ink)
                            .lineLimit(2).multilineTextAlignment(.leading)
                        let detail = skill?.description ?? DriveText.detail(item, agent: model.groupAgentName)
                        if !detail.isEmpty {
                            Text(detail).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                                .lineLimit(skill == nil ? 1 : 3).multilineTextAlignment(.leading)
                        }
                        if let state {
                            Text(state).font(AppFont.meta).foregroundStyle(InstantStyle.muted).lineLimit(1)
                        }
                    }.frame(maxWidth: .infinity, alignment: .leading)
                    if revealing == item.id || (item.fileId != nil && opener.opening == item.fileId) {
                        ProgressView().controlSize(.small)
                    }
                }
                .padding(.leading, AppSpace.s3).padding(.vertical, AppSpace.s2).frame(minHeight: 60)
                .contentShape(Rectangle())
            }
            .buttonStyle(RowPressStyle())
            .accessibilityElement(children: .combine)
            .accessibilityIdentifier(skill != nil ? "drive.skill" : item.isFolder ? "drive.folder" : "drive.file")
            .accessibilityAddTraits(item.id == highlightedItem?.id ? .isSelected : [])
            itemMenu(item)
        }
        .background(item.id == highlightedItem?.id ? InstantStyle.accentMuted : .clear)
    }

    @ViewBuilder private func itemMenu(_ item: DriveItem) -> some View {
        let place = DriveRules.changesPlace(item), hides = DriveRules.showsHide(item)
        if !item.isFolder || place || hides {
            Menu {
                if !item.isFolder {
                    Button { talk(item, toAgent: true) } label: { ImpoLabel(String(localized: "Ask \(model.groupAgentName)"), icon: "sparkles") }
                        .accessibilityIdentifier("drive.item.ask")
                    if model.isFamilyContext && model.groupWorkAccess.allowsWork {
                        Button { talk(item, toAgent: false) } label: { ImpoLabel(String(localized: "Comment in chat"), icon: "message-circle") }
                            .accessibilityIdentifier("drive.item.comment")
                    }
                    Button { versions = item } label: { ImpoLabel(String(localized: "Versions"), icon: "history") }
                }
                if place {
                    Button { nameDraft = item.name; naming = .rename(item) } label: { ImpoLabel(String(localized: "Rename"), icon: "pencil") }
                    Button { moving = item } label: { ImpoLabel(String(localized: "Move"), icon: "arrow-right") }
                }
                if hides {
                    Button(role: .destructive) { hiding = item } label: { ImpoLabel(String(localized: "Hide"), icon: "eye-off") }
                }
                if !item.isFolder {
                    if filter != .all {
                        Button { showInFiles(item) } label: { ImpoLabel(DriveText.showInFiles, icon: "folder") }
                    }
                    if let file = item.currentVersion?.deliveredFile {
                        Button { notice = nil; opener.download(file, using: model) } label: { ImpoLabel(DriveText.download, icon: "download") }
                    }
                }
            } label: {
                ImpoIcon("ellipsis", size: 18).foregroundStyle(InstantStyle.icon).frame(width: 44, height: 44).contentShape(Rectangle())
            }
            .accessibilityLabel(String(localized: "More actions for \(DriveText.name(item))"))
            .accessibilityIdentifier("drive.item.menu")
        } else {
            Color.clear.frame(width: 44, height: 44).accessibilityHidden(true)
        }
    }

    private func back() {
        guard viewingFolder else { onBack(); return }
        folders.removeLast()
        filter = .all
        notice = nil
    }

    private func talk(_ item: DriveItem, toAgent: Bool) {
        let own = model.driveWritingSpace.flatMap { model.driveWriting.writing(item.id, in: $0) }
        let version = own?.hasUnsaved == true ? nil : item.currentVersion?.id
        model.driveChatDraft = DriveChatDraft(quote: nil, file: DriveFileReference(itemId: item.id, versionId: version, name: item.name),
                                              toAgent: toAgent)
    }

    private func showInFiles(_ item: DriveItem) {
        guard revealing == nil, let context = model.driveLinkContext, let client = model.listeningClient() else { return }
        revealing = item.id
        notice = nil
        Task {
            defer { revealing = nil }
            do {
                let detail = try await client.driveItem(item.id)
                guard model.driveLinkContext == context else { return }
                folders = detail.path
                filter = .all
                highlight = detail.item
                tab = .files
            } catch {
                guard model.driveLinkContext == context, !(error is CancellationError) else { return }
                notice = DriveRules.isUnavailable(error) ? DriveText.unavailableLink : String(localized: "Couldn't load these files.")
            }
        }
    }

    private func open(_ item: DriveItem) {
        notice = nil
        if item.isFolder {
            folders.append(DriveFolderStep(id: item.id, name: item.name, system: item.system))
            filter = .all
            return
        }
        guard let file = item.currentVersion?.deliveredFile else { return }
        opener.open(file, of: item, photos: DriveRules.photos(in: drive.items), using: model)
    }

    private func refresh() async {
        guard let source = model.driveSource() else { return }
        await drive.refresh(fetch: source.fetch, keep: source.keep)
    }

    private func refreshSkills() async {
        let context = model.driveLinkContext
        do {
            try await model.refreshDriveSkills()
            skillsFailed = false
        } catch {
            guard !Task.isCancelled, !(error is CancellationError), model.driveLinkContext == context else { return }
            skillsFailed = true
        }
    }

    private func refreshVisibleTab() async {
        if tab == .skills { await refreshSkills() } else { await refresh() }
    }

    private func refreshAfterChange(uploadedSkills: Bool = false) async {
        await refresh()
        if uploadedSkills || tab == .skills || model.keptDriveSkills != nil { await refreshSkills() }
    }

    private func loadMore() async {
        guard let source = model.driveSource() else { return }
        await drive.loadMore(fetch: source.fetch)
    }

    private func change(clearsHighlight itemID: String? = nil, _ work: @escaping @MainActor (InstantClient) async throws -> Void) {
        guard let client = model.listeningClient(), let scope = model.listeningScope else { return }
        notice = nil
        Task {
            do {
                try await work(client)
                if model.listeningScope == scope, itemID == highlight?.id { highlight = nil }
            } catch is CancellationError {
                return
            } catch {
                guard model.listeningScope == scope else { return }
                notice = DriveRules.failure(error, fallback: DriveText.saveFailed)
            }
            guard model.listeningScope == scope else { return }
            await refreshAfterChange()
        }
    }

    private func commitName(_ choice: DriveNaming) {
        naming = nil
        guard let name = DriveRules.validName(nameDraft) else { return }
        let parentId = folders.last?.id
        switch choice {
        case .document:
            guard let named = DriveRules.documentName(nameDraft), let space = model.driveWritingSpace else { return }
            notice = nil
            editing = DriveEditing(space: space, seed: DriveWriting(itemId: DriveWritingStore.newId(), name: named, parentId: parentId, base: nil),
                                   text: "", shown: nil, continued: false)
        case .folder: change { _ = try await $0.createDriveFolder(id: UUID().uuidString.lowercased(), name: name, parentId: parentId) }
        case .rename(let item): change { _ = try await $0.renameDriveItem(item.id, name: name) }
        }
    }

    private func hide(_ item: DriveItem) {
        hiding = nil
        change(clearsHighlight: item.id) { try await $0.hideDriveItem(item.id) }
    }

    private func uploadFiles(_ urls: [URL], toSkills: Bool) {
        guard let context = model.driveLinkContext else { return }
        let parentId = toSkills ? nil : folders.last?.id
        notice = nil
        uploads += urls.count
        Task {
            defer { uploads -= urls.count }
            var attempts: [DriveUploadAttempt] = []
            for url in urls {
                guard model.driveLinkContext == context else { return }
                if toSkills && url.pathExtension.lowercased() != "md" {
                    notice = String(localized: "Choose Markdown files ending in .md.")
                    continue
                }
                do {
                    let source = try await Task.detached(priority: .userInitiated) { try LocalAttachment(copying: url) }.value
                    let file = DriveUploadFile(name: url.lastPathComponent, mediaType: SharedInbox.mediaType(fileName: url.lastPathComponent),
                                               bytes: source.bytes, original: source)
                    attempts.append(DriveUploadAttempt(file: file, parentId: parentId, toSkills: toSkills))
                } catch {
                    guard model.driveLinkContext == context else { return }
                    notice = error is LocalAttachment.Failure ? String(localized: "Choose a file up to 200 MB.")
                        : String(localized: "Couldn't open that file. Download it to your device and try again.")
                }
            }
            if model.driveLinkContext == context { upload(attempts) }
        }
    }

    private func uploadPhotos(_ picked: [PhotosPickerItem]) {
        guard let context = model.driveLinkContext else { return }
        let parentId = folders.last?.id
        uploads += picked.count
        Task {
            defer { uploads -= picked.count }
            var attempts: [DriveUploadAttempt] = []
            for item in picked {
                guard model.driveLinkContext == context else { return }
                do {
                    guard let source = try await item.loadTransferable(type: LocalAttachment.self),
                          let photo = await Task.detached(priority: .userInitiated, operation: { ImageEncoder.photoUpload(source.bytes) }).value else {
                        throw InstantClientError.invalidResponse
                    }
                    let base = "Photo-" + UUID().uuidString.prefix(8)
                    let file: DriveUploadFile
                    switch photo {
                    case .sendCopy(let copy): file = DriveUploadFile(name: base + ".jpg", mediaType: "image/jpeg", bytes: copy.data)
                    case .original(let mediaType, let fileExtension):
                        file = DriveUploadFile(name: base + "." + fileExtension, mediaType: mediaType, bytes: source.bytes, original: source)
                    }
                    attempts.append(DriveUploadAttempt(file: file, parentId: parentId, toSkills: false))
                } catch {
                    guard model.driveLinkContext == context else { return }
                    notice = error is LocalAttachment.Failure ? String(localized: "Choose a file up to 200 MB.")
                        : String(localized: "Couldn't load that photo. Try choosing it again.")
                }
            }
            if model.driveLinkContext == context { upload(attempts) }
        }
    }

    private func upload(_ attempts: [DriveUploadAttempt]) {
        guard !attempts.isEmpty, let client = model.listeningClient(), let context = model.driveLinkContext else { return }
        let keep = model.uploadCache(scope: context.scope)
        let ids = Set(attempts.map(\.id))
        failedUploads.removeAll { ids.contains($0.id) }
        uploads += attempts.count
        Task {
            defer { uploads -= attempts.count }
            var skillsFolder: String?
            let check: ChatOutbox.Check = {
                try Task.checkCancellation()
                guard model.driveLinkContext == context else { throw CancellationError() }
            }
            for var attempt in attempts {
                do {
                    try check()
                    if attempt.toSkills, attempt.parentId == nil {
                        if skillsFolder == nil { skillsFolder = try await model.refreshDriveSkills().folder.id }
                        attempt.parentId = skillsFolder
                    }
                    if attempt.attachmentId == nil {
                        let attachment = try await attempt.upload.upload(attempt.file.bytes, using: client, check: check, keep: keep,
                                                                          purpose: "drive", source: attempt.file.original?.url)
                        attempt.attachmentId = attachment.id
                    }
                    try check()
                    guard let attachmentId = attempt.attachmentId else { throw InstantClientError.invalidResponse }
                    _ = try await client.createDriveFile(id: attempt.id, attachmentId: attachmentId, parentId: attempt.parentId)
                } catch is CancellationError {
                    return
                } catch {
                    if model.driveLinkContext == context { failedUploads.append(attempt) }
                }
            }
            if model.driveLinkContext == context { await refreshAfterChange(uploadedSkills: attempts.contains(where: \.toSkills)) }
        }
    }
}

private struct DriveUploadAttempt: Identifiable {
    let id = UUID().uuidString.lowercased()
    let file: DriveUploadFile
    let toSkills: Bool
    let upload: ChatUpload
    var parentId: String?
    var attachmentId: String?

    init(file: DriveUploadFile, parentId: String?, toSkills: Bool) {
        self.file = file
        self.parentId = parentId
        self.toSkills = toSkills
        upload = ChatUpload(id: UUID().uuidString.lowercased(), name: file.name, mediaType: file.mediaType,
                            previewID: UUID().uuidString.lowercased())
    }
}

struct DriveUploadFile: Sendable {
    let name: String
    let mediaType: String
    let bytes: Data
    var original: LocalAttachment? = nil
}

private struct DriveItemIcon: View {
    let item: DriveItem
    @Environment(AppModel.self) private var model
    @State private var thumbnail: UIImage?

    var body: some View {
        Group {
            if item.isFolder {
                ImpoIcon(item.isChatFiles ? "message-circle" : "folder", size: 20)
                    .foregroundStyle(InstantStyle.iconStrong)
                    .frame(width: 42, height: 42)
                    .background(InstantStyle.secondary, in: RoundedRectangle(cornerRadius: AppRadii.md, style: .continuous))
            } else if let thumbnail {
                Image(uiImage: thumbnail).resizable().scaledToFill()
                    .frame(width: 42, height: 42)
                    .clipShape(RoundedRectangle(cornerRadius: AppRadii.md, style: .continuous))
                    .overlay { if item.currentVersion?.deliveredFile.isVideo == true { VideoMark(durationMs: nil, compact: true) } }
            } else {
                FileTypeTile(name: item.name, mediaType: item.currentVersion?.mediaType ?? "")
            }
        }
        .accessibilityHidden(true)
        .task(id: item.currentVersion?.fileId) {
            thumbnail = nil
            guard !item.isFolder, let file = item.currentVersion?.deliveredFile else { return }
            let url: URL?
            if DriveRules.isPhoto(item) || (file.preview != nil && VideoSendRules.isVideo(mediaType: file.mediaType)) {
                url = try? await model.downloadThumbnail(file)
            } else if FileStillRules.canMake(file) { url = try? await model.fileStill(file) }
            else { url = nil }
            guard let url, let image = try? await DeliveredImageDecoder.load(url, maximumPixels: 160), !Task.isCancelled else { return }
            thumbnail = image
        }
    }
}

struct DriveMoveSheet: View {
    let item: DriveItem
    let changed: () async -> Void
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var path: [DriveFolderStep] = []
    @State private var drive = DriveModel()
    @State private var hasKeptPage = false
    @State private var moving = false
    @State private var notice: String?

    private var location: DriveLocation { DriveLocation(parentId: path.last?.id) }
    private var loaded: Bool { drive.location == location && (hasKeptPage || drive.answered) && !drive.failed }

    var body: some View {
        NavigationStack {
            List {
                if let notice { Text(notice).foregroundStyle(InstantStyle.destructive) }
                if drive.failed {
                    Text("Couldn't load these files.")
                    Button("Try again") { Task { await refresh() } }
                } else if loaded {
                    ForEach(drive.items.filter { $0.isFolder && $0.id != item.id }) { folder in
                        Button { path.append(DriveFolderStep(id: folder.id, name: folder.name, system: folder.system)) } label: {
                            ImpoLabel(DriveText.name(folder), icon: folder.isChatFiles ? "message-circle" : "folder")
                        }.accessibilityIdentifier("drive.move.folder")
                    }
                    if drive.nextCursor != nil && drive.items.allSatisfy(\.isFolder) {
                        if drive.loadingMore { ProgressView() }
                        else { Button("Load more") { Task { await loadMore() } }.disabled(!drive.answered) }
                    }
                } else {
                    ProgressView().frame(maxWidth: .infinity)
                }
            }
            .navigationTitle(path.last.map(DriveText.name) ?? DriveText.title(inGroup: model.isFamilyContext))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarLeading) {
                    if path.isEmpty {
                        Button("Cancel") { dismiss() }
                    } else {
                        Button { path.removeLast() } label: { ImpoIcon("chevron-left", size: 18) }.accessibilityLabel(String(localized: "Back"))
                    }
                }
                ToolbarItem(placement: .bottomBar) {
                    Button(String(localized: "Move here")) { Task { await move() } }
                        .disabled(!loaded || moving || path.last?.id == item.parentId)
                        .accessibilityIdentifier("drive.move.here")
                }
            }
            .task(id: location) {
                notice = nil
                let kept = model.keptDrive(location)
                drive.show(location, kept: kept)
                hasKeptPage = kept != nil
                await refresh()
            }
        }
        .disabled(moving)
        .interactiveDismissDisabled(moving)
        .tint(InstantStyle.forest)
    }

    private func refresh() async {
        guard let source = model.driveSource() else { return }
        await drive.refresh(fetch: source.fetch, keep: source.keep)
    }

    private func loadMore() async {
        guard let source = model.driveSource() else { return }
        await drive.loadMore(fetch: source.fetch)
    }

    private func move() async {
        guard loaded, !moving, let client = model.listeningClient(), let context = model.driveLinkContext else { return }
        moving = true
        notice = nil
        defer { moving = false }
        do {
            _ = try await client.moveDriveItem(item.id, to: location.parentId)
            guard model.driveLinkContext == context else { return }
            dismiss()
            await changed()
        } catch {
            guard !(error is CancellationError), model.driveLinkContext == context else { return }
            notice = DriveRules.failure(error, fallback: DriveText.saveFailed)
            if DriveRules.isUnavailable(error) { await refresh() }
        }
    }
}

struct DriveVersionsSheet: View {
    let item: DriveItem
    let changed: () -> Void
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var detail: DriveItemDetail?
    @State private var failed = false
    @State private var working = false
    @State private var notice: String?
    @State private var opener = DriveOpener()

    var body: some View {
        NavigationStack {
            List {
                if let message = notice ?? opener.error {
                    Text(message).font(AppFont.meta).foregroundStyle(InstantStyle.muted).accessibilityIdentifier("drive.versions.notice")
                }
                if let detail {
                    Section(DriveText.name(detail.item)) {
                        ForEach(detail.versions) { version in row(version, current: detail.item.currentVersion) }
                    }
                } else if failed {
                    Text("Couldn't load these files.")
                    Button("Try again") { Task { await load() } }
                } else {
                    ProgressView().frame(maxWidth: .infinity)
                }
            }
            .navigationTitle(String(localized: "Versions"))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarLeading) { Button("Done") { dismiss() } }
            }
        }
        .tint(InstantStyle.forest)
        .task { await load() }
        .syncs([SyncResource.drive]) { await load() }
        .driveOpener(opener)
        .accessibilityIdentifier("drive.versions")
    }

    private func row(_ version: DriveVersion, current: DriveVersion?) -> some View {
        VStack(alignment: .leading, spacing: AppSpace.s1) {
            HStack(spacing: AppSpace.s2) {
                Text("Version \(version.number)").font(AppFont.rowTitle)
                if version.id == current?.id {
                    Text("Current").font(AppFont.meta).foregroundStyle(InstantStyle.onForest)
                        .padding(.horizontal, AppSpace.s2).padding(.vertical, 2).background(InstantStyle.forest, in: Capsule())
                }
            }
            Text([DriveText.author(version, agent: model.groupAgentName), DriveText.when(version.createdAt), DeliveredFilesView.size(version.sizeBytes)]
                .compactMap { $0 }.joined(separator: " · "))
                .font(AppFont.meta).foregroundStyle(InstantStyle.muted)
            HStack(spacing: AppSpace.s4) {
                Button(String(localized: "Open")) { opener.open(version.deliveredFile, using: model) }
                    .buttonStyle(.borderless).accessibilityIdentifier("drive.version.open")
                if let undo = DriveRules.undo(version, current: current) {
                    Button(String(localized: "Undo this change")) { restore(undo) }
                        .buttonStyle(.borderless).disabled(working).accessibilityIdentifier("drive.version.undo")
                }
                if opener.opening == version.fileId { ProgressView().controlSize(.small) }
            }.font(AppFont.ui).padding(.top, AppSpace.s1)
        }
        .padding(.vertical, AppSpace.s1)
        .accessibilityIdentifier("drive.version")
    }

    private func load() async {
        guard let client = model.listeningClient(), let scope = model.listeningScope else { return }
        do {
            let loaded = try await client.driveItem(item.id)
            guard model.listeningScope == scope else { return }
            detail = loaded
            failed = false
        } catch {
            guard !(error is CancellationError), model.listeningScope == scope else { return }
            if (error as? InstantAPIError)?.statusCode == 404 { dismiss(); changed(); return }
            failed = detail == nil
        }
    }

    private func restore(_ undo: (baseVersionId: String, fromVersionId: String)) {
        guard let client = model.listeningClient(), let scope = model.listeningScope, !working else { return }
        working = true
        notice = nil
        Task {
            defer { working = false }
            do {
                _ = try await client.restoreDriveVersion(itemId: item.id, id: UUID().uuidString.lowercased(),
                                                         baseVersionId: undo.baseVersionId, fromVersionId: undo.fromVersionId)
            } catch is CancellationError {
                return
            } catch {
                guard model.listeningScope == scope else { return }
                notice = DriveRules.isConflict(error) ? DriveText.conflict : DriveRules.failure(error, fallback: DriveText.saveFailed)
            }
            guard model.listeningScope == scope else { return }
            await load()
            changed()
        }
    }
}
