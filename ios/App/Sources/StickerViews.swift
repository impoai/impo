import SwiftUI
import Lottie
import InstantClient

struct StickerContext {
    let client: InstantClient?
    let owner: String?
    let account: String?
}

@MainActor @Observable
final class StickerStore {
    static let shared = StickerStore()

    private(set) var catalog: StickerCatalog?
    private(set) var index: [String: StickerCatalog.Sticker] = [:]
    private(set) var catalogFailed = false
    private(set) var saved: [StickerCatalog.Sticker] = []
    private(set) var savedLimit = 300
    @ObservationIgnored private var savedKey: String?
    @ObservationIgnored private var savedEmoji: [String: String] = [:]
    @ObservationIgnored private var missing: [String: Date] = [:]
    @ObservationIgnored private var context: (@MainActor () -> StickerContext)?
    @ObservationIgnored private var catalogLoad: Task<Void, Never>?
    @ObservationIgnored private var refreshedAt: Date?
    @ObservationIgnored private var forcedAt: Date?
    @ObservationIgnored private var loads: [String: Task<LottieAnimation?, Never>] = [:]
    @ObservationIgnored private let animations: NSCache<NSString, LottieAnimation> = {
        let cache = NSCache<NSString, LottieAnimation>()
        cache.countLimit = 120
        return cache
    }()
    @ObservationIgnored private let defaults = UserDefaults.standard

