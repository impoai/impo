import Foundation
import InstantClient
import Photos
import PhotoIntelligence

/// What this iPhone remembers about its own evidence source, per account, kept with the account's photo data and
/// removed with it (contracts/photo-life.md, Incremental rules).
struct PhotoLifeLocalState: Codable, Equatable, Sendable {
    struct OpenCommand: Codable, Equatable, Sendable { var id: String; var expectedEpoch: Int }
    /// The person turned the profile on, on this iPhone. False the moment they turn it off, online or not.
    var profileOn = false
    /// This iPhone's source on the server, once known: statements that cite it are judged here too.
    var sourceID: String?
    /// The epoch and the sequence this iPhone last knew for its source.
    var epoch = 0
    var sequence = 0
    var uploadedRevision: String?
    /// The indexed count of the last upload, for the doubling rule during a long run.
    var uploadedIndexed: Int?
    /// An open that was sent and not answered yet: its retry is the same command.
    var openCommand: OpenCommand?
    /// A withdrawal of this iPhone's source the server has not acknowledged yet.
    var withdrawEpoch: Int?
    /// Delete profile for every device, not acknowledged yet: each source with the epoch it was seen in. Sent again
    /// as it is, so it never erases what was turned on after the person asked.
    var eraseEpochs: [String: Int]?

    var hasPendingWithdrawal: Bool { withdrawEpoch != nil || eraseEpochs != nil }
}

struct PhotoLifeSignOutWithdrawal: Codable, Equatable {
    let deviceID: String?
    let epoch: Int?
    let eraseEpochs: [String: Int]?

    func send(using client: InstantClient) async {
        if let eraseEpochs { _ = try? await client.erasePhotoLife(epochs: eraseEpochs) }
        if let deviceID, let epoch { _ = try? await client.withdrawPhotoLifeSource(deviceID: deviceID, epoch: epoch) }
    }
}

/// The server's side of photo life, always in the person's own space; tests give a fake.
protocol PhotoLifeTransport: Sendable {
    func view() async throws -> PhotoLife
    func open(deviceID: String, expectedEpoch: Int, commandID: String) async throws -> PhotoLifeSourceResult
    func put(deviceID: String, _ evidence: PhotoLifeEvidence) async throws -> PhotoLifeSourceResult
    func withdraw(deviceID: String, epoch: Int) async throws -> PhotoLife
    /// Withdraws each named source that is still open in the epoch given.
    func erase(_ epochs: [String: Int]) async throws -> PhotoLife
    func requestProfile() async throws -> PhotoLife
    /// Sends a question to the person's own Main Chat with this iPhone attached and follows the answer.
    func ask(_ question: String, deviceID: String) -> AsyncThrowingStream<PhotoLifeAnswerUpdate, Error>
    func ask(_ command: PhotoQuestionCommand) -> AsyncThrowingStream<PhotoLifeAnswerUpdate, Error>
}

struct PhotoQuestionCommand: Codable, Sendable {
    let scope: String
    let id: String
    let text: String
    let deviceID: String
    let context: MessageClientContext
    var delivery: OutgoingDelivery
    var receipt: MessageReceipt?
}
extension PhotoLifeTransport {
    func ask(_ command: PhotoQuestionCommand) -> AsyncThrowingStream<PhotoLifeAnswerUpdate, Error> { ask(command.text, deviceID: command.deviceID) }
}

/// The answer so far, and the tool calls of its turn.
struct PhotoLifeAnswerUpdate: Equatable, Sendable {
    var text: String
    var toolCalls: Set<String>
    var toolsRunning: Bool
    /// The Main Chat command was accepted; navigation waits for this instead of assuming HTTP will succeed.
    var sent = false
    var receipt: MessageReceipt?
}

