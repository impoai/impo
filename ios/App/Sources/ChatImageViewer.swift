import SwiftUI
import Observation
import InstantClient

enum ChatImageSender: Hashable {
    case me
    case agent
    case member(String)
}

struct ChatImage: Identifiable, Hashable {
    let messageID: String
    let sequence: Int?
    let file: DeliveredFile
    let sender: ChatImageSender
    let createdAt: Date?

    var id: String { Self.id(messageID: messageID, fileID: file.fileId) }

    static func id(messageID: String, fileID: String) -> String { messageID + "/" + fileID }
}

enum ChatImageItem: Identifiable, Hashable {
    case image(ChatImage)
    case earlier
    case gap(before: Int, after: String)

    var id: String {
        switch self {
        case .image(let image): image.id
        case .earlier: "chat.images.earlier"
        case .gap(_, let after): "chat.images.gap." + after
        }
    }

    var image: ChatImage? {
        if case .image(let image) = self { image } else { nil }
    }
}

enum ChatImageList {
    static func items(_ messages: [ChatMessage], gaps: [MessageSyncGap], hasOlder: Bool, deleted: Set<String> = []) -> [ChatImageItem] {
        var newest = Int.min
        let ordered = messages.enumerated().map { index, message in
            if let sequence = message.sequence { newest = max(newest, sequence) }
            return (key: message.sequence ?? newest, index: index, message: message)
        }.sorted { ($0.key, $0.index) < ($1.key, $1.index) }
        var images: [(key: Int, image: ChatImage)] = []
        var seen = Set<String>()
        for entry in ordered where !deleted.contains(entry.message.id) {
            for file in entry.message.files where file.isPreviewImage || file.isVideo {
                let image = ChatImage(messageID: entry.message.id, sequence: entry.message.sequence, file: file,
                                      sender: sender(entry.message), createdAt: entry.message.createdAt)
                if seen.insert(image.id).inserted { images.append((entry.key, image)) }
            }
        }
        guard !images.isEmpty else { return [] }
        var gapAfter: [Int: Int] = [:]
        var startsEarlier = hasOlder
        for gap in gaps {
            if let older = images.lastIndex(where: { $0.key < gap.beforeSequence }) {
                gapAfter[older] = max(gapAfter[older] ?? .min, gap.beforeSequence)
            } else {
                startsEarlier = true
            }
        }
        var items: [ChatImageItem] = startsEarlier ? [.earlier] : []
        for (index, entry) in images.enumerated() {
            items.append(.image(entry.image))
            if let before = gapAfter[index] { items.append(.gap(before: before, after: entry.image.id)) }
        }
        return items
    }

    static func sender(_ message: ChatMessage) -> ChatImageSender {
        if message.role == "assistant" { return .agent }
        if let author = message.othersAuthor ?? message.author.flatMap({ $0.isGadget ? $0 : nil }) { return .member(author.name) }
        return .me
    }

    static func nearest(to id: String, in previous: [ChatImageItem], kept next: [ChatImageItem]) -> String? {
        let listed = Set(next.compactMap { $0.image?.id })
        if let index = previous.firstIndex(where: { $0.id == id }) {
            if let newer = previous[(index + 1)...].lazy.compactMap(\.image).first(where: { listed.contains($0.id) }) { return newer.id }
            if let older = previous[..<index].reversed().lazy.compactMap(\.image).first(where: { listed.contains($0.id) }) { return older.id }
        }
        return next.first { $0.image != nil }?.id
    }

    static func continuation(page: String, origin: String, previous: [ChatImageItem], next: [ChatImageItem]) -> String? {
        guard let loading = previous.firstIndex(where: { $0.id == page }), previous[loading].image == nil,
              let before = previous.firstIndex(where: { $0.id == origin }),
              let after = next.firstIndex(where: { $0.id == origin }) else { return nil }
        let neighbour = after + (loading < before ? -1 : 1)
        return next.indices.contains(neighbour) ? next[neighbour].id : origin
    }
}

@MainActor @Observable
final class ChatImageRoute {
    struct Opened: Identifiable, Equatable {
        let id: String
        let scope: String?
        let items: [ChatImageItem]
    }

    var opened: Opened?
    var shown: String?

    func open(messageID: String, fileID: String, scope: String?, items: [ChatImageItem]) {
        shown = nil
        opened = Opened(id: ChatImage.id(messageID: messageID, fileID: fileID), scope: scope, items: items)
    }
}

struct ChatImageViewer: View {
    let scope: String?
    let showInChat: (String) -> Void
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var items: [ChatImageItem]
    @State private var selection: String
    @State private var origin: String?
    @State private var urls: [String: URL] = [:]
    @State private var day = ChatDayContext()
    @State private var load = ChatImageLoad()
    @State private var files = DriveLinkRoute()
    @State private var notice: String?
    @State private var code: ImageCodeChoice?

    init(items: [ChatImageItem], start: String, scope: String?, showInChat: @escaping (String) -> Void) {
        _items = State(initialValue: items)
        _selection = State(initialValue: items.contains { $0.id == start } ? start : items.first { $0.image != nil }?.id ?? "")
        self.scope = scope
        self.showInChat = showInChat
    }