    nonisolated static var folder: URL {
        FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0].appendingPathComponent("Stickers", isDirectory: true)
    }
    nonisolated private static var catalogFile: URL { folder.appendingPathComponent("catalog.json") }

    func loadCatalog(force: Bool = false) async {
        if let catalogLoad { return await catalogLoad.value }
        if catalog != nil {
            if force {
                if let forcedAt, Date().timeIntervalSince(forcedAt) < 600 { return }
                forcedAt = Date()
            } else if let refreshedAt, Date().timeIntervalSince(refreshedAt) < 600 { return }
        }
        let task = Task { await fillCatalog(force: force) }
        catalogLoad = task
        await task.value
        catalogLoad = nil
    }

    private func fillCatalog(force: Bool) async {
        if catalog == nil, let kept = await Task.detached(priority: .utility, operation: { Self.keptCatalog() }).value {
            use(kept.catalog)
            if !force, Date().timeIntervalSince(kept.saved) < 600 { refreshedAt = kept.saved; return }
        }
        do {
            let (data, response) = try await URLSession.shared.impoData(from: StickerCatalog.address, template: "/stickers/catalog")
            guard (response as? HTTPURLResponse)?.statusCode == 200 else { throw URLError(.badServerResponse) }
            let fresh = try JSONDecoder().decode(StickerCatalog.self, from: data)
            use(fresh)
            refreshedAt = Date()
            Task.detached(priority: .utility) { Self.keep(data) }
        } catch {
            if catalog == nil { catalogFailed = true }
        }
    }

    private func use(_ fresh: StickerCatalog) {
        catalog = fresh
        index = fresh.index()
        catalogFailed = false
    }

    nonisolated private static func keptCatalog() -> (catalog: StickerCatalog, saved: Date)? {
        guard let data = try? Data(contentsOf: catalogFile),
              let catalog = try? JSONDecoder().decode(StickerCatalog.self, from: data) else { return nil }
        let saved = (try? catalogFile.resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate) ?? .distantPast
        return (catalog, saved)
    }

    nonisolated private static func keep(_ data: Data) {
        try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        try? data.write(to: catalogFile, options: .atomic)
    }

    func connect(_ context: @escaping @MainActor () -> StickerContext) { self.context = context }

    private func savedDefaultsKey(_ account: String) -> String { "instant.stickers.saved." + account }

    private func showKeptSaved() {
        let account = context?().account ?? "local"
        guard savedKey != account else { return }
        savedKey = account
        let kept = defaults.data(forKey: savedDefaultsKey(account)).flatMap { try? JSONDecoder().decode(SavedStickerList.self, from: $0) }
        useSaved(kept ?? SavedStickerList(stickers: [], limit: savedLimit))
    }

    private func useSaved(_ list: SavedStickerList) {
        savedLimit = list.limit
        saved = list.stickers.map { item in
            index[item.id] ?? StickerCatalog.Sticker(id: item.id, emoji: item.emoji, name: item.title, format: "tgs", file: item.id, sha256: item.sha256 ?? "", bytes: item.bytes ?? 0)
        }
        for item in list.stickers { savedEmoji[item.id] = item.emoji }
    }

    func loadSaved() async {
        guard let current = context?(), let client = current.client else { saved = []; savedKey = nil; return }
        showKeptSaved()
        let account = current.account ?? "local"
        guard let list = try? await client.savedStickers(), savedKey == account else { return }
        useSaved(list)
        if let data = try? JSONEncoder().encode(list) { defaults.set(data, forKey: savedDefaultsKey(account)) }
    }

    func isSaved(_ id: String) -> Bool { saved.contains { $0.id == id } }

    func add(_ id: String) async {
        guard let client = context?().client else { return }
        do {
            try await client.saveSticker(id)
            Haptics.action()
            StickerPresenter.notice(String(localized: "Added to My stickers"))
            await loadSaved()
        } catch let error as InstantAPIError where error.code == "sticker_list_full" {
            StickerPresenter.full(limit: savedLimit)
        } catch {
            StickerPresenter.notice(String(localized: "Couldn't add the sticker. Try again."))
        }
    }

    func remove(_ ids: [String]) async -> Bool {
        guard let client = context?().client else { return false }
        let removed = await withTaskGroup(of: String?.self) { group in
            for id in ids { group.addTask { (try? await client.removeSavedSticker(id)) != nil ? id : nil } }
            var done: Set<String> = []
            for await id in group { if let id { done.insert(id) } }
            return done
        }
        saved.removeAll { removed.contains($0.id) }
        if removed.count < ids.count { StickerPresenter.notice(String(localized: "Couldn't remove the stickers. Try again.")) }
        await loadSaved()
        return !removed.isEmpty
    }

    func sticker(_ id: String) -> StickerCatalog.Sticker? { index[id] ?? saved.first { $0.id == id } }

    func emoji(_ id: String) -> String? { sticker(id)?.emoji ?? savedEmoji[id] }

    var lookup: [String: StickerCatalog.Sticker] { index.merging(saved.map { ($0.id, $0) }) { first, _ in first } }

    private func cacheKey(_ id: String) -> String {
        StickerRules.isMade(id) ? (context?().account ?? "local") + "|" + id : id
    }

    func cachedAnimation(_ id: String) -> LottieAnimation? {
        showKeptSaved()
        return animations.object(forKey: cacheKey(id) as NSString)
    }

    func animation(_ id: String) async -> LottieAnimation? {
        if let kept = cachedAnimation(id) { return kept }
        if StickerRules.isMade(id) { return await madeAnimation(id) }
        if let load = loads[id] { return await load.value }
        if index[id] == nil { await loadCatalog() }
        if index[id] == nil { await loadCatalog(force: true) }
        guard let sticker = index[id], sticker.format == "tgs", let catalog, let url = catalog.url(sticker) else { return nil }
        if let load = loads[id] { return await load.value }
        let load = Task.detached(priority: .userInitiated) { await Self.file(sticker, url: url) }
        loads[id] = load
        let animation = await load.value
        loads[id] = nil
        if let animation { animations.setObject(animation, forKey: id as NSString) }
        return animation
    }

    private func madeAnimation(_ id: String) async -> LottieAnimation? {
        guard let current = context?(), let client = current.client else { return nil }
        let key = cacheKey(id)
        if let load = loads[key] { return await load.value }
        if let failed = missing[key], Date().timeIntervalSince(failed) < 300 { return nil }
        let folder = Self.madeFolder(current.account)
        let load = Task.detached(priority: .userInitiated) { await Self.madeFile(id, client: client, folder: folder) }
        loads[key] = load
        let animation = await load.value
        loads[key] = nil
        if let animation { animations.setObject(animation, forKey: key as NSString) } else { missing[key] = Date() }
        return animation
    }

    nonisolated private static func madeFolder(_ account: String?) -> URL {
        folder.appendingPathComponent("made-" + String(StickerRules.sha256(Data((account ?? "local").utf8)).prefix(16)), isDirectory: true)
    }

    nonisolated private static func madeFile(_ id: String, client: InstantClient, folder: URL) async -> LottieAnimation? {
        let path = folder.appendingPathComponent(id.replacingOccurrences(of: "/", with: "_") + ".tgs")
        var data = try? Data(contentsOf: path)
        if data == nil {
            guard let fetched = try? await client.madeStickerFile(id) else { return nil }
            try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
            try? fetched.write(to: path, options: .atomic)
            data = fetched
        }
        guard let data, let json = try? StickerRules.lottieJSON(tgs: data) else { return nil }
        return try? LottieAnimation.from(data: json)
    }

    nonisolated private static func file(_ sticker: StickerCatalog.Sticker, url: URL) async -> LottieAnimation? {
        let path = folder.appendingPathComponent(sticker.id.replacingOccurrences(of: "/", with: "_") + ".tgs")
        var data = try? Data(contentsOf: path)
        if let kept = data, !StickerRules.matches(kept, sticker) {
            try? FileManager.default.removeItem(at: path)
            data = nil
        }
        if data == nil {
            guard let (fetched, response) = try? await URLSession.shared.impoData(from: url, template: "/stickers/{id}"),
                  (response as? HTTPURLResponse)?.statusCode == 200, StickerRules.matches(fetched, sticker) else { return nil }
            try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
            try? fetched.write(to: path, options: .atomic)
            data = fetched
        }
        guard let data, let json = try? StickerRules.lottieJSON(tgs: data) else { return nil }
        return try? LottieAnimation.from(data: json)
    }

    private func recentKey(_ account: String?) -> String { "instant.stickers.recent." + (account ?? "local") }

    func recent(account: String?) -> [String] { defaults.stringArray(forKey: recentKey(account)) ?? [] }

    func sent(_ id: String, account: String?) {
        defaults.set(StickerRules.recent(recent(account: account), sending: id), forKey: recentKey(account))
    }
}

