import SwiftUI
import PDFKit
import QuickLook
import WebKit
import Observation
import InstantClient

@MainActor @Observable final class DriveOpener {
    struct Gallery: Identifiable {
        let id = UUID()
        let images: [ViewedImage]
        let selected: ViewedImage
    }

    struct Document: Identifiable {
        let id = UUID()
        let url: URL?
        let file: DeliveredFile
        let kind: DriveDocumentKind
        var item: DriveItem? = nil
    }

    struct Download: Identifiable {
        let url: URL
        var id: URL { url }
    }

    var gallery: Gallery?
    var document: Document?
    var quickLook: URL?
    var exportedFile: Download?
    private(set) var opening: String?
    private(set) var error: String?
    @ObservationIgnored private var task: Task<Void, Never>?

    func open(_ file: DeliveredFile, of item: DriveItem? = nil, photos: [DeliveredFile] = [], unavailableMessage: String? = nil,
              using model: AppModel) {
        let kind = DriveDocumentKind.of(file)
        let current = item?.currentVersion?.fileId == file.fileId ? item : nil
        error = nil
        if kind == .image || file.isVideo {
            let images = photos.contains { $0.fileId == file.fileId } ? photos : [file]
            gallery = Gallery(images: images.map(ViewedImage.delivered), selected: .delivered(file))
            return
        }
        load(file, unavailableMessage: unavailableMessage, using: model) { opener, url in
            if kind == .other {
                let named = FileQuickLook.readable(url, mediaType: file.mediaType)
                if FileQuickLook.canPreview(named) { opener.quickLook = named } else { opener.exportedFile = Download(url: url) }
            }
            else { opener.document = Document(url: url, file: file, kind: kind, item: current) }
        } otherwise: { opener in
            let own = current.flatMap { model.driveWriting.writing($0.id, in: model.driveWritingSpace) }
            guard kind == .markdown || kind == .text, own?.draft != nil || own?.text(shown: nil) != nil else { return false }
            opener.document = Document(url: nil, file: file, kind: kind, item: current)
            return true
        }
    }

    func download(_ file: DeliveredFile, using model: AppModel) {
        error = nil
        let unavailableMessage = DriveRules.isChatUpload(file.fileId) ? DriveText.unavailableLink : nil
        load(file, unavailableMessage: unavailableMessage, using: model) { $0.exportedFile = Download(url: $1) }
    }

    private func load(_ file: DeliveredFile, unavailableMessage: String? = nil, using model: AppModel,
                      present: @escaping (DriveOpener, URL) -> Void, otherwise: ((DriveOpener) -> Bool)? = nil) {
        guard opening == nil else { return }
        let context = model.driveLinkContext
        opening = file.fileId
        task = Task { [weak self] in
            do {
                guard model.driveLinkContext == context else { throw CancellationError() }
                let url = try await model.downloadFile(file)
                try Task.checkCancellation()
                guard let self else { return }
                present(self, url)
            } catch is CancellationError {
            } catch {
                guard !Task.isCancelled, let self else { return }
                if model.driveLinkContext != context || otherwise?(self) != true {
                    self.error = DriveRules.isUnavailable(error) ? unavailableMessage ?? Self.openFailed(file) : Self.openFailed(file)
                }
            }
            if !Task.isCancelled { self?.opening = nil }
        }
    }

    private static func openFailed(_ file: DeliveredFile) -> String {
        String(localized: "Couldn't open \(file.name). Check your connection and try again.")
    }

    func cancel() {
        task?.cancel()
        task = nil
        opening = nil
    }

    func dismiss() {
        cancel()
        gallery = nil
        document = nil
        quickLook = nil
        exportedFile = nil
        error = nil
    }
}

@MainActor @Observable final class DriveLinkRoute {
    struct Choice {
        let files: [DriveReplyFile]
        let context: DriveLinkContext
    }

    let opener = DriveOpener()
    var folder: DriveFolderDestination?
    var choice: Choice?
    private(set) var lookingUp = false
    private(set) var notice: String?
    private(set) var retry: (() -> Void)?
    @ObservationIgnored private var lookup: Task<Void, Never>?
    @ObservationIgnored private var recent: (id: String, detail: DriveItemDetail?)?
    @ObservationIgnored private var context: DriveLinkContext?

