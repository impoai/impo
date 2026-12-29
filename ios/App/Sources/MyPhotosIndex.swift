import CryptoKit
import Foundation
import Photos
import PhotoIntelligence

/// The part of one PhotoIntelligence instance the app uses; tests give a fake.
protocol PhotoIndexInstance: AnyObject, Sendable {
    var isEnabled: Bool { get }
    var state: IndexingState { get }
    var states: AsyncStream<IndexingState> { get }
    /// Why the last run failed, while the state is `.failed` (photo-life `IndexFailure`): set before that state.
    var failure: IndexFailure? { get }
    func enable() async
    func disable()
    func continueIfNeeded()
    func shutdown() async
    /// New options; a change that needs other data (people) indexes again.
    func configure(_ options: IndexOptions)
    /// Pauses indexing until `resume()`; what is indexed stays usable. The pause lasts across launches.
    func pause()
    func resume()
    /// The photos each part of a run makes searchable, about a hundred at a time, from now on.
    var batches: AsyncStream<IndexedBatch> { get }
    /// The local search under the Photos access of now (photo-life D-25): never a photo the person took away
    /// while it read, nothing once search is off. Newest first when the query has no words; `people` narrows
    /// it to photos of those people. `total` counts every match; `offset` pages through them.
    func page(matching query: String, people: [Int], limit: Int, offset: Int) async throws -> PhotoSearchPage
    func topFacets(limit: Int) async throws -> [Facet]
    func peopleGroups() async throws -> [Person]
    /// What the person does, from the activities of their visits (now and lapsed), under the same rules.
    func interestGroups() async throws -> [Interest]
    /// The groups of the person's life with the photos behind each, read from one state of the index (photo-life D-30).
    func lifeSummary(samples: Int) async throws -> LifeSummary
    /// One of the nine on-device tools (photo-life PROTOCOL.md §5) as JSON text, under the same rules.
    func toolResult(_ name: String, arguments: [String: Any], timeZone: TimeZone) async throws -> Data
}

extension PhotoIntelligence: PhotoIndexInstance {
    var failure: IndexFailure? { lastFailure }
    func page(matching query: String, people: [Int], limit: Int, offset: Int) async throws -> PhotoSearchPage {
        PhotoSearchPage(try await searchWithCurrentAccess(query, people: people, limit: limit, offset: offset))
    }
    func topFacets(limit: Int) async throws -> [Facet] { try await facetsWithCurrentAccess(limit: limit, samples: 4) }
    func peopleGroups() async throws -> [Person] { try await peopleWithCurrentAccess() }
    func interestGroups() async throws -> [Interest] { try await interestsWithCurrentAccess(window: .lifetime) }
    func lifeSummary(samples: Int) async throws -> LifeSummary { try await lifeSummaryWithCurrentAccess(samples: samples) }
    func toolResult(_ name: String, arguments: [String: Any], timeZone: TimeZone) async throws -> Data {
        try JSONSerialization.data(withJSONObject: try await runTool(name, arguments: arguments, timeZone: timeZone), options: [.sortedKeys])
    }
}

struct MyPhotosStorage: Equatable, Sendable {
    let key: String
    let root: URL
    var keychainAccount: String { "ai.impo.photos." + key }
    /// The person's choices for this account (MyPhotosOptions); removed with the rest.
    var optionsFile: URL { root.appendingPathComponent("impo-options.json") }

    init(scope: String, base: URL) {
        key = Self.key(for: scope)
        root = base.appendingPathComponent(key, isDirectory: true)
    }

    static func key(for scope: String) -> String {
        SHA256.hash(data: Data(scope.utf8)).prefix(16).map { String(format: "%02x", $0) }.joined()
    }

    static var defaultBase: URL {
        (FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first ?? URL(fileURLWithPath: NSTemporaryDirectory()))
            .appendingPathComponent("MyPhotos", isDirectory: true)
    }
}