struct StickerView: View {
    let id: String
    let emoji: String
    let size: CGFloat
    var replays = false
    var still = false
    var fallback: String? = nil
    var label: String? = nil
    var open: (() -> Void)? = nil
    @State private var animation: LottieAnimation?
    @State private var failed = false
    @State private var visible = false
    @State private var once = false
    @State private var replay = 0

    var body: some View {
        ZStack {
            if let animation {
                LottieView(animation: animation)
                    .resizable()
                    .playbackMode(still ? .paused(at: .progress(0)) : visible
                        ? .playing(.fromProgress(0, toProgress: 1, loopMode: once ? .playOnce : .loop))
                        : .paused(at: .currentFrame))
                    .id(replay)
            } else if failed, let fallback {
                Text(fallback).font(AppFont.meta).foregroundStyle(InstantStyle.muted).multilineTextAlignment(.center)
            } else if emoji.isEmpty {
                RoundedRectangle(cornerRadius: AppRadii.lg, style: .continuous).fill(InstantStyle.hover)
            } else {
                Text(emoji).font(.system(size: size * 0.62)).minimumScaleFactor(0.5)
            }
        }
        .frame(width: size, height: size)
        .contentShape(Rectangle())
        .onAppear {
            once = ProcessInfo.processInfo.isLowPowerModeEnabled
            visible = true
        }
        .onDisappear { visible = false }
        .task(id: id) {
            animation = StickerStore.shared.cachedAnimation(id)
            if animation == nil { animation = await StickerStore.shared.animation(id) }
            failed = animation == nil
        }
        .modifier(StickerReplay(active: replays && once && animation != nil, open: open) { replay += 1 })
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(label ?? String(localized: "\(String(describing: emoji)) sticker"))
        .accessibilityAddTraits(open == nil ? [] : .isButton)
    }
}

