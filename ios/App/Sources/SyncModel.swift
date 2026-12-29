import SwiftUI
import InstantClient

@MainActor final class SharedRefresh<Value: Sendable> {
    private var flights: [String: (id: UUID, task: Task<Value, Error>)] = [:]

    func run(_ scope: String, _ operation: @escaping @MainActor () async throws -> Value) async throws -> Value {
        try Task.checkCancellation()
        let task: Task<Value, Error>
        if let flight = flights[scope] {
            task = flight.task
        } else {
            let id = UUID()
            task = Task {
                defer { if flights[scope]?.id == id { flights[scope] = nil } }
                try Task.checkCancellation()
                let value = try await operation()
                try Task.checkCancellation()
                return value
            }
            flights[scope] = (id, task)
        }
        let value = try await task.value
        try Task.checkCancellation()
        return value
    }

    func cancelAll() {
        for flight in flights.values { flight.task.cancel() }
        flights.removeAll()
    }
}

struct ReadBackoff {
    private var retryAfter: [String: ContinuousClock.Instant] = [:]

    func deadline(for scope: String, now: ContinuousClock.Instant = .now) -> ContinuousClock.Instant? {
        guard let deadline = retryAfter[scope], deadline > now else { return nil }
        return deadline
    }

    mutating func failed(_ scope: String, now: ContinuousClock.Instant = .now) {
        retryAfter = retryAfter.filter { $0.value > now }
        retryAfter[scope] = now + .seconds(30)
    }

    mutating func succeeded(_ scope: String) { retryAfter[scope] = nil }
}

/// The one `GET /events` stream (contracts/sync.md). While the app is active it tells each shown
/// screen when its data changed; nothing in the app fetches data on a timer.
@MainActor @Observable final class SyncModel {
    private var planner = SyncPlanner()
    private var registry = SyncRegistry<UUID>()
    private var handlers: [UUID: @MainActor () async -> Void] = [:]
    private var running: [UUID: (id: UUID, task: Task<Void, Never>)] = [:]
    private var interrupted: Set<String> = []
    private var again: Set<UUID> = []
    private var scope: String?
    private var flushTask: Task<Void, Never>?
    private var streamID: UUID?
    private(set) var connected = false
    private(set) var reconnecting = false
    private var accountScope: String?
    private var accountStreamID: UUID?
    private(set) var accountVersion: Int?
    private(set) var accountConnectionAvailable: Bool?
    var accountConnected: Bool { accountConnectionAvailable == true }
    private(set) var accountConnections = 0
    @ObservationIgnored var onReadState: (@MainActor (SessionReadChange) -> Void)?
    @ObservationIgnored var onResourcesChanged: (@MainActor (Set<String>, Bool, String?) -> Void)?
    @ObservationIgnored var onAccountConnected: (@MainActor () -> Void)?
    @ObservationIgnored var onAccountDisconnected: (@MainActor () -> Void)?
    @ObservationIgnored var onMessageSync: (@MainActor (Int) -> Void)?
    @ObservationIgnored var onPresence: (@MainActor (PresenceChange) -> Void)?
    var version: Int? { planner.lastVersion }
    var deviceID: String? {
        get { planner.deviceID }
        set { planner.deviceID = newValue }
    }