    var body: some View {
        let position = items.firstIndex { $0.id == selection } ?? 0
        let current = items.indices.contains(position) ? items[position].image : nil
        VStack(spacing: 0) {
            ZStack(alignment: .leading) {
                header(current)
                    .frame(maxWidth: .infinity).padding(.horizontal, 56)
                Button { dismiss() } label: { controlIcon("x") }
                    .buttonStyle(.plain)
                    .background(InstantStyle.paperElevated, in: Circle())
                    .accessibilityLabel("Close")
                    .accessibilityIdentifier("image.close")
            }
            .frame(minHeight: 52).padding(.horizontal, AppSpace.s3)

            TabView(selection: $selection) {
                ForEach(Array(items.enumerated()), id: \.element.id) { index, item in
                    Group {
                        if let image = item.image {
                            DeliveredMediaPage(image: .delivered(image.file), distance: abs(index - position)) { urls[image.id] = $0 }
                        } else {
                            ChatImageLoadingPage(phase: phase(item)) { retry(item) }
                        }
                    }.tag(item.id)
                }
            }
            .tabViewStyle(.page(indexDisplayMode: .never))
            .overlay(alignment: .bottom) {
                if let notice { ImageViewerNotice(text: notice).padding(.bottom, AppSpace.s3) }
            }
            actions(current, position: position)
        }
        .foregroundStyle(InstantStyle.ink)
        .background(Color.black.ignoresSafeArea())
        .preferredColorScheme(.dark)
        .imageCodeSheet($code)
        .modifier(DriveLinkPresenter(route: files))
        .background { ChatImageSourceWatch(changed: rebuild) }
        .onAppear(perform: loadIfNeeded)
        .onChange(of: selection) { old, new in
            if items.first(where: { $0.id == old })?.image != nil, items.first(where: { $0.id == new })?.image == nil { origin = old }
            loadIfNeeded()
        }
        .onChange(of: model.listeningScope) { _, now in if now != scope { dismiss() } }
        .onChange(of: model.isLoadingOlder || model.isLoadingHistory) { _, busy in
            guard !busy else { return }
            finish()
            loadIfNeeded()
        }
    }

    @ViewBuilder private func header(_ image: ChatImage?) -> some View {
        if let image {
            VStack(spacing: 1) {
                Text(sender(image.sender)).font(AppFont.rowTitle).foregroundStyle(InstantStyle.ink).lineLimit(1)
                if let time = image.createdAt.flatMap(day.timeLabel) {
                    Text(time).font(AppFont.meta).foregroundStyle(InstantStyle.muted).lineLimit(1)
                }
            }
            .accessibilityElement(children: .combine)
            .accessibilityIdentifier("image.header")
        }
    }

    private func sender(_ sender: ChatImageSender) -> String {
        switch sender {
        case .me: String(localized: "Me")
        case .agent: model.assistantName
        case .member(let name): name
        }
    }

    private func actions(_ image: ChatImage?, position: Int) -> some View {
        HStack(spacing: AppSpace.s2) {
            if items.count > 1 {
                HStack(spacing: 0) {
                    Button { move(to: position - 1) } label: { controlIcon("chevron.left") }
                        .disabled(position == 0).opacity(position == 0 ? 0.35 : 1)
                        .accessibilityLabel("Previous image")
                    Button { move(to: position + 1) } label: { controlIcon("chevron.right") }
                        .disabled(position >= items.count - 1).opacity(position >= items.count - 1 ? 0.35 : 1)
                        .accessibilityLabel("Next image")
                }
                .background(InstantStyle.paperElevated, in: Capsule())
            }
            Spacer(minLength: 0)
            if let image {
                HStack(spacing: 0) {
                    if image.file.isVideo {
                        VideoShareButton(file: image.file, notice: $notice) { controlIcon("share-2") }
                            .accessibilityLabel("Share")
                    } else if let url = urls[image.id] {
                        ShareLink(item: url) { controlIcon("share-2") }
                            .accessibilityLabel("Save or share image").accessibilityIdentifier("image.share")
                    } else {
                        Button {} label: { controlIcon("share-2") }
                            .disabled(true).opacity(0.35).accessibilityLabel("Save or share image")
                    }
                    SaveToPhotosButton(image: .delivered(image.file), url: urls[image.id], notice: $notice, icon: "download")
                    if let action = ImageCodeScanner.shared.action(for: image.file.fileId) {
                        Button {
                            ImageCodeOpen.inViewer(action, dismiss: dismiss, model: model) { code = $0 }
                        } label: { controlIcon("maximize") }
                            .accessibilityLabel(ImageCodeText.open).accessibilityIdentifier("image.openCode")
                    }
                    Menu {
                        Button {
                            showInChat(image.messageID)
                            dismiss()
                        } label: { ImpoLabel(String(localized: "Show in chat"), icon: "message-circle") }
                            .accessibilityIdentifier("image.showInChat")
                        if DriveRules.isChatUpload(image.file.fileId), let context = model.driveLinkContext {
                            Button {
                                files.showUploadInFiles(image.file.fileId, from: context, using: model)
                            } label: { ImpoLabel(DriveText.showInFiles, icon: "folder") }
                                .accessibilityIdentifier("image.showInFiles")
                        }
                    } label: {
                        controlIcon("ellipsis")
                    }
                    .accessibilityLabel("More").accessibilityIdentifier("image.more")
                }
                .background(InstantStyle.paperElevated, in: Capsule())
            }
        }
        .buttonStyle(.plain)
        .frame(minHeight: 60)
        .padding(.horizontal, AppSpace.s3)
    }