private struct StickerMenu: ViewModifier {
    let id: String
    let active: Bool
    let mine: Bool
    let removed: () -> Void

    func body(content: Content) -> some View {
        if active {
            content.contextMenu {
                if mine {
                    Button(role: .destructive) {
                        Task { if await StickerStore.shared.remove([id]) { removed() } }
                    } label: { ImpoLabel(String(localized: "Remove"), icon: "trash-2") }
                } else {
                    StickerAddButton(id: id)
                }
            }
        } else {
            content
        }
    }
}

struct StickerAddButton: View {
    let id: String

    var body: some View {
        if StickerStore.shared.isSaved(id) {
            Button {} label: { ImpoLabel(String(localized: "In My stickers"), icon: "check") }.disabled(true)
        } else {
            Button { Task { await StickerStore.shared.add(id) } } label: { ImpoLabel(String(localized: "Add to My stickers"), icon: "plus") }
        }
    }
}

@MainActor enum StickerPresenter {
    private static var window: UIWindow? {
        UIApplication.shared.connectedScenes.compactMap { ($0 as? UIWindowScene)?.keyWindow }.first
    }

    private static var top: UIViewController? {
        guard var top = window?.rootViewController else { return nil }
        while let next = top.presentedViewController { top = next }
        return top
    }

    static func manage() {
        guard let top else { return }
        weak var shown: UIViewController?
        let host = UIHostingController(rootView: StickerManager { shown?.dismiss(animated: true) })
        shown = host
        top.present(host, animated: true)
    }

    static func full(limit: Int) {
        guard let top else { return }
        let alert = UIAlertController(title: String(localized: "My stickers is full (\(limit)). Remove some first."), message: nil, preferredStyle: .alert)
        alert.addAction(UIAlertAction(title: String(localized: "Manage"), style: .default) { _ in manage() })
        alert.addAction(UIAlertAction(title: String(localized: "Cancel"), style: .cancel))
        top.present(alert, animated: true)
    }

    static func notice(_ text: String) {
        UIAccessibility.post(notification: .announcement, argument: text)
        guard let window else { return }
        let host = UIHostingController(rootView: StickerNotice(text: text))
        host.sizingOptions = .intrinsicContentSize
        host.view.backgroundColor = .clear
        host.view.isUserInteractionEnabled = false
        host.view.translatesAutoresizingMaskIntoConstraints = false
        window.addSubview(host.view)
        NSLayoutConstraint.activate([
            host.view.centerXAnchor.constraint(equalTo: window.centerXAnchor),
            host.view.topAnchor.constraint(equalTo: window.safeAreaLayoutGuide.topAnchor, constant: AppSpace.s2),
        ])
        Task {
            try? await Task.sleep(for: .seconds(2))
            host.view.removeFromSuperview()
        }
    }
}

private struct StickerNotice: View {
    let text: String

    var body: some View {
        Text(text).font(AppFont.meta.weight(.medium)).foregroundStyle(InstantStyle.ink)
            .padding(.horizontal, AppSpace.s3).padding(.vertical, AppSpace.s2)
            .background(.regularMaterial, in: Capsule())
            .accessibilityIdentifier("stickers.notice")
    }
}

struct StickerManager: View {
    let close: () -> Void
    @State private var selected: Set<String> = []
    @State private var removing = false