/// Which photos Photo Recap reads: only the photos the person chose (a fixed choice), or how far back: from 3 months
/// or a year before the first run on (then every new photo), or all.
enum MyPhotosRange: String, Codable, CaseIterable, Sendable {
    case chosen, recent, year, all
}

/// What the person chose for Photo Recap on this account. People grouping is off until they turn it on.
struct MyPhotosOptions: Codable, Equatable, Sendable {
    /// Which photos the index reads (the person's one choice when they start).
    var range: MyPhotosRange = .recent
    /// The photos the person chose, by asset id in the order picked, for `.chosen`.
    var chosen: [String] = []
    /// The whole library: the profile's coverage says "all" only then.
    var allPhotos: Bool { range == .all }
    /// Recognize faces on this iPhone to group photos of the same person (downloads the face models).
    var people = false
    /// The person allowed downloading the photo models over cellular data (or a hotspot). Asked when a
    /// download stops for it; the small requests before the download use any connection.
    var cellular = false

    var index: IndexOptions {
        var options = IndexOptions()
        switch range {
        case .chosen: options.window = .chosen(Set(chosen))
        case .recent: options.window = .growing(from: .months(3))
        case .year: options.window = .growing(from: .years(1))
        case .all: options.window = .everything
        }
        options.people = people
        // Venues from the POIs around the photos (contracts/photo-intelligence.md, Places): only 0.01° cell numbers
        // leave the iPhone. Events have no source, so they stay off. Turning places on rebuilds an older index once.
        options.places = true
        options.events = false
        options.allowsCellular = cellular
        return options
    }

    init(range: MyPhotosRange = .recent, chosen: [String] = [], people: Bool = false, cellular: Bool = false) {
        self.range = range; self.chosen = chosen; self.people = people; self.cellular = cellular
    }

    private enum CodingKeys: String, CodingKey { case range, chosen, people, cellular, allPhotos }

    /// Choices saved by an earlier build have `allPhotos` instead of `range`, and maybe no `cellular`: a missing choice is its default.
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        let all = try c.decodeIfPresent(Bool.self, forKey: .allPhotos) ?? false
        range = try c.decodeIfPresent(MyPhotosRange.self, forKey: .range) ?? (all ? .all : .recent)
        chosen = try c.decodeIfPresent([String].self, forKey: .chosen) ?? []
        people = try c.decodeIfPresent(Bool.self, forKey: .people) ?? false
        cellular = try c.decodeIfPresent(Bool.self, forKey: .cellular) ?? false
    }

    func encode(to encoder: Encoder) throws {
        var c = encoder.container(keyedBy: CodingKeys.self)
        try c.encode(range, forKey: .range)
        if !chosen.isEmpty { try c.encode(chosen, forKey: .chosen) }
        try c.encode(people, forKey: .people)
        try c.encode(cellular, forKey: .cellular)
    }

    static func read(_ storage: MyPhotosStorage) -> MyPhotosOptions {
        (try? Data(contentsOf: storage.optionsFile)).flatMap { try? JSONDecoder().decode(MyPhotosOptions.self, from: $0) } ?? MyPhotosOptions()
    }
}

/// Photo Recap on this iPhone (contracts/photo-intelligence.md): one PhotoIntelligence instance for the signed-in
/// account. The index and the models stay on the iPhone.
///
/// Every lifecycle step runs on one chain, in order: an account change shuts the old instance down before the
/// next one exists, and the removal of an account's data (sign-out, account deletion) happens between the steps,
/// so no later instance starts before it ends. Every call records the account (`epoch`) and the on/off state
/// (`generation`) it started with and checks them after each wait: an answer for an earlier account, or from
/// before search was turned off, is dropped.
@MainActor @Observable
final class MyPhotosIndex {
    struct Account: Equatable, Sendable {
        let scope: String
        let endpoint: URL
    }
    typealias Make = @MainActor (Account, MyPhotosStorage, SecretStore, MyPhotosOptions) -> PhotoIndexInstance