    func showUploadInFiles(_ fileID: String, from context: DriveLinkContext, using model: AppModel) {
        guard DriveRules.isChatUpload(fileID), model.driveLinkContext == context, let client = model.listeningClient() else { return }
        reset()
        self.context = context
        let kept = model.keptDriveUploadDestination(fileID)
        folder = kept
        lookingUp = kept == nil
        lookup = Task { [weak self] in
            do {
                let page = try await client.driveItems(DriveListQuery(fileId: fileID, limit: 1))
                guard !Task.isCancelled, model.driveLinkContext == context, let self else { return }
                guard let item = page.items.first else {
                    unavailable()
                    return
                }
                let detail = try await client.driveItem(item.id)
                guard !Task.isCancelled, model.driveLinkContext == context else { return }
                lookingUp = false
                let destination = DriveFolderDestination(path: detail.path, highlighted: detail.item)
                if folder != destination {
                    folder = destination
                }
            } catch {
                guard let self, !Task.isCancelled, model.driveLinkContext == context else { return }
                lookingUp = false
                if DriveRules.isUnavailable(error) { unavailable() }
                else if kept == nil {
                    notice = String(localized: "Couldn't load these files.")
                    retry = { [weak self] in self?.showUploadInFiles(fileID, from: context, using: model) }
                }
            }
        }
    }

    func showInFiles(_ files: [DriveReplyFile], from context: DriveLinkContext, using model: AppModel) {
        guard model.driveLinkContext == context else { return }
        var seen: Set<String> = []
        let items = files.filter { seen.insert($0.target.itemID).inserted }
        if items.count == 1, let item = items.first {
            open(item.target, showInFiles: true, from: context, using: model)
        } else if !items.isEmpty {
            choice = Choice(files: items, context: context)
        }
    }

    func open(_ link: DriveLink, showInFiles: Bool = false, from context: DriveLinkContext, using model: AppModel) {
        guard model.driveLinkContext == context, let client = model.listeningClient() else { return }
        if self.context != context { reset(); self.context = context }
        lookup?.cancel()
        folder = nil
        opener.dismiss()
        notice = nil
        retry = nil
        choice = nil

        let cached: DriveLinkDestination?
        let known: DriveItem?
        if let recent, recent.id == link.itemID {
            cached = recent.detail.flatMap { link.destination(item: $0.item, path: $0.path, versions: $0.versions, showInFiles: showInFiles) }
            known = recent.detail?.item
        } else {
            cached = model.keptDriveDestination(link, showInFiles: showInFiles)
            known = model.keptDriveItem(link.itemID)
        }
        lookingUp = cached == nil
        if let cached { present(cached, item: known, using: model) }

        lookup = Task { [weak self] in
            do {
                let detail = try await client.driveItem(link.itemID)
                guard let self, !Task.isCancelled, model.driveLinkContext == context else { return }
                lookingUp = false
                recent = (link.itemID, detail)
                guard let destination = link.destination(item: detail.item, path: detail.path, versions: detail.versions,
                                                         showInFiles: showInFiles) else { unavailable(); return }
                if cached == nil {
                    present(destination, item: detail.item, using: model)
                } else if cached != destination, opener.opening != nil, case .document = destination {
                    opener.cancel()
                    present(destination, item: detail.item, using: model)
                }
            } catch {
                guard let self, !Task.isCancelled, model.driveLinkContext == context else { return }
                lookingUp = false
                if DriveRules.isUnavailable(error) {
                    recent = (link.itemID, nil)
                    unavailable()
                } else if cached == nil, !(error is CancellationError) {
                    notice = String(localized: "Couldn't load these files.")
                    retry = { [weak self] in self?.open(link, showInFiles: showInFiles, from: context, using: model) }
                }
            }
        }
    }

    func reset() {
        lookup?.cancel()
        lookup = nil
        recent = nil
        context = nil
        lookingUp = false
        notice = nil
        retry = nil
        choice = nil
        folder = nil
        opener.dismiss()
    }