    private var store: StickerStore { StickerStore.shared }

    var body: some View {
        NavigationStack {
            ScrollView {
                if store.saved.isEmpty {
                    Text("Ask Impo to make a sticker, or long-press any sticker to add it.")
                        .font(AppFont.meta).foregroundStyle(InstantStyle.muted).multilineTextAlignment(.center)
                        .padding(AppSpace.s5)
                }
                LazyVGrid(columns: [GridItem(.adaptive(minimum: 76), spacing: 8)], spacing: 8) {
                    ForEach(store.saved) { sticker in
                        let on = selected.contains(sticker.id)
                        Button {
                            if on { selected.remove(sticker.id) } else { selected.insert(sticker.id) }
                            Haptics.tap()
                        } label: {
                            StickerView(id: sticker.id, emoji: sticker.emoji, size: 64, still: true, label: sticker.name)
                                .padding(6)
                                .background(on ? InstantStyle.hover : .clear, in: RoundedRectangle(cornerRadius: AppRadii.lg, style: .continuous))
                                .overlay(alignment: .topTrailing) {
                                    if on {
                                        ImpoIcon("circle-check", size: 18).foregroundStyle(InstantStyle.ink)
                                    } else {
                                        Circle().strokeBorder(InstantStyle.tertiary, lineWidth: 1.5).frame(width: 16, height: 16)
                                    }
                                }
                        }
                        .buttonStyle(.plain)
                        .accessibilityAddTraits(on ? .isSelected : [])
                        .accessibilityIdentifier("stickers.manage.\(sticker.id)")
                    }
                }
                .padding(AppSpace.s3)
            }
            .background(InstantBackground())
            .navigationTitle(String(localized: "My stickers"))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Text(verbatim: "\(store.saved.count) / \(store.savedLimit)").font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                        .accessibilityIdentifier("stickers.manage.count")
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button(String(localized: "Done"), action: close).accessibilityIdentifier("stickers.manage.done")
                }
                ToolbarItem(placement: .bottomBar) {
                    Button(role: .destructive) {
                        removing = true
                        Task {
                            _ = await store.remove(Array(selected))
                            selected = selected.filter { id in store.saved.contains { $0.id == id } }
                            removing = false
                        }
                    } label: {
                        Text("Remove (\(selected.count))")
                    }
                    .disabled(selected.isEmpty || removing)
                    .accessibilityIdentifier("stickers.manage.remove")
                }
            }
            .task { await store.loadSaved() }
        }
    }
}

private struct StickerReplay: ViewModifier {
    let active: Bool
    let open: (() -> Void)?
    let replay: () -> Void

    func body(content: Content) -> some View {
        if let open { Button(action: active ? replay : open) { content }.buttonStyle(.plain) }
        else if active { content.onTapGesture(perform: replay) }
        else { content }
    }
}

enum StickerLayout {
    static let message: CGFloat = 150
    static let panelHeight: CGFloat = 300
    static let cell: CGFloat = 72
}

struct StickerReply: View {
    let label: String
    let id: String
    @State private var showing = false

    var body: some View {
        sticker(size: StickerLayout.message, open: { showing = true })
            .accessibilityIdentifier("reply.sticker.open")
            .sheet(isPresented: $showing) {
                VStack(spacing: AppSpace.s4) {
                    sticker(size: 240)
                    if !StickerStore.shared.isSaved(id) {
                        Button(String(localized: "Add to My stickers")) {
                            showing = false
                            Task { await StickerStore.shared.add(id) }
                        }
                        .buttonStyle(SecondaryButtonStyle())
                        .accessibilityIdentifier("reply.sticker.add")
                    }
                    Button("Done") { showing = false }.buttonStyle(SecondaryButtonStyle())
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .background(InstantBackground())
                .presentationDetents([.medium])
                .accessibilityIdentifier("reply.sticker.preview")
            }
    }

    private func sticker(size: CGFloat, open: (() -> Void)? = nil) -> some View {
        StickerView(id: id, emoji: StickerStore.shared.emoji(id) ?? "", size: size, replays: true, fallback: label, label: label, open: open)
    }
}

struct StickerMessage: View {
    let id: String
    let emoji: String
    let identifier: String