    static let shared = MyPhotosIndex()
    static let apiPath = "/api/v1/photo-intelligence"
    /// The public key the model packs are signed with (photo-life `dist-encrypted/trust.json`, Ed25519); the app
    /// installs only packs it signed. Packs signed with another key need a new app build.
    static let trustRoot = TrustRoot(keyID: "photolife-sdk-2026-11", publicKeyBase64: "XlHws3Ft3XZMEcADlFcjVgEK06fZxUD26o+9+CmxEDQ=")

    private(set) var state: IndexingState = .notConfigured
    /// Why the run failed, while `state` is `.failed`: what Photo Recap says and offers. Nil otherwise.
    private(set) var failure: IndexFailure?
    /// The person turned search on for this account (kept on the iPhone; known offline).
    private(set) var isEnabled = false
    /// Changes with the account, when search is turned off and when the options change: anything computed before
    /// belongs to nobody now.
    private(set) var generation = 0
    /// The account's choices; the defaults until its instance exists.
    private(set) var options = MyPhotosOptions()
    /// Changes when the photo library or the access to it may have changed (a change notice, the app became
    /// active): what a screen shows from before is read again.
    private(set) var libraryVersion = 0
    private var libraryObserver: LibraryObserver?
    /// Goes up each time a part of a run made photos usable: screens read their groups again.
    private(set) var batchCount = 0
    /// The photos the latest parts made usable, newest first (at most 24), for "just indexed".
    private(set) var recentlyIndexed: [String] = []
    /// What this iPhone returned to the person's agent, by tool call: the only photos a photo link of that turn
    /// may open here (contracts/photo-life.md, Photo links). Kept in memory, per account, never sent.
    private var toolPhotos: [String: Set<String>] = [:]
    private var batchWatcher: Task<Void, Never>?
    private(set) var account: Account?
    /// Account changes only; an instance made for an older one is never used.
    private var epoch = 0
    private var chain: Task<PhotoIndexInstance?, Never>?
    private var watcher: Task<Void, Never>?
    private let base: URL
    private let secrets: @Sendable (String) -> SecretStore
    private let make: Make

    init(base: URL = MyPhotosStorage.defaultBase, secrets: @escaping @Sendable (String) -> SecretStore = { KeychainSecretStore(account: $0) },
         make: @escaping Make = MyPhotosIndex.live) {
        self.base = base
        self.secrets = secrets
        self.make = make
    }

    /// iOS takes one launch handler per identifier: call once while the app launches (later calls do nothing).
    nonisolated static func registerBackgroundTasks() {
        PhotoIntelligence.registerBackgroundTasks(bundleIdentifier: Bundle.main.bundleIdentifier ?? "ai.impo")
    }

    static func live(_ account: Account, storage: MyPhotosStorage, secrets: SecretStore, options: MyPhotosOptions) -> PhotoIndexInstance {
        #if DEBUG
        let attestation = AttestationMode.automatic
        #else
        let attestation = AttestationMode.appAttest
        #endif
        let version = Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "0"
        let server = ServerConfiguration(baseURL: account.endpoint, trustRoot: trustRoot, clientVersion: version,
                                         attestationMode: attestation, apiPath: apiPath)
        let modelKey = MyPhotosStorage.key(for: "\(account.endpoint.absoluteString)|\(apiPath)|\(trustRoot.keyID)|\(trustRoot.publicKeyBase64)")
        let modelDirectory = storage.root.deletingLastPathComponent().appendingPathComponent("Models/\(modelKey)", isDirectory: true)
        let modelCache = SharedModelCache(directory: modelDirectory, secretStore: KeychainSecretStore(account: "ai.impo.photos.models." + modelKey))
        return PhotoIntelligence(configuration: PhotoIntelligenceConfiguration(server: server, options: options.index,
            layout: StorageLayout(root: storage.root, sharedModels: modelCache), secretStore: secrets))
    }

    func storage(scope: String) -> MyPhotosStorage { MyPhotosStorage(scope: scope, base: base) }

    /// The signed-in account, or nil when nobody is signed in. Keeps the account's data.
    func use(_ account: Account?) {
        guard account != self.account else { return }
        self.account = account
        restart(erasing: nil)
    }