    private func unavailable() {
        lookingUp = false
        folder = nil
        opener.dismiss()
        retry = nil
        notice = DriveText.unavailableLink
    }

    private func present(_ destination: DriveLinkDestination, item: DriveItem?, using model: AppModel) {
        switch destination {
        case .document(let file): opener.open(file, of: item, unavailableMessage: DriveText.unavailableLink, using: model)
        case .folder(let folder): self.folder = folder
        }
    }
}

struct DriveLinkPresenter: ViewModifier {
    @Environment(AppModel.self) private var model: AppModel?
    @Environment(\.primaryPageActive) private var pageActive
    @Bindable var route: DriveLinkRoute

    func body(content: Content) -> some View {
        content
            .overlay(alignment: .bottom) {
                if let notice = route.notice ?? route.opener.error {
                    HStack(spacing: AppSpace.s2) {
                        Text(notice).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                            .frame(maxWidth: .infinity, alignment: .leading)
                        if route.notice != nil, let retry = route.retry {
                            Button(String(localized: "Try again"), action: retry)
                                .font(AppFont.meta.weight(.semibold)).foregroundStyle(InstantStyle.ink)
                                .frame(minHeight: 44)
                                .accessibilityIdentifier("reply.files.retry")
                        }
                    }
                        .padding(.horizontal, AppLayout.pageInset).padding(.vertical, AppSpace.s2)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .background(InstantStyle.paper)
                        .accessibilityIdentifier("reply.files.notice")
                } else if route.lookingUp || route.opener.opening != nil {
                    ProgressView().controlSize(.small).padding(AppSpace.s2)
                        .accessibilityIdentifier("reply.files.loading")
                }
            }
            .driveOpener(route.opener)
            .fullScreenCover(item: $route.folder) { destination in
                DriveView(onBack: { route.folder = nil }, start: destination).readableColumn()
                    .id(destination.path)
            }
            .confirmationDialog(DriveText.showInFiles, isPresented: Binding(get: { route.choice != nil }, set: { if !$0 { route.choice = nil } }),
                                titleVisibility: .visible, presenting: route.choice) { choice in
                ForEach(choice.files) { item in
                    Button(item.label) { if let model { route.open(item.target, showInFiles: true, from: choice.context, using: model) } }
                }
                Button("Cancel", role: .cancel) { route.choice = nil }
            }
            .onChange(of: model?.driveLinkContext) { _, _ in route.reset() }
            .onChange(of: model?.driveChatDraft?.id) { _, draft in if draft != nil { route.reset() } }
            .onChange(of: pageActive) { _, active in
                if !active, route.lookingUp || route.opener.opening != nil || route.choice != nil { route.reset() }
            }
    }
}

private struct DriveOpening: ViewModifier {
    @Bindable var opener: DriveOpener

    func body(content: Content) -> some View {
        content
            .fullScreenCover(item: $opener.gallery) { DeliveredImageViewer(images: $0.images, selected: $0.selected) }
            .sheet(item: $opener.document) { DriveDocumentView(document: $0) }
            .sheet(item: $opener.exportedFile) { InviteActivityView(items: [$0.url]) }
            .quickLookPreview($opener.quickLook)
            .onDisappear { opener.cancel() }
    }
}

extension View {
    func driveOpener(_ opener: DriveOpener) -> some View { modifier(DriveOpening(opener: opener)) }
}

struct DriveDocumentView: View {
    static let shownCharacters = 200_000
    let document: DriveOpener.Document
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var text: String?
    @State private var shortened = false
    @State private var failed = false
    @State private var exact = false
    @State private var shown: DriveVersion?
    @State private var item: DriveItem?
    @State private var versions: [DriveVersion] = []
    @State private var gone = false
    @State private var editing: DriveEditing?
    @State private var showsVersions = false
    @State private var asksDiscard = false

    private var writes: Bool { document.item != nil && (document.kind == .markdown || document.kind == .text) }
    private var space: DriveWritingStore.Space? { model.driveWritingSpace }

    private var writing: DriveWriting? {
        guard writes, editing == nil, let id = document.item?.id else { return nil }
        return model.driveWriting.writing(id, in: space)
    }