/// The real server. Every call acts in Personal, whatever context the app shows (contracts/photo-life.md).
struct LivePhotoLifeTransport: PhotoLifeTransport {
    let client: InstantClient
    func view() async throws -> PhotoLife { try await client.photoLife() }
    func open(deviceID: String, expectedEpoch: Int, commandID: String) async throws -> PhotoLifeSourceResult {
        try await client.openPhotoLifeSource(deviceID: deviceID, expectedEpoch: expectedEpoch, commandID: commandID)
    }
    func put(deviceID: String, _ evidence: PhotoLifeEvidence) async throws -> PhotoLifeSourceResult { try await client.putPhotoLifeEvidence(deviceID: deviceID, evidence) }
    func withdraw(deviceID: String, epoch: Int) async throws -> PhotoLife { try await client.withdrawPhotoLifeSource(deviceID: deviceID, epoch: epoch) }
    func erase(_ epochs: [String: Int]) async throws -> PhotoLife { try await client.erasePhotoLife(epochs: epochs) }
    func requestProfile() async throws -> PhotoLife { try await client.requestPhotoLifeProfile() }
    func ask(_ question: String, deviceID: String) -> AsyncThrowingStream<PhotoLifeAnswerUpdate, Error> {
        let id = "photos-ask:" + UUID().uuidString.lowercased()
        return ask(PhotoQuestionCommand(scope: "personal/photos", id: id, text: question, deviceID: deviceID, context: .current(),
            delivery: OutgoingDelivery(scope: "personal/photos", clientId: id, text: question)))
    }
    func ask(_ command: PhotoQuestionCommand) -> AsyncThrowingStream<PhotoLifeAnswerUpdate, Error> {
        let personal = client.owner(nil)
        return AsyncThrowingStream { continuation in
            let task = Task {
                do {
                    // The prefix says where the question was asked: it is not setting up Impo (server, `photoAskMessagePrefix`).
                    let receipt = if let saved = command.receipt { saved } else { try await personal.sendMessage(clientMessageId: command.id, text: command.text, deviceId: command.deviceID, clientContext: command.context) }
                    continuation.yield(PhotoLifeAnswerUpdate(text: "", toolCalls: [], toolsRunning: false, sent: true, receipt: receipt))
                    for try await state in personal.stream(submissionId: receipt.submissionId) {
                        continuation.yield(PhotoLifeAnswerUpdate(text: state.text, toolCalls: Set(state.tools.keys), toolsRunning: state.tools.values.contains { $0.output == nil && $0.error == nil }))
                    }
                    continuation.finish()
                } catch { continuation.finish(throwing: error) }
            }
            continuation.onTermination = { _ in task.cancel() }
        }
    }
}

/// What the model needs from the app; tests give fakes.
struct PhotoLifeServices {
    /// Nil while nobody is signed in or the app is offline by choice.
    var transport: @MainActor () -> (any PhotoLifeTransport)?
    var deviceID: @MainActor () -> String?
    /// The person's AI consent as the app knows it; nil while the account's profile was not read yet.
    var aiConsent: @MainActor () -> Bool?
    /// Reads again what the app does not know yet: the account's profile, and starts this iPhone's registration.
    var prepare: @MainActor () async -> Void = {}
    var saveQuestion: @MainActor (URL, Data) throws -> Void = { url, data in try data.write(to: url, options: .atomic) }
}

/// Why a question or the profile cannot start now, in the person's words. Nothing is refused silently.
enum PhotoLifeBlock: Equatable {
    case noAccount, consentUnknown, consentMissing, notConnected
    func text(device: String) -> String {
        switch self {
        case .consentUnknown: String(localized: "Couldn't check your account yet. Check your connection and try again.")
        case .consentMissing: String(localized: "Allow AI processing in Settings > Privacy & AI data first.")
        case .noAccount: String(localized: "Impo isn't connected to your account right now. Try again in a moment.")
        case .notConnected: String(localized: "This \(device) isn't connected to Impo yet. Try again in a moment.")
        }
    }
}

/// The person's photo life on this iPhone (contracts/photo-life.md): what the index shows, the evidence it sends
/// with AI consent, and the profile the server keeps.
///
/// Four rules hold with or without a connection:
/// 1. **Off is off at once.** Turning the profile off, Delete profile, search off and Photos access gone change
///    the local state in the same call: nothing more is computed for sending, an upload under way does not go out
///    after it, and every statement that rests on a source being withdrawn leaves the screen. Only the network
///    withdrawal waits in line, and is kept until the server took it.
/// 2. **What is shown follows this iPhone's evidence of now.** The evidence is computed from the index on its own
///    lane, never behind a network call, and kept on the iPhone. A statement that cites another version of an
///    item, or an item of a source that is off here, is not shown.
/// 3. **A change that may take photos away suspends first.** When the library or the access to it changed, nothing
///    that rests on this iPhone's evidence is shown until the evidence was computed again under the access of now.
/// 4. **Every late answer is for one sign-in and one intent.** Each step carries the number of the sign-in it
///    started in (`session`), which no later sign-in shares, also of the same account, and writes only while that
///    is current and the profile is still on.
@MainActor @Observable
final class PhotoLifeModel {
    enum Phase: Equatable { case idle, working, failed(String) }
    /// What waits for a connection.
    enum Pending: Equatable {
        case upload, withdrawal, consent
        func text(device: String) -> String {
            switch self {
            case .upload: String(localized: "Your profile updates when this \(device) is online.")
            case .withdrawal: String(localized: "Your profile is hidden here and will be deleted from Impo when this \(device) is online.")
            case .consent: String(localized: "Allow AI processing to update your profile.")
            }
        }
    }

    /// The server's view; nil until it was read once.
    private(set) var view: PhotoLife?
    /// The groups of the person's life in the index of now, for the screen.
    private(set) var summary: LifeSummary?
    /// The evidence this iPhone last computed: what it sends, and the photos behind each item. Kept on the iPhone.
    private(set) var evidence: PhotoLifeLocalEvidence?
    /// The library or the access to it changed and the evidence was not computed again yet (rule 3).
    private(set) var suspended = false
    private(set) var local = PhotoLifeLocalState()
    private(set) var phase: Phase = .idle
    private(set) var pending: Pending?

