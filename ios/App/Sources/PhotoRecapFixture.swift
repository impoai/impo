#if DEBUG
import Foundation
import InstantClient
import PhotoIntelligence
import SwiftUI

struct PhotoRecapFixturePhotos: @unchecked Sendable {
    let images: [String: UIImage]
    static let names = ["ramen", "sushi", "dog", "coffee", "camping", "mountain", "concert", "stadium", "tennis",
                        "beach", "cat", "hamburger", "ice-cream", "pizza", "street", "street-sign", "group", "portrait"]
    static func id(_ name: String) -> String { "recap-fixture:" + name }
    var ids: [String] { Self.names.map(Self.id).filter { images[$0] != nil } }
    func readable(_ ids: [String]) -> [String] { PhotoRecapPresentation.distinct(ids.filter { images[$0] != nil }, limit: ids.count) }

    static func load() -> Self {
        let root = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0].appendingPathComponent("PhotoRecapFixture")
        let pairs = names.compactMap { name -> (String, UIImage)? in
            guard let image = UIImage(contentsOfFile: root.appendingPathComponent(name + ".jpg").path) else { return nil }
            return (id(name), image)
        }
        return Self(images: Dictionary(uniqueKeysWithValues: pairs))
    }
}

private struct PhotoRecapFixtureSectionKey: EnvironmentKey {
    static let defaultValue: String? = nil
}
private struct PhotoRecapFixturePhotosKey: EnvironmentKey {
    static let defaultValue: PhotoRecapFixturePhotos? = nil
}
extension EnvironmentValues {
    var photoRecapFixtureSection: String? {
        get { self[PhotoRecapFixtureSectionKey.self] }
        set { self[PhotoRecapFixtureSectionKey.self] = newValue }
    }
    var photoRecapFixturePhotos: PhotoRecapFixturePhotos? {
        get { self[PhotoRecapFixturePhotosKey.self] }
        set { self[PhotoRecapFixturePhotosKey.self] = newValue }
    }
}

struct PhotoRecapFixture: View {
    @State private var index: MyPhotosIndex?
    @State private var life: PhotoLifeModel?
    @State private var reading: PhotoRecapReading?
    @State private var chat = false
    @State private var shown: PhotoSheet?
    @State private var failure: String?
    @State private var photos = PhotoRecapFixturePhotos(images: [:])
    private let section = ProcessInfo.processInfo.arguments.drop(while: { $0 != "--photo-recap-section" }).dropFirst().first ?? "library"
    var body: some View {
        ZStack {
            InstantBackground()
            GeometryReader { geometry in
                VStack(spacing: 0) {
                    BackHeader(title: "Photo Recap", onBack: {}).frame(height: AppLayout.headerHeight).background(InstantStyle.paper)
                    ScrollView {
                        VStack(alignment: .leading, spacing: 0) {
                            if let index, let life {
                                if section == "read" {
                                    VStack(alignment: .leading, spacing: AppSpace.s3) {
                                        PhotoRecapReadingCard(photo: reading)
                                        HStack {
                                            Text("2,418 of 2,600 read").font(AppFont.meta)
                                            Spacer()
                                            Button("Pause") {}.buttonStyle(TextButtonStyle(fills: false)).fixedSize()
                                        }
                                    }.padding(AppSpace.s4).paperSurface(cornerRadius: AppRadii.lg).padding(AppLayout.pageInset)
                                } else {
                                    MyPhotosView(onAskSent: { chat = true }, photoLife: life).environment(index)
                                        .padding(AppLayout.pageInset)
                                }
                            } else { Text(failure ?? "Loading fixture photos…").padding() }
                        }
                    }
                    .frame(width: geometry.size.width, height: max(0, geometry.size.height - AppLayout.headerHeight))
                    .clipped()
                }.frame(width: geometry.size.width, height: geometry.size.height, alignment: .top)
            }
        }
        .sheet(isPresented: $chat) {
            ZStack {
                InstantBackground()
                VStack(spacing: 0) {
                    BackHeader(title: String(localized: "Chat"), onBack: { chat = false }).frame(height: AppLayout.headerHeight)
                    ScrollView {
                        VStack(alignment: .leading, spacing: AppSpace.s5) {
                            ConversationUserMessage(text: life?.asked?.question ?? "Where did I eat in March?")
                            ConversationAssistantMessage(id: "recap-fixture-answer", text: life?.asked?.answer ?? "", identifier: "fixture.answer", spacing: AppSpace.s3, reply: {}) {
                                Button {
                                    shown = PhotoSheet(title: "Mar 14 · Tokyo", lines: [], ids: [PhotoRecapFixturePhotos.id("ramen")], note: nil)
                                } label: {
                                    VStack(alignment: .leading, spacing: 6) {
                                        AssetThumbnail(id: PhotoRecapFixturePhotos.id("ramen"), side: 180).frame(width: 160, height: 120).clipShape(RoundedRectangle(cornerRadius: AppRadii.md))
                                        Text("Mar 14 · Tokyo").font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                                    }
                                }.buttonStyle(PressStyle())
                            }
                        }.padding(AppLayout.pageInset)
                    }
                    Text("Synthetic Photo Recap fixture").font(AppFont.meta).foregroundStyle(InstantStyle.muted).padding(AppSpace.s3)
                }
            }
            .sheet(item: $shown) { PhotoEvidenceSheet(sheet: $0) }
            .environment(\.photoRecapFixturePhotos, photos)
        }
        .task {
            let photos = PhotoRecapFixturePhotos.load()
            let ids = photos.ids
            guard !ids.isEmpty else { failure = "Stage the DEBUG fixture images in Library/Caches/PhotoRecapFixture."; return }
            self.photos = photos
            do {
                let summary = try Self.summary(ids: ids)
                let base = FileManager.default.temporaryDirectory.appendingPathComponent("photo-recap-fixture-" + UUID().uuidString)
                let fake = RecapFixtureIndex(summary: summary)
                let index = MyPhotosIndex(base: base, make: { _, _, _, _ in fake })
                let account = MyPhotosIndex.Account(scope: "recap-fixture", endpoint: URL(string: "http://127.0.0.1:3077")!)
                index.use(account); await index.continueIfNeeded()
                let evidence = PhotoLifeEvidenceBuilder.build(summary, scope: .init(allPhotos: true, people: false, limitedAccess: false, complete: true, total: summary.library.indexed))
                let server = RecapFixtureTransport(evidence: evidence, photo: ids[0])
                let root = index.storage(scope: account.scope).root
                try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
                let state = PhotoLifeLocalState(profileOn: true, sourceID: "fixture-source", epoch: 1)
                try JSONEncoder().encode(state).write(to: root.appendingPathComponent("impo-life.json"))
                try JSONEncoder().encode(evidence).write(to: root.appendingPathComponent("impo-life-evidence.json"))
                let life = PhotoLifeModel(index: index, services: .init(transport: { server }, deviceID: { "fixture-device" }, aiConsent: { true }))
                life.use(account); life.refresh(); await life.settle()
                self.reading = try await index.readingPhoto(ids[0]); self.index = index; self.life = life
                if section == "answer" {
                    life.ask("Where did I eat in March?")
                    for _ in 0..<100 where life.asked?.working != false { await Task.yield() }
                    chat = true
                }
            } catch { failure = error.localizedDescription }
        }
        .environment(\.photoRecapFixturePhotos, photos)
        .environment(\.photoRecapFixtureSection, ["read", "library", "profile", "groups", "ask"].contains(section) ? section : nil)
    }

