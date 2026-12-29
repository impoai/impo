import Foundation
import InstantClient
import Observation

struct MainChatSyncFreshness {
    private var lastSuccess: ContinuousClock.Instant?
    private var interruptedAt: ContinuousClock.Instant?

    func needsCatchUp(at now: ContinuousClock.Instant) -> Bool {
        guard interruptedAt == nil, let lastSuccess else { return true }
        return lastSuccess.duration(to: now) >= .seconds(300)
    }

    mutating func interrupted(at now: ContinuousClock.Instant) {
        interruptedAt = now
    }

    mutating func succeeded(startedAt: ContinuousClock.Instant, endedAt: ContinuousClock.Instant) {
        lastSuccess = endedAt
        if let interruptedAt, interruptedAt <= startedAt { self.interruptedAt = nil }
    }
}

@MainActor @Observable final class MainChatSyncEngine {
    private(set) var scope: String?
    private(set) var syncStartedAt: ContinuousClock.Instant?
    private(set) var catchUpStartedAt: ContinuousClock.Instant?
    var syncing: Bool { syncStartedAt != nil }
    private(set) var failure: (any Error)?
    private(set) var inventory: [MessageSyncSpace] = []
    private(set) var version: Int = 0
    private(set) var ready = false
    private(set) var unsupported = false
    private(set) var revision = 0
    @ObservationIgnored private(set) var database: MainChatDatabase?
    @ObservationIgnored private var freshness = MainChatSyncFreshness()
    @ObservationIgnored private var task: Task<Void, Never>?
    @ObservationIgnored private var run = UUID()
    @ObservationIgnored private var retired: [UUID: Task<Void, Never>] = [:]
    @ObservationIgnored private var followUp: (client: InstantClient, usage: Bool)?
    @ObservationIgnored private var generation = UUID()
    @ObservationIgnored private var accessRevision = 0
    @ObservationIgnored private var migrations: [String: Task<Void, Never>] = [:]
    @ObservationIgnored private var bodyRuns: [String: (id: UUID, task: Task<Void, Never>)] = [:]
    @ObservationIgnored private var legacyScopes: [String: String] = [:]
    @ObservationIgnored private var fileEpochs: [String: UUID] = [:]
    @ObservationIgnored private var revokedFileScopes = Set<String>()
    @ObservationIgnored private var sweptFiles = false
    @ObservationIgnored var didApply: (@MainActor (Set<String>) -> Void)?
    @ObservationIgnored var willApply: (@MainActor ([MessageSyncSpace]) -> Void)?
    @ObservationIgnored var scopeIsCurrent: (@MainActor () -> Bool)?

    func configure(scope: String?) {
        guard self.scope != scope || (scope != nil && database == nil) else { return }
        interrupt()
        stopBodyRetries()
        generation = UUID()
        for migration in migrations.values { migration.cancel() }
        migrations = [:]
        legacyScopes = [:]
        fileEpochs = [:]
        revokedFileScopes = []
        sweptFiles = false
        freshness = MainChatSyncFreshness()
        failure = nil
        inventory = []
        version = 0
        ready = false
        unsupported = false
        revision += 1
        database = nil
        self.scope = scope
        guard let scope else { return }
        do {
            let opened = try MainChatDatabase(scope: scope)
            inventory = try opened.inventory()
            let checkpoint = try opened.checkpoint()
            version = checkpoint.version
            ready = checkpoint.ready
            database = opened
            purgeDeliveredFiles()
        } catch { failure = error }
    }

    func signOut() {
        configure(scope: nil)
        MainChatDatabase.removeAll()
        DeliveredFileCache.clear()
    }

    func drain() async {
        interrupt()
        stopBodyRetries()
        while let pending = retired.values.first { await pending.value }
    }

    func stopBodyRetries() {
        for owner in Array(bodyRuns.keys) { stopBodyRetry(owner: owner) }
    }

    private func stopBodyRetry(owner: String) {
        guard let previous = bodyRuns.removeValue(forKey: owner) else { return }
        previous.task.cancel()
        retired[previous.id] = Task { [weak self] in
            await previous.task.value
            self?.retired.removeValue(forKey: previous.id)
        }
    }

    func interrupt() {
        followUp = nil
        guard let task else { return }
        let previous = run
        run = UUID()
        task.cancel()
        self.task = nil
        syncStartedAt = nil
        catchUpStartedAt = nil
        retired[previous] = Task { [weak self] in
            await task.value
            self?.retired.removeValue(forKey: previous)
        }
    }