    private let index: MyPhotosIndex
    private let services: PhotoLifeServices
    let device: String
    private var scope: String?
    /// Goes up with every account change, also back to an account that was here before.
    private var session = 0
    private var stateFile: URL?
    private var evidenceFile: URL?
    /// Network steps, one after the other.
    private var network: Task<Void, Never>?
    /// Reads of the index, one after the other; never behind the network.
    private var reads: Task<Void, Never>?

    init(index: MyPhotosIndex, services: PhotoLifeServices, device: String = PhotoRecapPresentation.currentDevice) {
        self.index = index
        self.services = services
        self.device = device
    }

    /// The signed-in account's state; another account's view, evidence and photos are dropped first.
    func use(_ account: MyPhotosIndex.Account?) {
        guard account?.scope != scope else { return }
        scope = account?.scope
        session += 1
        asking?.cancel()
        retry?.cancel(); retry = nil
        view = nil; summary = nil; evidence = nil; suspended = false; phase = .idle; pending = nil; asked = nil; checking = false
        let root = account.map { index.storage(scope: $0.scope).root }
        stateFile = root?.appendingPathComponent("impo-life.json")
        evidenceFile = root?.appendingPathComponent("impo-life-evidence.json")
        questionCommand = nil; questionRecovery = nil
        restoreQuestion()
        local = stateFile.flatMap { try? Data(contentsOf: $0) }.flatMap { try? JSONDecoder().decode(PhotoLifeLocalState.self, from: $0) } ?? PhotoLifeLocalState()
        // An open whose answer never came belongs to the sign-in that sent it. Here the profile is off; when the
        // server did open the source, the next read finds it open with nothing behind it and withdraws it.
        local.openCommand = nil
        // The evidence of the last time, so that what is shown at launch is judged before anything is read anew.
        if local.profileOn { evidence = evidenceFile.flatMap { try? Data(contentsOf: $0) }.flatMap { try? JSONDecoder().decode(PhotoLifeLocalEvidence.self, from: $0) } }
        if local.hasPendingWithdrawal { pending = .withdrawal; retryWhilePending() }
    }

    private func save() {
        guard let stateFile else { return }
        try? FileManager.default.createDirectory(at: stateFile.deletingLastPathComponent(), withIntermediateDirectories: true)
        try? JSONEncoder().encode(local).write(to: stateFile, options: .atomic)
    }

    private func keep(_ next: PhotoLifeLocalEvidence?) {
        evidence = next
        guard let evidenceFile else { return }
        if let next, let data = try? JSONEncoder().encode(next) {
            try? FileManager.default.createDirectory(at: evidenceFile.deletingLastPathComponent(), withIntermediateDirectories: true)
            try? data.write(to: evidenceFile, options: [.atomic, .completeFileProtection])
        } else { try? FileManager.default.removeItem(at: evidenceFile) }
    }

    /// This iPhone's source in the server's view.
    var source: PhotoLife.Source? { view?.source(device: services.deviceID()) ?? view?.sources.first { $0.id == local.sourceID } }
    var profileOn: Bool { local.profileOn }
    /// This iPhone's source, also before the server was reached in this run of the app.
    private var sourceID: String? { source?.id ?? local.sourceID }
    /// The evidence statements are judged and opened by: none while the profile is off here or suspended.
    private var standing: PhotoLifeLocalEvidence? { local.profileOn && !suspended ? evidence : nil }

    /// The profile as this iPhone may show it: the server's visible statements, less those that rest on this
    /// iPhone's evidence when the profile is off here, suspended, or the evidence here is another version, and less
    /// those that rest on any source the person asked to delete.
    var statements: (summary: PhotoLife.Statement?, fields: [(key: String, title: String, statements: [PhotoLife.Statement])], hidden: Int) {
        guard let profile = view?.profile else { return (nil, [], 0) }
        var hidden = profile.hidden
        let sourceID = sourceID, mine = standing, erasing = Set(local.eraseEpochs.map { Array($0.keys) } ?? [])
        func kept(_ list: [PhotoLife.Statement]) -> [PhotoLife.Statement] {
            list.filter {
                let ok = !$0.evidence.contains { erasing.contains($0.source) } && PhotoLifeRules.stands($0, sourceID: sourceID, local: mine)
                if !ok { hidden += 1 }
                return ok
            }
        }
        let summary = profile.summary.flatMap { kept([$0]).first }
        let fields = PhotoLife.fields.compactMap { field -> (String, String, [PhotoLife.Statement])? in
            let list = kept(profile.fields[field.key] ?? [])
            return list.isEmpty ? nil : (field.key, field.title, list)
        }
        return (summary, fields, hidden)
    }

    /// The photos a statement may open here, and the text of its evidence for every reader.
    func photos(for statement: PhotoLife.Statement) -> [String] {
        PhotoLifeRules.photos(for: statement, sourceID: sourceID, local: standing)
    }
    func evidenceText(for statement: PhotoLife.Statement) -> [String] {
        statement.evidence.compactMap { view?.evidence[$0.source]?[$0.item]?.text }
    }