    private static func summary(ids: [String]) throws -> LifeSummary {
        let specs: [(String, String, String, Int, [String])] = [
            ("year:2026", "year", "2026", 418, ["ramen", "coffee", "dog"]),
            ("year:2025", "year", "2025", 372, ["camping", "mountain", "beach"]),
            ("year:2024", "year", "2024", 346, ["tennis", "stadium", "concert"]),
            ("year:2023", "year", "2023", 310, ["sushi", "pizza", "cat"]),
            ("year:2022", "year", "2022", 289, ["concert", "street", "cat"]),
            ("year:2021", "year", "2021", 261, ["tennis", "stadium", "beach"]),
            ("year:2020", "year", "2020", 233, ["ramen", "coffee", "concert"]),
            ("year:2019", "year", "2019", 189, ["sushi", "pizza", "tennis"]),
            ("trip:2026-03-10.jp", "trip", "Tokyo, Japan", 42, ["street", "ramen", "sushi", "coffee", "street-sign", "concert", "stadium", "beach", "mountain"]),
            ("interest:sports.racket.tennis", "interest", "Tennis", 37, ["tennis", "stadium", "group"]),
            ("city:tokyo|jp", "city", "Tokyo, JP", 212, ["street", "ramen", "sushi", "street-sign", "coffee"]),
            ("cuisine:japanese", "cuisine", "Japanese food", 37, ["ramen", "sushi"]),
            ("food", "food", "Food", 126, ["ramen", "sushi", "coffee", "pizza", "ice-cream", "hamburger"]),
            ("label:dog", "label", "Dogs", 80, ["dog"]),
            ("label:coffee", "label", "Coffee", 49, ["coffee"]),
            ("label:camping", "label", "Camping", 21, ["camping", "mountain"]),
            ("label:concert", "label", "Concerts and games", 28, ["concert", "stadium"]),
        ]
        let groups: [[String: Any]] = specs.map { spec in
            let samples = spec.4.map(PhotoRecapFixturePhotos.id).filter { ids.contains($0) }
            return ["id": spec.0, "kind": spec.1, "title": spec.2, "photoCount": spec.3, "dayCount": 9,
                    "firstDay": "2019-04-02", "lastDay": "2026-11-20", "facts": [:], "sampleAssetIDs": samples, "membersFingerprint": "fixture"]
        }
        let json: [String: Any] = ["library": ["indexed": 2418, "photos": 2418, "videos": 0, "screenshots": 0,
                                             "firstDay": "2019-04-02", "lastDay": "2026-11-20"], "groups": groups, "analysisVersion": "fixture"]
        return try JSONDecoder().decode(LifeSummary.self, from: JSONSerialization.data(withJSONObject: json))
    }
}