    func remove(scope: String) async {
        let storage = storage(scope: scope)
        if account?.scope == scope {
            account = nil
            restart(erasing: storage)
        } else {
            // Another account, or none, is current: erase between the steps and keep the current instance.
            let previous = chain, secrets = self.secrets
            chain = Task {
                let instance = await previous?.value
                Self.erase(storage, secrets: secrets)
                return instance
            }
        }
        _ = await chain?.value
    }

    private nonisolated static func erase(_ storage: MyPhotosStorage, secrets: @Sendable (String) -> SecretStore) {
        CredentialVault(store: secrets(storage.keychainAccount)).wipe()
        try? FileManager.default.removeItem(at: storage.root)
    }

    private func restart(erasing storage: MyPhotosStorage?) {
        epoch += 1; generation += 1
        let epoch = self.epoch, previous = chain, account = self.account, secrets = self.secrets
        watcher?.cancel(); watcher = nil
        batchWatcher?.cancel(); batchWatcher = nil
        batchCount = 0; recentlyIndexed = []; toolPhotos = [:]
        failure = nil; state = .notConfigured; isEnabled = false; options = MyPhotosOptions()
        chain = Task { [weak self] in
            // Never two instances at once: their background work and files would overlap.
            await previous?.value?.shutdown()
            if let storage { Self.erase(storage, secrets: secrets) }
            guard let self, let account, self.epoch == epoch else { return nil }
            let storage = self.storage(scope: account.scope)
            let options = MyPhotosOptions.read(storage)
            let instance = self.make(account, storage, secrets(storage.keychainAccount), options)
            self.options = options
            self.watch(instance, epoch: epoch)
            return instance
        }
    }

    /// The state with its reason: the reason is set first, so whoever reads a failed state finds why.
    private func show(_ next: IndexingState, of instance: PhotoIndexInstance) {
        // A retry clears the package's reason a moment before its state changes: what is still failed keeps its words.
        if case .failed = next { failure = instance.failure ?? failure } else { failure = nil }
        state = next
    }

    private func watch(_ instance: PhotoIndexInstance, epoch: Int) {
        show(instance.state, of: instance); isEnabled = instance.isEnabled
        watcher = Task { [weak self] in
            for await next in instance.states {
                guard let self, self.epoch == epoch else { return }
                self.show(next, of: instance); self.isEnabled = instance.isEnabled
            }
        }
        batchWatcher = Task { [weak self] in
            for await batch in instance.batches {
                guard let self, self.epoch == epoch else { return }
                self.batchCount += 1
                self.recentlyIndexed = Array((batch.items.sorted { ($0.date ?? .distantPast) > ($1.date ?? .distantPast) }.map(\.assetID) + self.recentlyIndexed).prefix(24))
            }
        }
    }

    /// Whether indexing is paused by the person.
    var isPaused: Bool { if case .paused = state { return true }; return false }

    /// Pauses indexing; what is indexed stays usable. Nothing more is read until `resume()`, also after a relaunch.
    func pause() async {
        let epoch = self.epoch
        guard let instance = await instance(for: epoch) else { return }
        instance.pause()
        show(instance.state, of: instance)
    }

    func resume() async {
        let epoch = self.epoch
        guard let instance = await instance(for: epoch) else { return }
        instance.resume()
        show(instance.state, of: instance)
    }

    /// The instance of the account `epoch` names, once it exists; nil when the account changed meanwhile.
    private func instance(for epoch: Int) async -> PhotoIndexInstance? {
        guard self.epoch == epoch else { return nil }
        let instance = await chain?.value
        return self.epoch == epoch ? instance : nil
    }

    /// Turns search on: asks for Photos access, then downloads the models once and indexes on this iPhone.
    func enable() async {
        let epoch = self.epoch
        guard let instance = await instance(for: epoch) else { return }
        await instance.enable()
        // The Photos prompt or the download may outlast the account it was started for.
        guard self.epoch == epoch else { return }
        isEnabled = instance.isEnabled; show(instance.state, of: instance)
    }