    private func alive(_ token: Int) -> Bool { session == token }

    /// What stands in the way of sending something to Impo's AI services now, or nil.
    var block: PhotoLifeBlock? {
        guard scope != nil else { return .noAccount }
        switch services.aiConsent() {
        case nil: return .consentUnknown
        case false?: return .consentMissing
        default: break
        }
        if services.transport() == nil { return .noAccount }
        return services.deviceID() == nil ? .notConnected : nil
    }

    /// The app is reading again what a question or the profile needs; shown, so that a tap never looks ignored.
    private(set) var checking = false
    /// How long a tap waits for this iPhone's registration, which a first visit to Photo Recap starts.
    static var registrationWait: UInt64 = 3_000_000_000

    /// Before a question or turning the profile on: when something they need is not known here yet (the account's profile
    /// after a launch without a connection, this iPhone's registration), reads it again and waits a moment for the
    /// registration. What still stands in the way afterwards is `block`, which the caller shows.
    func prepare() async {
        guard block != nil, !checking else { return }
        let token = session
        checking = true
        await services.prepare()
        var waited: UInt64 = 0
        while alive(token), block == .notConnected, waited < Self.registrationWait {
            try? await Task.sleep(nanoseconds: 50_000_000); waited += 50_000_000
        }
        if alive(token) { checking = false }
    }

    /// A network step: runs after the network steps queued before it, in the sign-in it was queued in.
    private func online(_ work: @escaping @MainActor (PhotoLifeModel, Int) async -> Void) {
        guard scope != nil else { return }
        let previous = network, token = session
        network = Task { [weak self] in
            await previous?.value
            guard let self, self.alive(token) else { return }
            await work(self, token)
        }
    }

    /// A read of the index: runs after the reads queued before it and never waits for the network.
    private func locally(_ work: @escaping @MainActor (PhotoLifeModel, Int) async -> Void) {
        guard scope != nil else { return }
        let previous = reads, token = session
        reads = Task { [weak self] in
            await previous?.value
            guard let self, self.alive(token) else { return }
            await work(self, token)
        }
    }

    /// Everything queued so far is done (tests, and callers that show the result).
    func settle() async {
        // A read may queue a network step and the reverse, so wait until neither lane moved.
        while true {
            let before = (reads, network)
            await before.0?.value; await before.1?.value
            if before.0 == reads, before.1 == network { return }
        }
    }


    /// Reads the server's view and brings this iPhone's state in line with it. What waits for the server (a
    /// withdrawal, Delete profile, newer evidence) goes out in the same step: whoever reaches the server sends it.
    func refresh() {
        online { model, token in
            await model.flushWithdrawals(token)
            await model.read(token)
            await model.send(token)
        }
    }