    func noteOffline() {
        freshness.interrupted(at: .now)
    }

    func migrate(owner: String, legacyScope: String, seed: Bool = false) {
        guard let database, migrations[owner] == nil, !unsupported else { return }
        legacyScopes[owner] = legacyScope
        let source = ConversationStore(scope: legacyScope, createIfMissing: false)
        if let scope { source.markMainChat(account: scope) }
        guard let conversation = source.conversationId else { return }
        if (try? database.imported(owner: owner, conversation: conversation)) == true {
            removeMigratedFiles()
            return
        }
        if seed, !ready, let snapshot = try? source.mainChatSnapshot(limit: 50) {
            try? database.importHistory(owner: owner, conversation: snapshot.conversation, rows: snapshot.rows, gap: snapshot.gap, complete: false)
            revision += 1
        }
        let identity = generation
        migrations[owner] = Task { [weak self] in
            let snapshot = await Task.detached(priority: .utility) {
                try? ConversationStore(scope: legacyScope, createIfMissing: false).mainChatSnapshot()
            }.value
            guard let self, self.generation == identity, !Task.isCancelled else { return }
            migrations[owner] = nil
            guard let snapshot, (!ready && inventory.isEmpty) || inventory.contains(where: { $0.ownerId == owner && $0.conversationId == snapshot.conversation }) else { return }
            do {
                try database.importHistory(owner: owner, conversation: snapshot.conversation, rows: snapshot.rows, gap: snapshot.gap, complete: true)
                revision += 1
                removeMigratedFiles()
                didApply?([owner])
            } catch { failure = error }
        }
    }

    func revoke(owner: String, legacyScope: String) {
        accessRevision += 1
        stopBodyRetry(owner: owner)
        migrations.removeValue(forKey: owner)?.cancel()
        legacyScopes[owner] = nil
        fileEpochs[owner] = UUID()
        revokedFileScopes.insert(owner)
        do {
            if let database { try database.revoke(owner: owner); purgeDeliveredFiles() }
            else { try FileManager.default.removeItem(at: DeliveredFileCache.folder(legacyScope)) }
        } catch { try? FileManager.default.removeItem(at: DeliveredFileCache.folder(legacyScope)) }
        inventory.removeAll { $0.ownerId == owner }
        try? ConversationStore(scope: legacyScope, createIfMissing: false).removeMainChatHistory()
        revision += 1
    }

    func fileEpoch(owner: String) -> UUID? { fileEpochs[owner] }

    func noteMessageDeletion(in space: MessageSyncSpace, id: String, sequence: Int) throws {
        guard let database, inventory.contains(where: { $0.ownerId == space.ownerId && $0.membershipId == space.membershipId
            && $0.conversationId == space.conversationId }) else { throw CancellationError() }
        try database.deleteMessage(owner: space.ownerId, scopeOwner: space.kind == "personal" ? "" : space.ownerId, id: id, sequence: sequence)
        purgeDeliveredFiles()
        revision += 1
        didApply?([space.ownerId])
    }

    func permitsDeliveredFile(owner: String, fileID: String) -> Bool {
        if revokedFileScopes.contains(owner) || (ready && !owner.isEmpty && !inventory.contains(where: { $0.ownerId == owner })) { return false }
        guard let database else { return true }
        return (try? database.permitsDeliveredFile(scopeOwner: owner, fileID: fileID)) == true
    }

    private func purgeDeliveredFiles() {
        guard let scope, let database else { return }
        DeliveredFileCache.processPurges(in: database, account: scope) { fileEpochs[$0] = UUID() }
    }

    private func removeMigratedFiles() {
        guard ready, let database else { return }
        for (owner, legacyScope) in legacyScopes {
            let store = ConversationStore(scope: legacyScope, createIfMissing: false)
            guard let conversation = store.conversationId, inventory.contains(where: { $0.ownerId == owner && $0.conversationId == conversation }),
                  (try? database.imported(owner: owner, conversation: conversation)) == true else { continue }
            try? store.removeMainChatHistory()
        }
    }