    /// The person allows cellular data for the photo models: saved for this account, and the download goes on
    /// from the bytes it has.
    func allowCellular() async {
        var new = options
        new.cellular = true
        await setOptions(new)
        await enable()
    }

    /// Turns search off. The index stays until the account's data is removed.
    func disable() async {
        let epoch = self.epoch
        guard let instance = await instance(for: epoch) else { return }
        generation += 1
        instance.disable()
        isEnabled = false; show(instance.state, of: instance)
    }

    /// Saves the person's choices for this account and applies them; with search on, indexing follows them at once.
    /// Runs on the lifecycle chain, so it never writes into an account's folder that is being removed.
    func setOptions(_ new: MyPhotosOptions) async {
        let epoch = self.epoch
        guard new != options, account != nil else { return }
        generation += 1
        recentlyIndexed = []
        options = new
        let previous = chain
        chain = Task { [weak self] in
            let instance = await previous?.value
            guard let self, self.epoch == epoch, let instance, let account = self.account else { return instance }
            let storage = self.storage(scope: account.scope)
            try? FileManager.default.createDirectory(at: storage.root, withIntermediateDirectories: true)
            try? JSONEncoder().encode(new).write(to: storage.optionsFile, options: .atomic)
            instance.configure(new.index)
            // The instance may have been made after this call, with the options on disk then.
            self.options = new
            return instance
        }
        _ = await chain?.value
    }

    /// Follows changes of the photo library and of the access to it while Photo Recap is open. Registers only when
    /// the app may already read photos, so it never asks.
    func observeLibrary() {
        guard libraryObserver == nil, [.authorized, .limited].contains(PHPhotoLibrary.authorizationStatus(for: .readWrite)) else { return }
        libraryObserver = LibraryObserver { [weak self] in Task { @MainActor in self?.libraryChanged() } }
    }

    /// The library or the access to it may have changed: screens read again.
    func libraryChanged() { libraryVersion += 1 }

    /// The app became active: continue a run the person started. A run that failed for the connection or the
    /// server is tried again, because that may be over now (Wi‑Fi is back, the server answers); it asks for
    /// nothing, and on a connection that is still not allowed it stops at once without using data.
    func continueIfNeeded() async {
        let epoch = self.epoch
        guard let instance = await instance(for: epoch) else { return }
        if case .failed = state, isEnabled, let kind = failure?.kind, [.cellularNotAllowed, .offline, .network, .server].contains(kind) {
            await instance.enable()
            guard self.epoch == epoch else { return }
            isEnabled = instance.isEnabled; show(instance.state, of: instance)
            return
        }
        instance.continueIfNeeded()
    }

    /// The local search; works offline on an existing index, also without the server. Throws
    /// `CancellationError` when the account changed or search was turned off while it read.
    func search(_ query: String, people: [Int] = [], limit: Int = 300) async throws -> [String] {
        try await searchPage(query, people: people, limit: limit).matches.map(\.id)
    }

    /// One page of the local search: the matches with why each matched, how many there are in all, and how
    /// search read the query.
    func searchPage(_ query: String, people: [Int] = [], limit: Int = 60, offset: Int = 0) async throws -> PhotoSearchPage {
        try await read { try await $0.page(matching: query, people: people, limit: limit, offset: offset) }
    }

    /// What the person does, strongest first; empty until visits with activities are indexed.
    func interests() async throws -> [Interest] {
        try await read { try await $0.interestGroups() }
    }

    /// The groups of the person's life with the photos behind each (photo-life D-30).
    func lifeSummary(samples: Int = 24) async throws -> LifeSummary {
        try await read { try await $0.lifeSummary(samples: samples) }
    }

    /// Reads the local SDK details directly, without running a cloud tool or sending its result anywhere.
    func readingPhoto(_ id: String) async throws -> PhotoRecapReading? {
        let data = try await read { try await $0.toolResult(AgentToolName.getDetails.rawValue, arguments: ["asset_ids": [id]], timeZone: .current) }
        return PhotoRecapReading.parse(data, id: id)
    }