    private func controlIcon(_ icon: String) -> some View {
        ImpoIcon(icon, size: 20).accessibilityHidden(true)
            .foregroundStyle(InstantStyle.ink)
            .frame(width: 44, height: 44).contentShape(Rectangle())
    }

    private func move(to position: Int) {
        guard items.indices.contains(position) else { return }
        withAnimation { selection = items[position].id }
    }

    private var imageCount: Int { items.lazy.filter { $0.image != nil }.count }

    private func phase(_ item: ChatImageItem) -> ChatImageLoadingPage.Phase {
        load.failed == item.id ? .failed : load.paused == item.id ? .paused : .loading
    }

    private func rebuild() {
        let next = model.chatImageItems()
        guard next != items else { return }
        let previous = items
        items = next
        guard next.contains(where: { $0.image != nil }) else { dismiss(); return }
        if let origin, let continued = ChatImageList.continuation(page: selection, origin: origin, previous: previous, next: next) {
            selection = continued
        } else if !next.contains(where: { $0.id == selection }) {
            selection = ChatImageList.nearest(to: selection, in: previous, kept: next) ?? selection
        }
    }

    private func loadIfNeeded() {
        guard load.running == nil, !model.isLoadingOlder, !model.isLoadingHistory,
              let position = items.firstIndex(where: { $0.id == selection }),
              let page = [position, position - 1, position + 1].first(where: { items.indices.contains($0) && items[$0].image == nil }) else { return }
        let item = items[page]
        guard load.failed != item.id, load.paused != item.id else { return }
        load.running = ChatImageLoad.Running(page: item.id, mark: model.chatHistoryMark, images: imageCount)
        switch item {
        case .earlier: model.loadOlderMessages(retry: true)
        case .gap(let before, _): model.loadHistoryGap(before: before)
        case .image: break
        }
        load.running?.waited = model.isLoadingOlder || model.isLoadingHistory
        if load.running?.waited == false { finish() }
    }

    private func finish() {
        guard let running = load.running else { return }
        load.running = nil
        let progressed = model.chatHistoryMark != running.mark
        rebuild()
        if !progressed {
            load.failed = running.page
        } else if imageCount > running.images {
            load.quietLoads = 0
        } else if running.waited {
            load.quietLoads += 1
            if load.quietLoads >= ChatImageLoad.quietLimit { load.paused = running.page; load.quietLoads = 0 }
        }
        Task { @MainActor in loadIfNeeded() }
    }

    private func retry(_ item: ChatImageItem) {
        load.failed = nil
        load.paused = nil
        load.quietLoads = 0
        loadIfNeeded()
    }
}

struct ChatHistoryMark: Equatable {
    let count: Int
    let oldest: Int?
    let gaps: [MessageSyncGap]
    let hasOlder: Bool
}

struct ChatImageLoad {
    static let quietLimit = 3

    struct Running {
        let page: String
        let mark: ChatHistoryMark
        let images: Int
        var waited = false
    }

    var running: Running?
    var failed: String?
    var paused: String?
    var quietLoads = 0
}

private struct ChatImageSourceWatch: View {
    @Environment(AppModel.self) private var model
    let changed: () -> Void

    private struct Mark: Equatable {
        let images: [String]
        let history: ChatHistoryMark
        let revision: Int
    }

    var body: some View {
        let mark = Mark(images: model.messages.compactMap { $0.files.isEmpty ? nil : "\($0.id)/\($0.files.count)" },
                        history: model.chatHistoryMark, revision: model.mainChatSync.revision)
        Color.clear.frame(width: 0, height: 0).accessibilityHidden(true)
            .onChange(of: mark) { _, _ in changed() }
    }
}

private struct ChatImageLoadingPage: View {
    enum Phase { case loading, failed, paused }

    let phase: Phase
    let retry: () -> Void

    var body: some View {
        VStack(spacing: AppSpace.s3) {
            switch phase {
            case .loading:
                ProgressView()
                Text("Loading more photos…").font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
            case .failed:
                ImpoIcon("photo", size: 32).foregroundStyle(InstantStyle.muted)
                Text("Couldn't load more photos.").font(AppFont.body)
                Button("Try again", action: retry).buttonStyle(.bordered)
            case .paused:
                Button("Load more photos", action: retry).buttonStyle(.bordered)
            }
        }
        .padding()
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .accessibilityIdentifier("image.loadingPage")
    }
}