    var body: some View {
        let writing = self.writing
        let own = writing?.text(shown: moved(writing) ? nil : shown?.number)
        NavigationStack {
            content(own ?? text, exists: own != nil)
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .background(InstantStyle.paper)
                .safeAreaInset(edge: .top, spacing: 0) { statusLine(writing) }
                .navigationTitle((item ?? document.item)?.name ?? document.file.name)
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .topBarLeading) { Button("Done") { dismiss() }.accessibilityIdentifier("drive.document.close") }
                    ToolbarItemGroup(placement: .topBarTrailing) {
                        if canEdit(writing) {
                            Button(String(localized: "Edit")) { edit() }.accessibilityIdentifier("drive.document.edit")
                        }
                        if asks && !moved(writing) {
                            Menu { menu } label: { ImpoIcon("ellipsis", size: 18) }
                                .accessibilityLabel(String(localized: "More"))
                                .accessibilityIdentifier("drive.document.menu")
                        } else if let url = document.url {
                            ShareLink(item: url) { ImpoIcon("share", size: 18) }.accessibilityLabel(String(localized: "Share"))
                        }
                    }
                }
        }
        .tint(InstantStyle.forest)
        .task { if document.kind != .pdf { await start() } }
        .syncs([SyncResource.drive]) { await refresh() }
        .fullScreenCover(item: $editing) { editing in
            DriveEditorView(editing: editing, toChat: gone ? nil : { quote, toAgent in toChat(quote: quote, toAgent: toAgent) })
        }
        .sheet(isPresented: $showsVersions) {
            if let item = item ?? document.item { DriveVersionsSheet(item: item) { Task { await refresh() } } }
        }
        .confirmationDialog(String(localized: "Discard your text?"), isPresented: $asksDiscard, titleVisibility: .visible) {
            Button(String(localized: "Discard"), role: .destructive) { discard() }
        } message: {
            Text("It is only on this device.")
        }
        .onDisappear { settle() }
        .accessibilityIdentifier("drive.document")
    }

    private var asks: Bool { document.item != nil && !gone }

    private func moved(_ writing: DriveWriting?) -> Bool { writing.map { $0.itemId != document.item?.id } ?? false }

    @ViewBuilder private var menu: some View {
        Button { toChat(quote: nil, toAgent: true) } label: { ImpoLabel(String(localized: "Ask \(model.groupAgentName)"), icon: "sparkles") }
            .accessibilityIdentifier("drive.document.ask")
        if model.isFamilyContext && model.groupWorkAccess.allowsWork {
            Button { toChat(quote: nil, toAgent: false) } label: { ImpoLabel(String(localized: "Comment in chat"), icon: "message-circle") }
                .accessibilityIdentifier("drive.document.comment")
        }
        Button { showsVersions = true } label: { ImpoLabel(String(localized: "Versions"), icon: "history") }
        if let url = document.url {
            ShareLink(item: url) { ImpoLabel(String(localized: "Share"), icon: "share") }
        }
    }

    @ViewBuilder private func statusLine(_ writing: DriveWriting?) -> some View {
        let id = document.item?.id ?? ""
        let agent = model.groupAgentName
        let status = DriveText.status(writing, sending: writing != nil && model.driveWriting.isSending(id, in: space)) { onto in
            DriveText.other(versions.first { $0.id == onto }, agent: agent)
        } ?? (gone ? DriveStatus(text: DriveText.unavailableLink) : nil)
        if let status {
            HStack(alignment: .firstTextBaseline, spacing: AppSpace.s3) {
                if status.busy { ProgressView().controlSize(.small) }
                Text(status.text).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                    .frame(maxWidth: .infinity, alignment: .leading)
                if let action = status.action {
                    Button(title(action)) { run(action) }.font(AppFont.meta.weight(.semibold))
                        .accessibilityIdentifier("drive.document.status.action")
                }
                if status.discards {
                    Button(String(localized: "Discard")) { asksDiscard = true }.font(AppFont.meta)
                        .foregroundStyle(InstantStyle.muted).accessibilityIdentifier("drive.document.status.discard")
                }
            }
            .padding(.horizontal, AppLayout.pageInset).padding(.vertical, AppSpace.s2)
            .background(InstantStyle.hover)
            .accessibilityElement(children: .contain)
            .accessibilityIdentifier("drive.document.status")
        }
    }

    private func title(_ action: DriveStatus.Action) -> String {
        switch action {
        case .useMyText: String(localized: "Use my text")
        case .retry: String(localized: "Try again")
        case .continueEditing: String(localized: "Continue")
        }
    }

    private func run(_ action: DriveStatus.Action) {
        guard let id = document.item?.id, let space else { return }
        switch action {
        case .useMyText: model.driveWriting.useMyText(id, in: space)
        case .retry: model.driveWriting.retry(id, in: space)
        case .continueEditing: edit(); return
        }
        model.resumeDriveWriting()
    }

    private func discard() {
        guard let id = document.item?.id, let space, let writing = self.writing else { return }
        if writing.refusal != nil { model.driveWriting.discard(id, in: space) } else { model.driveWriting.closeEditor(id, in: space) }
    }

    private func canEdit(_ writing: DriveWriting?) -> Bool {
        guard writes, !gone, !moved(writing), space != nil else { return false }
        if let writing, writing.draft != nil || writing.text(shown: shown?.number) != nil { return true }
        return text != nil && shown != nil && exact
    }

    private func edit() {
        let own = self.writing
        guard let item = item ?? document.item, let space, canEdit(own),
              let start = own?.draft ?? own?.text(shown: shown?.number) ?? text else { return }
        editing = DriveEditing(space: space, seed: own ?? DriveWriting(itemId: item.id, name: item.name, parentId: item.parentId, base: nil),
                               text: start, shown: shown, continued: own?.draft != nil)
    }

    @discardableResult private func toChat(quote: String?, toAgent: Bool) -> Bool {
        guard let item = item ?? document.item, let space else { return false }
        let own = model.driveWriting.writing(item.id, in: space)
        guard !moved(own) else { return false }
        let version: String? = if own?.hasUnsaved == true {
            nil
        } else if let saved = own?.saved, (shown?.number ?? 0) <= saved.number {
            saved.versionId
        } else {
            (shown ?? item.currentVersion)?.id
        }
        dismiss()
        model.driveChatDraft = DriveChatDraft(quote: quote, file: DriveFileReference(itemId: item.id, versionId: version, name: item.name),
                                              toAgent: toAgent)
        return true
    }

    private func settle() {
        guard let id = document.item?.id, let space, let own = model.driveWriting.writing(id, in: space), !own.hasUnsaved,
              own.saved.map({ (item?.currentVersion?.number ?? 0) >= $0.number }) ?? true else { return }
        model.driveWriting.acknowledge(id, in: space)
    }

    @ViewBuilder private func content(_ text: String?, exists own: Bool) -> some View {
        if document.kind == .pdf, let url = document.url {
            DrivePDFView(url: url)
        } else if failed && !own {
            Text("Couldn't open this file.").font(AppFont.body).foregroundStyle(InstantStyle.muted)
        } else if let text {
            switch document.kind {
            case .html:
                DriveHTMLView(html: text)
            case .markdown:
                ScrollView {
                    VStack(alignment: .leading, spacing: AppSpace.s3) {
                        AssistantMarkdown(text: text)
                        if !own { note }
                    }.padding(AppLayout.pageInset)
                }
            default:
                ScrollView {
                    VStack(alignment: .leading, spacing: AppSpace.s3) {
                        Text(verbatim: text).font(AppFont.body).textSelection(.enabled)
                            .frame(maxWidth: .infinity, alignment: .leading)
                        if !own { note }
                    }.padding(AppLayout.pageInset)
                }
            }
        } else {
            ProgressView()
        }
    }

    @ViewBuilder private var note: some View {
        if shortened {
            Text("Showing the beginning. Share the file to read all of it.").font(AppFont.meta).foregroundStyle(InstantStyle.muted)
        }
    }

    private func start() async {
        model.resumeDriveWriting()
        item = document.item
        if let url = document.url { await read(url, version: document.item?.currentVersion) } else { failed = true }
        await refresh()
    }

    private func refresh() async {
        guard writes, let id = document.item?.id, let client = model.listeningClient(), let scope = model.listeningScope else { return }
        do {
            let detail = try await client.driveItem(id)
            guard model.listeningScope == scope else { return }
            item = detail.item
            versions = detail.versions
            gone = false
            guard let latest = detail.item.currentVersion, latest.id != shown?.id else { return }
            if let own = model.driveWriting.writing(id, in: space) {
                if own.unsaved != nil { return }
                if let saved = own.saved, saved.versionId == latest.id {
                    text = saved.text
                    shortened = false
                    failed = false
                    exact = DriveWriting.hash(saved.text) == latest.sha256
                    shown = latest
                    return
                }
            }
            let url = try await model.downloadFile(latest.deliveredFile)
            guard model.listeningScope == scope, !Task.isCancelled else { return }
            await read(url, version: latest)
        } catch {
            guard model.listeningScope == scope, !(error is CancellationError) else { return }
            if DriveRules.isUnavailable(error) { gone = true }
        }
    }

    private func read(_ url: URL, version: DriveVersion?) async {
        let whole = document.kind == .html, limit = Self.shownCharacters
        let loaded = await Task.detached(priority: .userInitiated) { () -> (text: String, shortened: Bool, hash: String?)? in
            guard let handle = try? FileHandle(forReadingFrom: url) else { return nil }
            defer { try? handle.close() }
            let count = whole ? 10 * 1024 * 1024 : max(DriveWriting.maximumTextBytes + 1, 4 * (limit + 1))
            guard let data = try? handle.read(upToCount: count) else { return nil }
            let decoded = String(data: data, encoding: .utf8) ?? String(decoding: data, as: UTF8.self)
            guard !whole, decoded.utf16.count > limit else {
                return (decoded, false, data.count <= DriveWriting.maximumTextBytes ? DriveWriting.hash(decoded) : nil)
            }
            var prefix = decoded.utf16.prefix(limit)
            if let last = prefix.last, (0xD800...0xDBFF).contains(last) { prefix = prefix.dropLast() }
            return (String(decoding: prefix, as: UTF16.self), true, nil)
        }.value
        guard let loaded else { failed = text == nil; return }
        text = loaded.text
        shortened = loaded.shortened
        failed = false
        exact = version != nil && loaded.hash == version?.sha256
        shown = version
    }
}

