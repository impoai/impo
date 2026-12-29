import SwiftUI
import UIKit

enum LocalStorage {
    struct Use: Equatable, Sendable {
        var chat: Int64
        var files: Int64
        var other: Int64
        var total: Int64 { chat + files + other }
    }

    struct Places: Sendable {
        let app: URL
        let chat: [URL]
        let files: [URL]
    }

    static let keptLegacy: Set<String> = ["SpaceLists"]

    static var places: Places {
        Places(app: URL(fileURLWithPath: NSHomeDirectory(), isDirectory: true),
               chat: [MainChatDatabase.root, ConversationStore.base],
               files: [FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0]])
    }

    static func measure(_ places: Places) -> Use {
        let all = size(of: places.app)
        let chat = places.chat.reduce(Int64(0)) { $0 + size(of: $1) }
        let files = places.files.reduce(Int64(0)) { $0 + size(of: $1) }
        return Use(chat: chat, files: files, other: max(0, all - chat - files))
    }

    static func size(of folder: URL) -> Int64 {
        let keys: Set<URLResourceKey> = [.isRegularFileKey, .totalFileAllocatedSizeKey, .fileAllocatedSizeKey, .fileSizeKey]
        guard let walk = FileManager.default.enumerator(at: folder, includingPropertiesForKeys: Array(keys), errorHandler: { _, _ in true }) else { return 0 }
        var total: Int64 = 0
        for case let file as URL in walk {
            guard let values = try? file.resourceValues(forKeys: keys), values.isRegularFile == true else { continue }
            total += Int64(values.totalFileAllocatedSize ?? values.fileAllocatedSize ?? values.fileSize ?? 0)
        }
        return total
    }

    @discardableResult
    static func moveChatsAside(database: URL = MainChatDatabase.root, legacy: URL = ConversationStore.base,
                               trash: URL = FileManager.default.temporaryDirectory) -> URL {
        let fileManager = FileManager.default
        let bin = trash.appendingPathComponent("ChatStorage-" + UUID().uuidString, isDirectory: true)
        try? fileManager.createDirectory(at: bin, withIntermediateDirectories: true)
        let conversations = ((try? fileManager.contentsOfDirectory(at: legacy, includingPropertiesForKeys: nil)) ?? [])
            .filter { !keptLegacy.contains($0.lastPathComponent) }
        for (index, item) in ([database] + conversations).enumerated() where fileManager.fileExists(atPath: item.path) {
            do { try fileManager.moveItem(at: item, to: bin.appendingPathComponent(String(index))) }
            catch { try? fileManager.removeItem(at: item) }
        }
        return bin
    }

    static func discardChats() -> Task<Void, Never> {
        let bin = moveChatsAside()
        return Task.detached(priority: .utility) { try? FileManager.default.removeItem(at: bin) }
    }

    @MainActor static func clearDownloads() async {
        FaceImages.shared.clear()
        URLCache.shared.removeAllCachedResponses()
        await Task.detached(priority: .userInitiated) {
            DeliveredFileCache.clear()
            try? FileManager.default.removeItem(at: StickerStore.folder)
        }.value
    }

    static func label(_ bytes: Int64) -> String {
        let formatter: ByteCountFormatter = CachedFormatter.formatter("storage.bytes") {
            let formatter = ByteCountFormatter()
            formatter.countStyle = .file
            formatter.allowsNonnumericFormatting = false
            return formatter
        }
        return formatter.string(fromByteCount: bytes)
    }
}

struct StorageSettingsView: View {
    private enum Action: String, Identifiable {
        case clearFiles, resetChats
        var id: String { rawValue }
    }

    @Environment(AppModel.self) private var model
    @State private var use: LocalStorage.Use?
    @State private var busy = false
    @State private var confirming: Action?
    @State private var note: String?

    var body: some View {
        SettingsPage(title: String(localized: "Storage")) {
            PanelScroll {
                VStack(alignment: .leading, spacing: AppSpace.s2) {
                    Text(use.map { String(localized: "Approximately \(LocalStorage.label($0.total))") } ?? String(localized: "Calculating…"))
                        .font(AppFont.h2).accessibilityIdentifier("storage.total")
                    Text("Impo's data on this device, not counting the app itself.")
                        .font(AppFont.meta).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
                }
                VStack(spacing: 0) {
                    row(String(localized: "Chat history"), detail: String(localized: "Messages kept here so chats open at once."),
                        bytes: use?.chat, id: "storage.chat")
                    row(String(localized: "Images and files"), detail: String(localized: "Images and files you opened, and other downloads."),
                        bytes: use?.files, id: "storage.files")
                    row(String(localized: "Other"), detail: String(localized: "Photo models, the photo index, Rewind recordings and settings."),
                        bytes: use?.other, id: "storage.other")
                }.paperSurface()
                VStack(spacing: AppSpace.s3) {
                    Button(String(localized: "Clear downloaded images and files")) { confirming = .clearFiles }
                        .accessibilityIdentifier("storage.clearFiles")
                    Button(String(localized: "Reset chat storage"), role: .destructive) { confirming = .resetChats }
                        .accessibilityIdentifier("storage.resetChats")
                }.buttonStyle(SecondaryButtonStyle()).disabled(busy)
                if busy { ProgressView().frame(maxWidth: .infinity) }
                else if let note {
                    Text(note).font(AppFont.meta).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
                        .accessibilityIdentifier("storage.note")
                }
            }
        }
        .task { await measure() }
        .confirmationDialog(title(confirming), isPresented: Binding(get: { confirming != nil }, set: { if !$0 { confirming = nil } }),
                            titleVisibility: .visible, presenting: confirming) { action in
            Button(title(action), role: .destructive) { perform(action) }
            Button("Cancel", role: .cancel) {}
        } message: { action in
            switch action {
            case .clearFiles: Text("Images and files download again when you open them.")
            case .resetChats: Text("Chat history is kept on the server. After the reset, recent messages download again.")
            }
        }
    }

    private func row(_ title: String, detail: String, bytes: Int64?, id: String) -> some View {
        HStack(alignment: .firstTextBaseline, spacing: AppSpace.s3) {
            VStack(alignment: .leading, spacing: 2) {
                Text(title).font(AppFont.rowTitle)
                Text(detail).font(AppFont.meta).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
            }
            Spacer(minLength: 4)
            Text(bytes.map(LocalStorage.label) ?? "—").font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted).monospacedDigit()
        }
        .padding(.horizontal, AppSpace.s4).padding(.vertical, AppSpace.s3).frame(minHeight: 54)
        .accessibilityElement(children: .combine).accessibilityIdentifier(id)
    }

    private func title(_ action: Action?) -> String {
        switch action {
        case .clearFiles: String(localized: "Clear downloaded images and files")
        case .resetChats, nil: String(localized: "Reset chat storage")
        }
    }

    private func perform(_ action: Action) {
        guard !busy else { return }
        busy = true; note = nil
        Task {
            switch action {
            case .clearFiles:
                await LocalStorage.clearDownloads()
                note = String(localized: "Images and files cleared.")
            case .resetChats:
                await model.resetChatStorage()
                note = String(localized: "Chat storage reset. Recent messages are downloading.")
            }
            await measure()
            busy = false
        }
    }

    private func measure() async {
        let places = LocalStorage.places
        use = await Task.detached(priority: .utility) { LocalStorage.measure(places) }.value
    }
}