    /// The photos a photo link may open for these tool calls of one turn: only identifiers this iPhone returned
    /// to those calls, for this account, in this run of the app.
    func photos(returnedTo toolCalls: some Sequence<String>, among ids: [String]) -> [String] {
        let returned = toolCalls.reduce(into: Set<String>()) { $0.formUnion(toolPhotos[$1] ?? []) }
        return ids.filter(returned.contains)
    }

    /// The people grouped on this iPhone; empty unless the person turned grouping on.
    func people() async throws -> [Person] {
        guard options.people else { return [] }
        return try await read { try await $0.peopleGroups() }
    }

    func facets(limit: Int = 12) async throws -> [Facet] {
        try await read { try await $0.topFacets(limit: limit) }
    }

    private func read<Value: Sendable>(_ body: @Sendable (PhotoIndexInstance) async throws -> Value) async throws -> Value {
        let epoch = self.epoch, generation = self.generation
        guard let instance = await instance(for: epoch), self.generation == generation, instance.isEnabled else { throw CancellationError() }
        let value: Value
        do { value = try await body(instance) } catch {
            // An error of a read that outlived its account or search being on is not this screen's either.
            guard self.epoch == epoch, self.generation == generation else { throw CancellationError() }
            throw error
        }
        guard self.epoch == epoch, self.generation == generation, instance.isEnabled else { throw CancellationError() }
        return value
    }

    enum ToolOutcome: Equatable {
        case result(Data)
        /// Nothing of the photos goes out; the reason is the tool's error.
        case refused(String)
        /// The account changed: the call belongs to nobody here.
        case cancelled
    }

    /// Runs a photo tool for the personal agent. The result leaves only when, after the tool ran, the account is
    /// the same, search is still on and AI consent still holds: a late result after turning off is never sent.
    func runTool(_ name: String, arguments: [String: Any], timeZone: TimeZone, toolCallID: String? = nil, consent: @MainActor () -> Bool) async -> ToolOutcome {
        let epoch = self.epoch, generation = self.generation
        guard consent() else { return .refused("ai_consent_required") }
        guard let instance = await instance(for: epoch) else { return .cancelled }
        guard self.generation == generation, instance.isEnabled else { return .refused("photos_off") }
        let box = UncheckedArguments(arguments)
        let outcome: ToolOutcome
        do { outcome = .result(try await instance.toolResult(name, arguments: box.value, timeZone: timeZone)) }
        catch PhotoIntelligenceError.photoAccessDenied { outcome = .refused("photo_access_denied") }
        catch PhotoIntelligenceError.networkNotPermitted { outcome = .refused("photos_off") }
        catch { outcome = .refused("photos_unavailable") }
        guard self.epoch == epoch else { return .cancelled }
        guard self.generation == generation, instance.isEnabled else { return .refused("photos_off") }
        guard consent() else { return .refused("ai_consent_required") }
        // What leaves is what a photo link of this turn may open here, and nothing else.
        if case .result(let data) = outcome, let toolCallID {
            if toolPhotos.count >= 200 { toolPhotos.removeAll() }
            toolPhotos[toolCallID] = PhotoToolResult.assetIDs(in: data)
        }
        return outcome
    }
}

/// The photo identifiers a tool result names (photo-life PROTOCOL.md §5: `asset_id`, `asset_ids`, `sample_asset_ids`).
enum PhotoToolResult {
    static func assetIDs(in result: Data) -> Set<String> {
        var ids = Set<String>()
        func walk(_ value: Any, key: String?) {
            if let object = value as? [String: Any] { for (name, child) in object { walk(child, key: name) } }
            else if let list = value as? [Any] { for child in list { walk(child, key: key) } }
            else if let text = value as? String, let key, key == "asset_id" || key == "asset_ids" || key == "sample_asset_ids" { ids.insert(text) }
        }
        if let json = try? JSONSerialization.jsonObject(with: result) { walk(json, key: nil) }
        return ids
    }
}