    var body: some View {
        StickerView(id: id, emoji: emoji, size: StickerLayout.message, replays: true)
            .accessibilityIdentifier("\(identifier).sticker")
    }
}

struct StickerPanel: View {
    let account: String?
    let identifier: String
    var choosing = false
    let onSend: (StickerCatalog.Sticker) -> Bool
    @State private var recent: [String] = []
    @State private var selected: String?
    @State private var jump: Jump?

    private struct Jump: Equatable {
        let section: String
        let id = UUID()
    }

    private var store: StickerStore { StickerStore.shared }

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: AppRadii.lg, style: .continuous)
        GeometryReader { geometry in
            if let catalog = store.catalog {
                grid(catalog, width: geometry.size.width)
            } else if store.catalogFailed {
                VStack(spacing: AppSpace.s3) {
                    Text("Stickers couldn't load.").font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                    Button("Try again") { Task { await store.loadCatalog(force: true) } }
                        .font(AppFont.meta.weight(.semibold)).foregroundStyle(InstantStyle.ink)
                        .accessibilityIdentifier("\(identifier).retry")
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
            } else {
                ProgressView().frame(maxWidth: .infinity, maxHeight: .infinity)
            }
        }
        .frame(height: StickerLayout.panelHeight)
        .background(InstantStyle.paperElevated)
        .clipShape(shape)
        .contentShape(shape)
        .overlay(shape.strokeBorder(InstantStyle.border, lineWidth: 1).allowsHitTesting(false))
        .geometryGroup()
        .task {
            recent = store.recent(account: account)
            async let saved: Void = store.loadSaved()
            await store.loadCatalog()
            await saved
        }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier(identifier)
    }

    private struct Shelf: Identifiable {
        let id: String
        let title: String
        let stickers: [StickerCatalog.Sticker]
    }

    private func shelves(_ catalog: StickerCatalog) -> [Shelf] {
        let recentStickers = StickerRules.shownRecent(recent, index: store.lookup)
        let packs = catalog.packs.map { Shelf(id: $0.id, title: $0.title, stickers: $0.stickers) }
        let mine = Shelf(id: Self.madeShelf, title: String(localized: "My stickers"), stickers: store.saved)
        if choosing { return (store.saved.isEmpty ? [] : [mine]) + packs }
        return (recentStickers.isEmpty ? [] : [Shelf(id: "recent", title: String(localized: "Recent"), stickers: recentStickers)])
            + [mine] + packs
    }

    private static let madeShelf = "made"