private struct DrivePDFView: UIViewRepresentable {
    let url: URL

    func makeUIView(context: Context) -> PDFView {
        let view = PDFView()
        view.autoScales = true
        view.displayMode = .singlePageContinuous
        view.backgroundColor = .clear
        view.document = PDFDocument(url: url)
        return view
    }

    func updateUIView(_ view: PDFView, context: Context) {}
}

private struct DriveHTMLView: UIViewRepresentable {
    let html: String

    func makeCoordinator() -> Coordinator { Coordinator() }

    func makeUIView(context: Context) -> WKWebView {
        let configuration = WKWebViewConfiguration()
        configuration.websiteDataStore = .nonPersistent()
        configuration.defaultWebpagePreferences.allowsContentJavaScript = false
        let web = WKWebView(frame: .zero, configuration: configuration)
        web.navigationDelegate = context.coordinator
        web.isOpaque = false
        web.backgroundColor = .clear
        web.loadHTMLString(ImpoHTMLComponent.sandbox(html), baseURL: nil)
        return web
    }

    func updateUIView(_ web: WKWebView, context: Context) {}

    static func dismantleUIView(_ web: WKWebView, coordinator: Coordinator) {
        web.navigationDelegate = nil
        web.stopLoading()
    }

    final class Coordinator: NSObject, WKNavigationDelegate {
        func webView(_ webView: WKWebView, decidePolicyFor navigationAction: WKNavigationAction,
                     decisionHandler: @escaping @MainActor (WKNavigationActionPolicy) -> Void) {
            let url = navigationAction.request.url?.absoluteString ?? ""
            decisionHandler(url == "about:blank" || url == "about:srcdoc" ? .allow : .cancel)
        }
    }
}