/// One page of the local search, as the screen shows it.
struct PhotoSearchPage: Equatable, Sendable {
    struct Match: Equatable, Identifiable, Sendable {
        let id: String
        /// Why it matched, in words; nil when the query had only filters.
        let reason: String?
        /// Other shots of the same moment, folded behind this one.
        let duplicates: Int
    }
    var matches: [Match]
    /// Every match, before the page was cut.
    var total: Int
    /// How search read the query ("Tokyo · March 2026 · videos"); nil when it read no filter.
    var reading: String?

    init(matches: [Match] = [], total: Int = 0, reading: String? = nil) { self.matches = matches; self.total = total; self.reading = reading }

    init(_ response: SearchResponse) {
        matches = response.results.map { result in
            let reason: String?
            if let text = result.matchedText, !text.isEmpty { reason = String(localized: "Text in the photo: “\(String(describing: text.prefix(60)))”") }
            else if result.relevance != nil, let label = result.labels.first { reason = String(localized: "Shows \(String(describing: label.lowercased()))") }
            else if result.relevance != nil { reason = String(localized: "Looks like “\(response.plan.visualText)”") }
            else { reason = nil }
            return Match(id: result.assetID, reason: reason, duplicates: result.duplicates.count)
        }
        total = response.totalCount
        let plan = response.plan
        var read: [String] = plan.placeNames
        if let missing = plan.unknownPlace { read.append(String(localized: "no photos in \(missing)")) }
        read += plan.dayRanges.prefix(2).map { $0.label.isEmpty ? ($0.start == $0.end ? $0.start : String(localized: "\($0.start) to \($0.end)")) : $0.label }
        read += plan.includeKinds.map { $0 == .photo ? "photos" : $0 == .video ? "videos" : "screenshots" }.sorted()
        if plan.favoritesOnly { read.append("favorites") }
        if plan.selfie == true { read.append("selfies") }
        if plan.groupOfPeople { read.append(String(localized: "with people")) }
        reading = read.isEmpty ? nil : read.joined(separator: " · ")
    }
}

/// JSON arguments handed to the package's tool runner, which copies them before it reads.
private struct UncheckedArguments: @unchecked Sendable {
    let value: [String: Any]
    init(_ value: [String: Any]) { self.value = value }
}

/// PhotoKit's change notices for Photo Recap; unregisters when released.
private final class LibraryObserver: NSObject, PHPhotoLibraryChangeObserver, @unchecked Sendable {
    private let changed: @Sendable () -> Void
    init(_ changed: @escaping @Sendable () -> Void) {
        self.changed = changed
        super.init()
        PHPhotoLibrary.shared().register(self)
    }
    deinit { PHPhotoLibrary.shared().unregisterChangeObserver(self) }
    func photoLibraryDidChange(_ changeInstance: PHChange) { changed() }
}

/// The personal agent's photo tools (server/src/tools/photo-device-tools.ts): each Impo name runs one of the
/// package's nine tools (photo-life PROTOCOL.md §5) on this iPhone. Read-only, personal owners only, and volatile:
/// a result is never kept to send later, so it always reflects the Photos access of the moment it is sent.
enum PhotoDeviceTools {
    static let tools: [String: AgentToolName] = [
        "impo_photos_find_places": .findPlaces, "impo_photos_find_labels": .findLabels, "impo_photos_list_visits": .listVisits,
        "impo_photos_timeline": .timeline, "impo_photos_search": .searchPhotos, "impo_photos_score": .scorePhotos,
        "impo_photos_search_screenshots": .searchScreenshots, "impo_photos_count": .count, "impo_photos_get_details": .getDetails,
    ]
    static var names: [String] { tools.keys.sorted() }
    static func tool(_ name: String) -> AgentToolName? { tools[name] }

    /// The invocation is for the person's own chat: its owner is their personal owner (profile `accountId`). Unknown
    /// either way is not.
    static func isPersonal(owner: String?, accountID: String?) -> Bool {
        guard let owner, let accountID, !owner.isEmpty else { return false }
        return owner.lowercased() == accountID.lowercased()
    }
}