    func runAccount(scope: String, client: InstantClient, device: String?) async {
        if accountScope != scope {
            accountScope = scope
            accountVersion = nil
            accountConnectionAvailable = nil
        }
        let id = UUID()
        accountStreamID = id
        if accountConnected { accountConnectionAvailable = nil }
        defer {
            if accountStreamID == id {
                if accountConnected { accountConnectionAvailable = nil }
                accountStreamID = nil
                if self.scope == scope { connected = false; reconnecting = false }
            }
        }
        await stream(client: client, device: device, current: { self.accountStreamID == id }, disconnected: {
            self.accountConnectionAvailable = false
            self.onAccountDisconnected?()
            if self.scope == scope { self.connected = false; self.reconnecting = true }
        }) { notice in
            switch notice {
            case .version(let version):
                let changedWhileAway = self.accountVersion.map { $0 != version } ?? false
                self.accountVersion = version
                self.accountConnections += 1; self.accountConnectionAvailable = true
                self.onAccountConnected?()
                if self.scope == scope { self.connected = true; self.reconnecting = false; self.receive(notice) }
                if changedWhileAway {
                    self.onResourcesChanged?([SyncResource.profile, SyncResource.profileResearch, SyncResource.notificationSettings,
                                              SyncResource.connectors], true, nil)
                    if self.scope != scope { self.receiveAccountReadStateChange() }
                }
            case .changed(let version, let resources, let deviceID):
                guard version > (self.accountVersion ?? Int.min) else { return }
                self.accountVersion = version
                self.onResourcesChanged?(Set(resources.map(SyncResource.normalize)), true, deviceID)
                if self.scope == scope { self.receive(notice) }
                else if resources.isEmpty || resources.contains(SyncResource.readState) { self.receiveAccountReadStateChange() }
            case .readState(let change):
                self.onReadState?(change)
                self.receive(notice)
            case .messageSync(let version):
                self.onMessageSync?(version)
            case .presence(let change):
                self.onPresence?(change)
            }
        }
    }

    func runGroup(scope: String, client: InstantClient) async {
        configure(scope: scope)
        let id = UUID()
        streamID = id
        connected = false; reconnecting = false
        defer { if streamID == id { connected = false; reconnecting = false; streamID = nil } }
        await stream(client: client, device: nil, current: { self.streamID == id }, disconnected: {
            self.connected = false; self.reconnecting = true
        }) { notice in
            switch notice {
            case .version:
                self.connected = true; self.reconnecting = false
            case .changed(let version, let resources, let deviceID):
                if version > (self.planner.lastVersion ?? Int.min) {
                    self.onResourcesChanged?(Set(resources.map(SyncResource.normalize)), false, deviceID)
                }
            case .readState(let change): self.onReadState?(change)
            case .messageSync, .presence: return
            }
            self.receive(notice)
        }
    }

    private func stream(client: InstantClient, device: String?, current: () -> Bool,
                        disconnected: () -> Void, handle: (SyncNotice) -> Void) async {
        var backoff = SyncBackoff()
        while current() && !Task.isCancelled {
            do {
                for try await notice in client.events(device: device) {
                    guard current(), !Task.isCancelled else { return }
                    backoff.reset()
                    handle(notice)
                }
            } catch {
                if Task.isCancelled { return }
                ListeningDiagnostics.shared.record("sync.stream_broken", ["status": String((error as? InstantAPIError)?.statusCode ?? 0)])
            }
            guard current(), !Task.isCancelled else { return }
            disconnected()
            do { try await Task.sleep(for: .seconds(backoff.next())) } catch { return }
        }
    }

    func configure(scope: String?) {
        guard self.scope != scope else { return }
        resetOwner()
        self.scope = scope
        if let scope, scope == accountScope, accountConnected, let accountVersion {
            connected = true
            receive(.version(accountVersion))
        }
    }

    func forget() {
        resetOwner()
        planner.deviceID = nil
        accountStreamID = nil; accountScope = nil; accountVersion = nil; accountConnectionAvailable = nil
        scope = nil
    }

    private func resetOwner() {
        let device = planner.deviceID
        planner.reset(); planner.deviceID = device
        flushTask?.cancel(); flushTask = nil
        for run in running.values { run.task.cancel() }
        running = [:]; again = []; interrupted = []
        streamID = nil; connected = false; reconnecting = false
    }

    private func receiveAccountReadStateChange() {
        planner.requestReadState()
        scheduleFlush()
    }

    /// The answer for `resource` that was just applied carries this `Impo-Data-Version`.
    func applied(_ resource: String, version: Int?) { planner.applied(resource, version: version) }

    func hasApplied(_ resource: String, through version: Int?) -> Bool {
        version.map { planner.hasApplied(resource, through: $0) } ?? false
    }

    func receive(_ notice: SyncNotice) {
        if planner.receive(notice) { scheduleFlush() }
    }

