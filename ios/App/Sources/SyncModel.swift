import SwiftUI
import InstantClient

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
    private(set) var connections = 0
    private(set) var reconnecting = false
    @ObservationIgnored var onReadState: (@MainActor (SessionReadChange) -> Void)?

    /// This iPhone's registered device, so another device's tool calls are not fetched here.
    var deviceID: String? {
        get { planner.deviceID }
        set { planner.deviceID = newValue }
    }

    /// Keeps the stream open for `scope` until the calling task is cancelled (the app leaves the
    /// foreground, signs out or switches account). A broken stream reconnects after 1, 2, 4 … 30 s.
    func run(scope: String, client: InstantClient, device: String?) async {
        if self.scope != scope { forget(); self.scope = scope }
        let id = UUID()
        streamID = id
        connected = false
        reconnecting = false
        defer {
            if streamID == id { connected = false; reconnecting = false; streamID = nil }
        }
        var backoff = SyncBackoff()
        while !Task.isCancelled {
            do {
                for try await notice in client.events(device: device) {
                    backoff.reset()
                    guard streamID == id else { return }
                    switch notice {
                    case .version:
                        connections += 1; connected = true; reconnecting = false
                        receive(notice)
                    case .changed: receive(notice)
                    case .readState(let change):
                        onReadState?(change)
                        receive(notice)
                    }
                }
            } catch {
                if Task.isCancelled { return }
                ListeningDiagnostics.shared.record("sync.stream_broken", ["status": String((error as? InstantAPIError)?.statusCode ?? 0)])
            }
            guard streamID == id else { return }
            connected = false
            reconnecting = true
            do { try await Task.sleep(for: .seconds(backoff.next())) } catch { return }
        }
    }

    /// Sign-out: the next account starts from nothing.
    func forget() {
        let device = planner.deviceID
        planner.reset(); planner.deviceID = scope == nil ? device : nil
        flushTask?.cancel(); flushTask = nil
        for run in running.values { run.task.cancel() }
        running = [:]; again = []; interrupted = []
        streamID = nil; connected = false; reconnecting = false
        scope = nil
    }

    /// The answer for `resource` that was just applied carries this `Impo-Data-Version`.
    func applied(_ resource: String, version: Int?) { planner.applied(resource, version: version) }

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
            let refetch = self.planner.flush(shown: self.registry.shown)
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