private final class RecapFixtureIndex: PhotoIndexInstance, @unchecked Sendable {
    let summary: LifeSummary
    var isEnabled: Bool { true }
    var failure: IndexFailure? { nil }
    var state: IndexingState {
        var value = IndexSummary(); value.indexedCount = summary.library.indexed; value.isSearchable = true
        return .ready(summary: value)
    }
    var states: AsyncStream<IndexingState> { AsyncStream { $0.yield(state); $0.finish() } }
    var batches: AsyncStream<IndexedBatch> { AsyncStream { $0.finish() } }
    init(summary: LifeSummary) { self.summary = summary }
    func enable() async {}
    func disable() {}
    func continueIfNeeded() {}
    func shutdown() async {}
    func configure(_ options: IndexOptions) {}
    func pause() {}
    func resume() {}
    func page(matching query: String, people: [Int], limit: Int, offset: Int) async throws -> PhotoSearchPage { .init(matches: [], total: 0, reading: nil) }
    func topFacets(limit: Int) async throws -> [Facet] { [] }
    func peopleGroups() async throws -> [Person] { [] }
    func interestGroups() async throws -> [Interest] { [] }
    func lifeSummary(samples: Int) async throws -> LifeSummary {
        var result = summary
        for n in result.groups.indices { result.groups[n].sampleAssetIDs = Array(result.groups[n].sampleAssetIDs.prefix(samples)) }
        return result
    }
    func toolResult(_ name: String, arguments: [String: Any], timeZone: TimeZone) async throws -> Data {
        let id = (arguments["asset_ids"] as? [String])?.first ?? ""
        return try JSONSerialization.data(withJSONObject: ["photos": [["asset_id": id, "date": "2026-03-14T20:12",
            "places": ["Ramen shop"], "location": ["city": "Tokyo", "country": "JP"], "labels": [["label": "Noodles"], ["label": "Egg"]],
            "food": ["dishes": ["Ramen"], "cuisines": ["cuisine:japanese"]]]]])
    }
}

private struct RecapFixtureTransport: PhotoLifeTransport {
    var evidence: PhotoLifeLocalEvidence
    var photo: String
    func view() async throws -> PhotoLife {
        let texts = ["Eats Japanese food about twice a month", "Walks the dog most mornings", "Starts the day with a latte", "Camps in the desert in spring", "Goes to concerts and games", "Plays tennis on weekends", "Visits Tokyo in spring"]
        let fields = texts.enumerated().map { n, text in
            let keys = ["cuisine:japanese", "label:dog", "label:coffee", "label:camping", "label:concert", "interest:sports.racket.tennis", "city:tokyo|jp"]
            let item = evidence.items.first(where: { $0.id == keys[n] }) ?? evidence.items[0]
            return PhotoLife.Statement(text: text, evidence: [.init(source: "fixture-source", item: item.id, hash: item.hash)])
        }
        let source = PhotoLife.Source(id: "fixture-source", deviceId: "fixture-device", status: "open", epoch: 1, sequence: 1, coverage: evidence.coverage)
        return PhotoLife(sources: [source], profile: .init(status: "ready", fields: ["interests": fields]))
    }
    func open(deviceID: String, expectedEpoch: Int, commandID: String) async throws -> PhotoLifeSourceResult { .init(outcome: "opened", source: try await view().sources.first) }
    func put(deviceID: String, _ evidence: PhotoLifeEvidence) async throws -> PhotoLifeSourceResult { .init(outcome: "stored", source: try await view().sources.first) }
    func withdraw(deviceID: String, epoch: Int) async throws -> PhotoLife { try await view() }
    func erase(_ epochs: [String: Int]) async throws -> PhotoLife { try await view() }
    func requestProfile() async throws -> PhotoLife { try await view() }
    func ask(_ question: String, deviceID: String) -> AsyncThrowingStream<PhotoLifeAnswerUpdate, Error> {
        AsyncThrowingStream { continuation in
            continuation.yield(.init(text: "Ramen at a shop in Tokyo, on Saturday, March 14. You had sushi twice that month, too.", toolCalls: [], toolsRunning: false, sent: true))
            continuation.finish()
        }
    }
}
#endif