    /// A screen (or the app itself) shows these resources. It is refreshed when one changes, and
    /// at once when one changed while it was hidden.
    func register(_ token: UUID, resources: [String], refresh: @escaping @MainActor () async -> Void) {
        registry.register(token, resources: resources)
        handlers[token] = refresh
        let names = Set(resources.map(SyncResource.normalize))
        var stale = !interrupted.isDisjoint(with: names)
        interrupted.subtract(names)
        for resource in resources where planner.show(resource) { stale = true }
        if stale { perform(token) }
    }

    func unregister(_ token: UUID) {
        if let run = running[token] {
            // Cancellation cleanup can still hold the model's loading guard. Keep this run
            // until it exits; a quick return queues `again` instead of racing a second refresh.
            interrupted.formUnion(registry.resources(of: token))
            run.task.cancel()
        }
        registry.unregister(token)
        handlers[token] = nil
        again.remove(token)
    }

    /// Notices within 250 ms are one refetch.
    private func scheduleFlush() {
        guard flushTask == nil else { return }
        flushTask = Task { [weak self] in
            do { try await Task.sleep(for: .milliseconds(250)) } catch { return }
            guard let self else { return }
            self.flushTask = nil
            let refetch = self.planner.flush(shown: self.registry.shown,
                openedSeparately: [SyncResource.mainChat, SyncResource.profile, SyncResource.family, SyncResource.gadgets])
            for token in self.registry.matching(refetch) { self.perform(token) }
        }
    }

    /// One refresh per registration at a time; a notice during it runs it once more afterwards.
    private func perform(_ token: UUID) {
        guard let refresh = handlers[token] else { return }
        guard running[token] == nil else { again.insert(token); return }
        let id = UUID()
        let task = Task { [weak self] in
            await refresh()
            guard let self, self.running[token]?.id == id else { return }
            self.running[token] = nil
            if self.again.remove(token) != nil { self.perform(token) }
        }
        running[token] = (id, task)
    }
}

private struct SyncRegistration: ViewModifier {
    @Environment(AppModel.self) private var app
    @Environment(\.primaryPageActive) private var pageActive
    let resources: [String]
    let refresh: @MainActor () async -> Void
    @State private var token = UUID()
    @State private var appeared = false

    func body(content: Content) -> some View {
        content
            .onAppear { appeared = true; registerIfVisible() }
            .onDisappear { appeared = false; app.sync.unregister(token) }
            .onChange(of: pageActive) { _, _ in registerIfVisible() }
            .onChange(of: resources) { _, _ in registerIfVisible() }
    }

    private func registerIfVisible() {
        if appeared && pageActive { app.sync.register(token, resources: resources, refresh: refresh) }
        else { app.sync.unregister(token) }
    }
}

extension View {
    /// While this view is on screen, `refresh` runs when the server says one of `resources` changed
    /// (contracts/sync.md, Resources). The view still loads its data when it appears.
    func syncs(_ resources: [String], refresh: @escaping @MainActor () async -> Void) -> some View {
        modifier(SyncRegistration(resources: resources, refresh: refresh))
    }
}

/// Wakes one waiting loop when a change notice arrives; a notice with no waiter is kept for the next wait.
@MainActor final class ChangeSignal {
    private var waiter: (id: UUID, continuation: CheckedContinuation<Bool, Never>)?
    private var pending = false

    func fire() { if !resume(nil, changed: true) { pending = true } }

    /// True after a notice; false when `timeout` passed or the task was cancelled first.
    func wait(timeout: Duration? = nil) async -> Bool {
        if pending { pending = false; return true }
        let id = UUID()
        var timer: Task<Void, Never>?
        let changed = await withTaskCancellationHandler {
            await withCheckedContinuation { (continuation: CheckedContinuation<Bool, Never>) in
                waiter = (id, continuation)
                if let timeout {
                    timer = Task { [weak self] in
                        do { try await Task.sleep(for: timeout) } catch { return }
                        self?.resume(id, changed: false)
                    }
                }
            }
        } onCancel: {
            Task { @MainActor [weak self] in self?.resume(id, changed: false) }
        }
        timer?.cancel()
        return changed
    }

    @discardableResult private func resume(_ id: UUID?, changed: Bool) -> Bool {
        guard let waiter, id == nil || waiter.id == id else { return false }
        self.waiter = nil
        waiter.continuation.resume(returning: changed)
        return true
    }
}