    @discardableResult
    func synchronize(using client: InstantClient, usage: Bool = false, followUpIfRunning: Bool = false) -> Task<Void, Never>? {
        guard let database, !unsupported else { return nil }
        scheduleBodyRetries(using: client, database: database)
        if let task {
            if followUpIfRunning { followUp = (client, usage) }
            return task
        }
        let generation = generation
        let run = run
        syncStartedAt = .now
        failure = nil
        let operation = Task { @MainActor [weak self] in
            guard let self else { return }
            defer {
                if self.run == run {
                    self.task = nil
                    self.syncStartedAt = nil
                    self.catchUpStartedAt = nil
                }
            }
            var next: (client: InstantClient, usage: Bool)? = (client, usage)
            while let request = next, self.run == run, !Task.isCancelled {
                self.followUp = nil
                let startedAt = ContinuousClock.now
                self.catchUpStartedAt = self.freshness.needsCatchUp(at: startedAt) ? startedAt : nil
                do {
                    try await self.pull(using: request.client, database: database, generation: generation, usage: request.usage)
                    guard self.run == run, !Task.isCancelled else { break }
                    self.freshness.succeeded(startedAt: startedAt, endedAt: .now)
                } catch is CancellationError {
                    break
                } catch {
                    if self.run == run, !Task.isCancelled {
                        self.failure = error
                        self.freshness.interrupted(at: .now)
                        let apiError = error as? InstantAPIError
                        if !self.ready, apiError?.statusCode == 404 || apiError?.code == "session_required" || (error as? InstantClientError).map({
                            if case .unexpectedHTTPStatus(404) = $0 { return true }
                            return false
                        }) == true { self.unsupported = true; break }
                    }
                }
                next = self.followUp
            }
        }
        task = operation
        return operation
    }

    func fill(owner: String, gap: MessageSyncGap, using client: InstantClient, usage: Bool = false, after: Int? = nil) async throws {
        guard let database, let space = inventory.first(where: { $0.ownerId == owner }) else { throw InstantClientError.invalidResponse }
        let generation = generation
        var delays = [250, 1_000].makeIterator()
        let page: ConversationPage
        while true {
            do {
                if let after { page = try await client.conversation(afterSequence: after, limit: 50, usage: usage) }
                else { page = try await client.conversation(beforeSequence: gap.beforeSequence, limit: 50, usage: usage) }
                break
            } catch let error as InstantAPIError where error.statusCode == 503 && error.retryable {
                guard let delay = delays.next() else { throw error }
                try await Task.sleep(for: .milliseconds(delay))
            }
        }
        try Task.checkCancellation()
        guard self.generation == generation else { throw CancellationError() }
        guard page.conversationId == space.conversationId else { throw InstantClientError.invalidResponse }
        try database.fill(gap, page: page, owner: owner, membership: space.membershipId, after: after)
        scheduleBodyRetries(using: client.owner(nil), database: database)
        revision += 1
        didApply?([owner])
    }

    func refreshAuthors(owner: String, messages: [ConversationMessage], using client: InstantClient) async {
        guard let database, let space = inventory.first(where: { $0.ownerId == owner && $0.kind == "family" }) else { return }
        let sequences = messages.filter { $0.role == "user" && $0.author?.kind != "gadget" }.map(\.sequence)
        guard !sequences.isEmpty else { return }
        let generation = generation
        guard let page = try? await client.mainChatAuthors(sequences: sequences), self.generation == generation, !Task.isCancelled,
              page.conversationId == space.conversationId,
              (try? database.updateAuthors(page, owner: owner, membership: space.membershipId)) == true else { return }
        revision += 1
        didApply?([owner])
    }

    func recoverBodies(owner: String, after: Int, using client: InstantClient) async throws {
        guard let database, let space = inventory.first(where: { $0.ownerId == owner }) else { return }
        let generation = generation
        let page = try await client.conversation(afterSequence: after, limit: 50)
        try Task.checkCancellation()
        guard self.generation == generation else { throw CancellationError() }
        try database.recoverBodies(page, owner: owner, membership: space.membershipId)
        revision += 1
        didApply?([owner])
    }