    /// While something waits for the server, it is sent again after 2, 4, 8 … 30 s until the server took it, the
    /// person signed out, or nothing waits any more. A command that waits is not data fetched on a timer: it is the
    /// person's own withdrawal or evidence, and it must not need another tap or a tab switch to go out.
    private var retry: Task<Void, Never>?
    /// One second, as nanoseconds; tests make it shorter.
    static var retryStep: UInt64 = 1_000_000_000
    private func retryWhilePending() {
        guard retry == nil, pending == .withdrawal || pending == .upload else { return }
        let token = session
        retry = Task { [weak self] in
            var delay: UInt64 = 2
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: delay * Self.retryStep)
                guard let self, self.alive(token), !Task.isCancelled else { return }
                guard self.pending == .withdrawal || self.pending == .upload else { break }
                self.online { model, token in await model.flushWithdrawals(token); await model.send(token) }
                await self.settle()
                delay = min(delay * 2, 30)
            }
            if let self, self.alive(token) { self.retry = nil; self.retryWhilePending() }
        }
    }

    private func read(_ token: Int) async {
        guard let client = services.transport() else { return }
        do {
            let next = try await client.view()
            guard alive(token) else { return }
            view = next
            reconcile()
            if case .failed = phase { phase = .idle }
        } catch {
            guard alive(token) else { return }
            if view == nil { phase = .failed(String(localized: "Couldn't load your profile. Check your connection.")) }
        }
    }

    /// The server is the record of the epoch. A source withdrawn elsewhere (Delete profile on another client) turns
    /// the profile off here until the person turns it on again; an open source this iPhone knows nothing about
    /// (its data here was removed) is withdrawn, because this iPhone no longer holds what stands behind it.
    private func reconcile() {
        guard let mine = view?.source(device: services.deviceID()) else { return }
        local.sourceID = mine.id
        if local.profileOn, !mine.isOpen || mine.epoch != local.epoch {
            stopContributing(withdraw: false)
            local.epoch = mine.epoch; local.sequence = max(local.sequence, mine.sequence)
        } else if !local.profileOn, local.openCommand == nil, !local.hasPendingWithdrawal, mine.isOpen {
            local.epoch = mine.epoch; local.withdrawEpoch = mine.epoch
            pending = .withdrawal
            online { model, token in await model.flushWithdrawals(token) }
        } else if !local.profileOn, local.openCommand == nil, !local.hasPendingWithdrawal {
            local.epoch = mine.epoch; local.sequence = max(local.sequence, mine.sequence)
        }
        save()
    }

    /// The groups the screen shows, from the index of now. Works offline and with the profile off.
    func loadSummary() {
        locally { model, token in
            guard model.index.isEnabled, model.index.state.isSearchable else { model.summary = nil; return }
            let next = try? await model.index.lifeSummary()
            guard model.alive(token), let next else { return }
            model.summary = next
        }
    }


    /// The person's own action: opens a new epoch for this iPhone, then sends the evidence of now. A withdrawal
    /// that still waits goes out first.
    func turnOn() {
        // The reason is shown, never a button that does nothing; the person can try again.
        if let block { phase = .failed(block.text(device: device)); return }
        phase = .working
        online { model, token in
            await model.flushWithdrawals(token)
            guard model.alive(token) else { return }
            guard !model.local.hasPendingWithdrawal else { model.phase = .failed(String(localized: "This \(model.device) is offline. Try again when it is connected.")); return }
            guard let client = model.services.transport(), let deviceID = model.services.deviceID() else { model.phase = .failed((model.block ?? .notConnected).text(device: model.device)); return }
            // At most two tries: the epoch may have moved since this iPhone last heard of it.
            for _ in 0..<2 {
                // The epoch this iPhone last heard of: from the server's view when it was read, or from the answer to the try before.
                let command = model.local.openCommand ?? .init(id: UUID().uuidString.lowercased(), expectedEpoch: model.local.epoch)
                model.local.openCommand = command
                model.save()
                do {
                    let result = try await client.open(deviceID: deviceID, expectedEpoch: command.expectedEpoch, commandID: command.id)
                    // Turned off, or another sign-in, while the open was under way: its answer opens nothing here.
                    guard model.alive(token), model.local.openCommand == command else { return }
                    model.local.openCommand = nil
                    if let source = result.source { model.local.sourceID = source.id; model.local.epoch = source.epoch; model.local.sequence = max(model.local.sequence, source.sequence) }
                    if result.outcome == "opened" {
                        model.local.profileOn = true; model.local.uploadedRevision = nil; model.local.uploadedIndexed = nil
                        model.suspended = true
                        model.save()
                        model.phase = .idle
                        if await model.compute(token, change: .runEnded) { await model.send(token) }
                        await model.read(token)
                        return
                    }
                    model.save()
                } catch {
                    guard model.alive(token) else { return }
                    // The command stays: the next try sends the same one.
                    model.phase = .failed(Self.message(error, device: model.device)); return
                }
            }
            model.phase = .failed(String(localized: "Couldn't turn the profile on. Try again."))
        }
    }

    /// Off at once, in this call: nothing more is sent for this iPhone's source, the evidence kept here is removed and
    /// every statement that rests on it leaves the screen. `withdraw` keeps the epoch to withdraw on the server.
    private func stopContributing(withdraw: Bool) {
        let wasOpen = local.profileOn || local.openCommand != nil
        local.profileOn = false; local.openCommand = nil; local.uploadedRevision = nil; local.uploadedIndexed = nil
        if withdraw, wasOpen, local.epoch > 0 || local.withdrawEpoch != nil { local.withdrawEpoch = local.withdrawEpoch ?? local.epoch }
        keep(nil)
        suspended = false
        if local.hasPendingWithdrawal { pending = .withdrawal } else if pending == .upload || pending == .consent { pending = nil }
        if phase == .working { phase = .idle }
        save()
        retryWhilePending()
    }

    /// Delete my profile, from this iPhone: off here at once; the server withdrawal waits in line and is kept until
    /// the server took it.
    func turnOff() {
        guard local.profileOn || local.openCommand != nil else { return }
        stopContributing(withdraw: true)
        online { model, token in await model.flushWithdrawals(token) }
    }

    /// Search was turned off, or Photos access was taken away: what this iPhone contributed is withdrawn.
    func indexUnavailable() { turnOff() }

    /// Delete profile for every device, as the person saw them: off here at once, every statement that rests on one
    /// of those sources leaves the screen at once, and each source is withdrawn in the epoch it was seen in. Kept
    /// until the server took it; a later repeat never touches what was turned on after.
    func eraseEverywhere() {
        var epochs = Dictionary(uniqueKeysWithValues: (view?.sources ?? []).filter(\.isOpen).map { ($0.id, $0.epoch) })
        if let id = sourceID, local.profileOn, epochs[id] == nil { epochs[id] = local.epoch }
        stopContributing(withdraw: true)
        if !epochs.isEmpty {
            local.eraseEpochs = (local.eraseEpochs ?? [:]).merging(epochs) { _, new in new }
            // This iPhone's own source is part of the erase when the server's view names it.
            if let id = sourceID, epochs[id] != nil { local.withdrawEpoch = nil }
            pending = .withdrawal
            save()
        }
        online { model, token in await model.flushWithdrawals(token) }
    }

    func signOutWithdrawal() -> PhotoLifeSignOutWithdrawal? {
        if local.profileOn || local.openCommand != nil { stopContributing(withdraw: true) }
        guard local.hasPendingWithdrawal else { return nil }
        return PhotoLifeSignOutWithdrawal(deviceID: services.deviceID(), epoch: local.withdrawEpoch, eraseEpochs: local.eraseEpochs)
    }

    /// Sends what waits: Delete profile for every device, then this iPhone's own withdrawal.
    private func flushWithdrawals(_ token: Int) async {
        guard local.hasPendingWithdrawal else { return }
        guard let client = services.transport() else { pending = .withdrawal; retryWhilePending(); return }
        do {
            if let epochs = local.eraseEpochs {
                let next = try await client.erase(epochs)
                guard alive(token) else { return }
                view = next
                // Only the request that was sent is done: one made meanwhile stays.
                if local.eraseEpochs == epochs { local.eraseEpochs = nil }
                save()
            }
            if let epoch = local.withdrawEpoch {
                guard let deviceID = services.deviceID() else { pending = .withdrawal; retryWhilePending(); return }
                let next = try await client.withdraw(deviceID: deviceID, epoch: epoch)
                guard alive(token) else { return }
                view = next
                if local.withdrawEpoch == epoch { local.withdrawEpoch = nil }
                save()
            }
            if let mine = view?.source(device: services.deviceID()), !local.profileOn, local.openCommand == nil { local.epoch = mine.epoch; local.sourceID = mine.id; save() }
            if !local.hasPendingWithdrawal, pending == .withdrawal { pending = nil }
        } catch {
            guard alive(token) else { return }
            pending = .withdrawal
            retryWhilePending()
        }
    }

    /// Update, Try again.
    func requestProfile() {
        online { model, token in
            guard let client = model.services.transport() else { return }
            do { let next = try await client.requestProfile(); if model.alive(token) { model.view = next } }
            catch { if model.alive(token) { model.phase = .failed(Self.message(error, device: model.device)) } }
        }
    }


    /// What changed in the index, and so when the evidence is computed again.
    enum Change { case runEnded, batch, library, foreground }

    /// The index changed. What waits for the server goes out. With the profile on, a change that may have taken
    /// photos away (the library, the access, a return to the app) suspends what rests on this iPhone's evidence
    /// at once; the evidence is then computed again from the index, on its own lane, and sent when it is new:
    /// when a run ended, when the indexed count doubled during a run, and at once after a narrowing.
    func indexChanged(_ change: Change) {
        if local.hasPendingWithdrawal { online { model, token in await model.flushWithdrawals(token) } }
        guard local.profileOn else { return }
        if change == .library || change == .foreground { suspended = true }
        locally { model, token in
            if await model.compute(token, change: change) { model.online { model, token in await model.send(token) } }
        }
    }

    /// Computes the evidence from the index of now, with no network. True when there is evidence to send. While it
    /// cannot be computed (no access, the index is not open yet), what rests on it stays suspended.
    private func compute(_ token: Int, change: Change) async -> Bool {
        guard local.profileOn else { return false }
        let running: Bool = { if case .indexing = index.state { return true }; if case .preparing = index.state { return true }; return false }()
        let indexed: Int = { switch index.state { case .indexing(let p), .preparing(let p): return p.completed; case .ready(let s), .unfinished(let s), .paused(let s): return s.indexedCount; default: return 0 } }()
        // Between the points of a long run nothing is computed again: the evidence that stands is the last one.
        if change == .batch, !PhotoLifeRules.uploadDue(indexed: indexed, lastUploaded: local.uploadedIndexed, running: running) { return false }
        guard index.isEnabled, index.state.isSearchable, let summary = try? await index.lifeSummary(), alive(token), local.profileOn else { return false }
        let next = PhotoLifeEvidenceBuilder.build(summary, scope: evidenceScope())
        self.summary = summary
        // During a run a library notice counts only when something was taken away; growth waits for its point.
        if change == .library, running, let before = evidence, !Self.narrowed(from: before, to: next) { suspended = false; return false }
        keep(next)
        suspended = false
        return true
    }

    /// Sends the evidence this iPhone holds when its revision is new.
    private func send(_ token: Int) async {
        // At most twice: the server may hold a higher sequence than this iPhone remembers.
        for _ in 0..<2 {
            guard alive(token), local.profileOn, !local.hasPendingWithdrawal, let next = evidence else { return }
            if next.revision == local.uploadedRevision { if pending == .upload || pending == .consent { pending = nil }; return }
            guard services.aiConsent() == true else { pending = .consent; return }
            guard let client = services.transport(), let deviceID = services.deviceID() else { pending = .upload; retryWhilePending(); return }
            let sequence = local.sequence + 1, epoch = local.epoch
            do {
                let result = try await client.put(deviceID: deviceID, PhotoLifeEvidence(epoch: epoch, sequence: sequence, revision: next.revision,
                    analysisVersion: next.analysisVersion, coverage: next.coverage, items: next.items))
                // Turned off, reopened or another sign-in while it was under way: the answer changes nothing here.
                guard alive(token), local.profileOn, local.epoch == epoch else { return }
                if let source = result.source { local.sourceID = source.id }
                switch result.outcome {
                case "stored", "unchanged":
                    local.sequence = sequence; local.uploadedRevision = next.revision; local.uploadedIndexed = next.coverage.indexed
                    if pending == .upload || pending == .consent { pending = nil }
                    save()
                    return
                case "stale_evidence":
                    // The watermark is higher than this iPhone remembers: send again, one above it.
                    local.sequence = result.source?.sequence ?? sequence
                    save()
                default:
                    // Withdrawn, or another epoch: the profile is off here until the person turns it on again.
                    stopContributing(withdraw: false)
                    if let source = result.source { local.epoch = source.epoch; local.sequence = max(local.sequence, source.sequence); save() }
                    return
                }
            } catch {
                guard alive(token) else { return }
                pending = (error as? InstantAPIError)?.code == "ai_consent_required" ? .consent : .upload
                retryWhilePending()
                return
            }
        }
    }

    private func evidenceScope() -> PhotoLifeEvidenceBuilder.Scope {
        let total: Int? = { switch index.state { case .indexing(let p), .preparing(let p): return p.total > 0 ? p.total : nil; case .ready(let s): return s.indexedCount; default: return nil } }()
        let complete: Bool = { if case .ready = index.state { return true }; return false }()
        return .init(allPhotos: index.options.allPhotos, chosen: index.options.range == .chosen, people: index.options.people, places: index.options.index.places, limitedAccess: MyPhotosAccess.isLimited(), complete: complete, total: total)
    }

    /// An item of the evidence before is gone, smaller, or stands on other photos now.
    static func narrowed(from before: PhotoLifeLocalEvidence, to after: PhotoLifeLocalEvidence) -> Bool {
        let now = Dictionary(uniqueKeysWithValues: after.items.map { ($0.id, $0) })
        return before.items.contains { old in
            guard let item = now[old.id] else { return true }
            return item.photos < old.photos || (item.photos == old.photos && item.hash != old.hash)
        }
    }

    private static func message(_ error: Error, device: String) -> String {
        switch (error as? InstantAPIError)?.code {
        case "ai_consent_required": String(localized: "Allow AI processing first.")
        case "no_evidence": String(localized: "There is nothing indexed to write a profile from yet.")
        case "device_not_found": String(localized: "This \(device) isn't registered yet. Try again in a moment.")
        default: String(localized: "Couldn't reach Impo. Try again.")
        }
    }


    /// One question about the person's life and its answer, with the photos this iPhone returned for it.
    struct Asked: Equatable {
        var question: String
        var sent = false
        var answer = ""
        var status: String?
        var working = true
        var failed: String?
        /// The agent's photo links, each with the photos of this turn that this iPhone may open.
        var photos: [Link] = []
        struct Link: Equatable, Identifiable { var id: Int; var label: String; var ids: [String] }
        /// An answer was written: only then is there one in the person's chat to point at. A question that was
        /// never sent, or one whose answer failed, has none.
        var answered: Bool { !working && failed == nil && !answer.isEmpty }
    }
    private(set) var asked: Asked?
    private var asking: Task<Void, Never>?
    private var questionCommand: PhotoQuestionCommand?
    private(set) var questionRecovery: String?
    private func restoreQuestion() {
        questionRecovery = nil
        guard let file = questionFile, FileManager.default.fileExists(atPath: file.path) else { return }
        guard let data = try? Data(contentsOf: file), var command = try? JSONDecoder().decode(PhotoQuestionCommand.self, from: data), command.scope == scope else {
            questionRecovery = OutgoingStoredJSON.recoveryMessage; return
        }
        if let receipt = command.receipt { command.delivery.apply(.receiptAccepted, receiptKey: receipt.submissionId, serverMessageId: receipt.messageId) }
        command.delivery.apply(.restored)
        if questionCommand?.receipt == nil { questionCommand = command }
        if asked == nil { asked = Asked(question: command.text, working: false) }
    }
    func reloadSavedQuestion() { restoreQuestion() }
    private var questionFile: URL? { stateFile?.deletingLastPathComponent().appendingPathComponent("impo-photo-question.json") }
    var outgoingMessage: ChatMessage? {
        guard let command = questionCommand, command.scope == scope else { return nil }
        var message = ChatMessage(id: command.id, role: "user", text: command.text, createdAt: ChatDayContext.parse(command.context.currentDate))
        message.delivery = command.delivery
        message.startsAgentTurn = true
        if let receipt = command.receipt { message.trace = MessageTrace(turnId: nil, submissionId: receipt.submissionId) }
        return message
    }
    private func saveQuestion(_ command: PhotoQuestionCommand) throws {
        guard let file = questionFile else { throw CancellationError() }
        if FileManager.default.fileExists(atPath: file.path) {
            guard let data = try? Data(contentsOf: file), let saved = try? JSONDecoder().decode(PhotoQuestionCommand.self, from: data), saved.scope == command.scope else {
                questionRecovery = OutgoingStoredJSON.recoveryMessage
                throw CocoaError(.fileReadCorruptFile)
            }
        }
        try FileManager.default.createDirectory(at: file.deletingLastPathComponent(), withIntermediateDirectories: true)
        try services.saveQuestion(file, JSONEncoder().encode(command))
        questionCommand = command
    }
    @discardableResult func retryAsk() -> Bool {
        guard let command = questionCommand, command.scope == scope, command.delivery.canRetry || command.receipt != nil else { return false }
        return startQuestion(command)
    }

    /// Sends the question to the person's own Main Chat (never a Family's) with this iPhone attached, so the agent
    /// can use the photo tools here, and follows the answer. A photo link opens only when the server named this
    /// iPhone as its source and this iPhone returned those photos to the tool calls of this very turn.
    ///
    /// True when the question was sent on its way. When it cannot start, the reason is shown under the question
    /// and the caller keeps the text, to send it again.
    @discardableResult func ask(_ raw: String) -> Bool {
        let question = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !question.isEmpty else { return false }
        restoreQuestion()
        guard questionRecovery == nil else { return false }
        if let pending = questionCommand, pending.receipt == nil { return false }
        if let block { asked = Asked(question: question, working: false, failed: block.text(device: device)); return false }
        guard let deviceID = services.deviceID(), let scope else { return false }
        let id = "photos-ask:" + UUID().uuidString.lowercased()
        let command = PhotoQuestionCommand(scope: scope, id: id, text: question, deviceID: deviceID, context: .current(),
            delivery: OutgoingDelivery(scope: scope, clientId: id, text: question))
        do { try saveQuestion(command) }
        catch { asked = Asked(question: question, working: false, failed: String(localized: "Couldn't save this message. Your draft is kept.")); return false }
        return startQuestion(command)
    }
    private func startQuestion(_ captured: PhotoQuestionCommand) -> Bool {
        guard captured.scope == scope, let client = services.transport() else { return false }
        asking?.cancel()
        var command = captured
        if command.receipt == nil { command.delivery.apply(.attemptStarted, attempt: command.delivery.attempt + 1) }
        do { try saveQuestion(command) } catch {
            questionCommand = command
            if command.receipt == nil {
                let attempt = command.delivery.attempt
                command.delivery.apply(.attemptFailed, attempt: attempt, code: "storage", retryable: true)
                questionCommand = command
                asked = Asked(question: command.text, working: false, failed: String(localized: "Couldn't save this attempt. Retry this message."))
                return true
            }
        }
        let question = command.text, deviceID = command.deviceID
        let token = session
        asked = Asked(question: question)
        asking = Task { [weak self] in
            do {
                var calls = Set<String>(), text = ""
                for try await update in client.ask(command) {
                    guard let self, self.alive(token), !Task.isCancelled else { return }
                    if let receipt = update.receipt {
                        command.receipt = receipt
                        ChatTraceLinks.record(scope: command.scope, messageID: receipt.messageId, submissionID: receipt.submissionId)
                        command.delivery.apply(.receiptAccepted, receiptKey: receipt.submissionId, serverMessageId: receipt.messageId)
                        self.questionCommand = command
                        try? self.saveQuestion(command)
                    }
                    self.asked?.sent = true
                    calls.formUnion(update.toolCalls); text = update.text
                    self.asked?.answer = PhotoLifeRules.withoutPhotoLinks(text)
                    self.asked?.status = update.toolsRunning ? String(localized: "Looking through your photos…") : nil
                }
                guard let self, self.alive(token), !Task.isCancelled else { return }
                let links = PhotoLifeRules.photoLinks(in: text).enumerated().compactMap { number, link -> Asked.Link? in
                    guard link.deviceID?.lowercased() == deviceID.lowercased() else { return nil }
                    let ids = self.index.photos(returnedTo: calls, among: link.ids)
                    return ids.isEmpty ? nil : Asked.Link(id: number, label: link.label, ids: ids)
                }
                self.asked?.photos = links; self.asked?.working = false; self.asked?.status = nil
            } catch {
                guard let self, self.alive(token), !Task.isCancelled else { return }
                let attempt = command.delivery.attempt
                command.delivery.apply(.attemptFailed, attempt: attempt, code: (error as? InstantAPIError)?.code ?? "unconfirmed", retryable: true)
                try? self.saveQuestion(command)
                self.asked?.working = false
                self.asked?.failed = (error as? InstantAPIError)?.code == "ai_consent_required" ? PhotoLifeBlock.consentMissing.text(device: self.device) : String(localized: "Couldn't get an answer. Check your connection and try again.")
            }
        }
        return true
    }

    func clearAsked() { asking?.cancel(); asked = nil }
}

/// The Photos access of now, read without asking.
enum MyPhotosAccess {
    static func isLimited() -> Bool { PHPhotoLibrary.authorizationStatus(for: .readWrite) == .limited }
}