    private func grid(_ catalog: StickerCatalog, width: CGFloat) -> some View {
        let sections = shelves(catalog)
        let gridWidth = width - 16
        let columns = max(5, Int(gridWidth / StickerLayout.cell))
        let cell = max(44, gridWidth / CGFloat(columns))
        return VStack(spacing: 0) {
            tabs(sections)
            Divider().overlay(InstantStyle.border)
            ScrollViewReader { proxy in
                ScrollView {
                    LazyVGrid(columns: Array(repeating: GridItem(.fixed(cell), spacing: 0), count: columns), alignment: .leading, spacing: 0) {
                        ForEach(sections) { section in
                            Section {
                                ForEach(section.stickers) { sticker in
                                    Button {
                                        if onSend(sticker) { Haptics.action() }
                                    } label: {
                                        StickerView(id: sticker.id, emoji: sticker.emoji, size: cell - 10, label: StickerRules.isMade(sticker.id) ? sticker.name : nil)
                                            .frame(width: cell, height: cell)
                                    }
                                    .buttonStyle(PressStyle())
                                    .modifier(StickerMenu(id: sticker.id, active: !choosing, mine: section.id == Self.madeShelf) {
                                        recent.removeAll { $0 == sticker.id }
                                    })
                                    .id("\(section.id)|\(sticker.id)")
                                    .accessibilityIdentifier("\(identifier).sticker.\(sticker.id)")
                                }
                            } header: {
                                VStack(alignment: .leading, spacing: 2) {
                                    HStack(spacing: AppSpace.s2) {
                                        Text(section.title).font(AppFont.meta.weight(.semibold)).foregroundStyle(InstantStyle.muted)
                                        if section.id == Self.madeShelf, !choosing {
                                            Spacer(minLength: 0)
                                            Text(verbatim: "\(store.saved.count) / \(store.savedLimit)").font(AppFont.meta).foregroundStyle(InstantStyle.tertiary)
                                            Button(String(localized: "Manage")) { StickerPresenter.manage() }
                                                .font(AppFont.meta.weight(.semibold)).foregroundStyle(InstantStyle.ink)
                                                .accessibilityIdentifier("\(identifier).manage")
                                        }
                                    }
                                    if section.id == Self.madeShelf && section.stickers.isEmpty {
                                        Text("Ask Impo to make a sticker, or long-press any sticker to add it.")
                                            .font(AppFont.meta).foregroundStyle(InstantStyle.tertiary)
                                            .accessibilityIdentifier("\(identifier).made.empty")
                                    }
                                }
                                .frame(maxWidth: .infinity, alignment: .leading)
                                .padding(.horizontal, 6).padding(.top, 10).padding(.bottom, 4)
                                .id(section.id)
                            }
                        }
                    }
                    .scrollTargetLayout()
                    .padding(.horizontal, 8)
                    Text(catalog.credit).font(AppFont.scaled(11, relativeTo: .caption2)).foregroundStyle(InstantStyle.tertiary)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .padding(.horizontal, 14).padding(.top, 12).padding(.bottom, 16)
                        .accessibilityIdentifier("\(identifier).credit")
                }
                .onScrollTargetVisibilityChange(idType: String.self, threshold: 0.2) { shown in
                    guard jump == nil, let first = shown.first, let section = first.split(separator: "|").first else { return }
                    selected = String(section)
                }
                .onChange(of: jump) { _, target in
                    guard let target else { return }
                    proxy.scrollTo(target.section, anchor: .top)
                    Task {
                        for _ in 0..<2 {
                            try? await Task.sleep(for: .milliseconds(60))
                            guard jump == target else { return }
                            proxy.scrollTo(target.section, anchor: .top)
                        }
                        try? await Task.sleep(for: .milliseconds(250))
                        if jump == target { jump = nil }
                    }
                }
            }
        }
    }

    private func tabs(_ sections: [Shelf]) -> some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 2) {
                ForEach(sections) { section in
                    let isSelected = (selected ?? sections.first?.id) == section.id
                    Button {
                        selected = section.id
                        jump = Jump(section: section.id)
                    } label: {
                        Group {
                            if section.id == "recent" {
                                ImpoIcon("clock", size: 20).foregroundStyle(InstantStyle.icon)
                            } else if section.id == Self.madeShelf {
                                ImpoIcon("sparkles", size: 20).foregroundStyle(InstantStyle.icon)
                            } else {
                                if let first = section.stickers.first { StickerView(id: first.id, emoji: first.emoji, size: 32, still: true) }
                            }
                        }
                        .frame(width: 40, height: 40)
                        .background(isSelected ? InstantStyle.hover : .clear, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(PressStyle())
                    .accessibilityLabel(section.title)
                    .accessibilityAddTraits(isSelected ? .isSelected : [])
                    .accessibilityIdentifier("\(identifier).tab.\(section.id)")
                }
            }
            .padding(.horizontal, 6).padding(.vertical, 4)
        }
    }
}