    private func pull(using client: InstantClient, database: MainChatDatabase, generation: UUID, usage: Bool) async throws {
        var checkpoint = try database.checkpoint()
        var clearedContinuation = false
        var restarted = false
        while true {
            let accessRevision = accessRevision
            let page: MessageSyncPage
            do {
                page = try await requestPage(client, checkpoint: checkpoint, usage: usage)
            } catch let error as InstantAPIError where error.statusCode == 400 && error.code == "invalid_sync_cursor" {
                guard self.generation == generation, scopeIsCurrent?() != false else { throw CancellationError() }
                try Task.checkCancellation()
                if checkpoint.cursor != nil, !clearedContinuation {
                    try database.clearContinuation()
                    clearedContinuation = true
                } else if checkpoint.cursor == nil, checkpoint.version > 0, !restarted {
                    try database.restartFromZero()
                    version = 0
                    restarted = true
                    clearedContinuation = false
                } else { throw error }
                checkpoint = try database.checkpoint()
                continue
            }
            try Task.checkCancellation()
            guard self.generation == generation, scopeIsCurrent?() != false else { throw CancellationError() }
            if self.accessRevision != accessRevision { continue }
            guard page.version >= checkpoint.version, page.nextCursor == nil || page.nextCursor != checkpoint.cursor else {
                throw InstantClientError.invalidResponse
            }
            let previous = inventory
            willApply?(page.spaces)
            try database.apply(page)
            inventory = try database.inventory()
            revokedFileScopes.subtract(inventory.map(\.ownerId))
            purgeDeliveredFiles()
            for retired in previous where !inventory.contains(where: { $0.ownerId == retired.ownerId && $0.membershipId == retired.membershipId }) {
                stopBodyRetry(owner: retired.ownerId)
                migrations.removeValue(forKey: retired.ownerId)?.cancel()
                if let scope = legacyScopes.removeValue(forKey: retired.ownerId) {
                    try? ConversationStore(scope: scope, createIfMissing: false).removeMainChatHistory()
                }
            }
            checkpoint = try database.checkpoint()
            version = checkpoint.version
            ready = checkpoint.ready
            if checkpoint.cursor == nil, !sweptFiles, let scope {
                do {
                    try DeliveredFileCache.sweep(account: scope, keeping: inventory)
                    try ConversationStore.purgeKnownMainChats(account: scope, keeping: inventory.map {
                        scope + AppModel.ownerSuffix($0.kind == "personal" ? nil : $0.ownerId)
                    })
                    sweptFiles = true
                }
                catch { }
            }
            revision += 1
            failure = nil
            removeMigratedFiles()
            let changed = Set(previous.filter { !inventory.contains($0) }.map(\.ownerId))
                .union(inventory.filter { !previous.contains($0) }.map(\.ownerId))
                .union(page.changes.map(\.ownerId))
            didApply?(changed)
            scheduleBodyRetries(using: client, database: database)
            if checkpoint.cursor == nil { return }
        }
    }

    private func scheduleBodyRetries(using client: InstantClient, database: MainChatDatabase) {
        for space in inventory where bodyRuns[space.ownerId] == nil && (try? database.nextBodyRetry(owner: space.ownerId)) != nil {
            let id = UUID()
            let scoped = client.owner(space.kind == "personal" ? nil : space.ownerId)
            bodyRuns[space.ownerId] = (id, Task { [weak self] in
                guard let self else { return }
                defer {
                    if self.bodyRuns[space.ownerId]?.id == id { self.bodyRuns[space.ownerId] = nil }
                }
                do {
                    try await self.retryBodies(using: scoped, database: database, space: space)
                } catch { }
            })
        }
    }

    private func retryBodies(using client: InstantClient, database: MainChatDatabase, space: MessageSyncSpace) async throws {
        let generation = generation
        while let candidate = try database.nextBodyRetry(owner: space.ownerId), !Task.isCancelled {
            try await Task.sleep(for: .seconds(max(0.5, candidate.due.timeIntervalSinceNow)))
            guard self.generation == generation, scopeIsCurrent?() != false,
                  inventory.contains(where: { $0.ownerId == space.ownerId && $0.conversationId == space.conversationId && $0.membershipId == space.membershipId }) else { return }
            guard let retry = try database.nextBodyRetry(owner: space.ownerId), retry.due <= Date() else { continue }
            let page = try? await client.conversation(afterSequence: retry.sequence - 1, limit: 1)
            try Task.checkCancellation()
            guard self.generation == generation, scopeIsCurrent?() != false else { return }
            if try database.applyBodyRetry(retry, page: page, space: space) {
                revision += 1
                didApply?([space.ownerId])
            }
        }
    }

    private func requestPage(_ client: InstantClient, checkpoint: MainChatDatabase.Checkpoint, usage: Bool) async throws -> MessageSyncPage {
        var includeUsage = usage
        var delays = [250, 1_000].makeIterator()
        while true {
            do { return try await client.messageSync(since: checkpoint.version, cursor: checkpoint.cursor, usage: includeUsage) }
            catch let error as InstantAPIError where includeUsage && error.statusCode == 400 && error.code == "invalid_request" {
                includeUsage = false
            } catch let error as InstantAPIError where error.statusCode == 503 && error.retryable {
                guard let delay = delays.next() else { throw error }
                try await Task.sleep(for: .milliseconds(delay))
            }
        }
    }
}
