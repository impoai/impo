import Foundation

public final class InstantNetworkMeter: @unchecked Sendable {
    public struct Call: Identifiable, Sendable {
        public let id: UUID
        public let time: Date
        public let status: Int?
        public let cancelled: Bool
        public let failed: Bool
        public let pending: Bool
        public let received: Int64
        public let sent: Int64
        public let duration: TimeInterval
    }

    public struct Endpoint: Identifiable, Sendable {
        public let id: String
        public fileprivate(set) var count = 0
        public fileprivate(set) var received: Int64 = 0
        public fileprivate(set) var sent: Int64 = 0
        public fileprivate(set) var cancelled = 0
        public fileprivate(set) var calls: [Call] = []
    }

    public struct Snapshot: Sendable {
        public let elapsed: TimeInterval
        public let endpoints: [Endpoint]

        public var requests: Int { endpoints.reduce(0) { $0 + $1.count } }
        public var perMinute: Double { elapsed > 0 ? Double(requests) * 60 / elapsed : 0 }
        public var received: Int64 { endpoints.reduce(0) { $0 + $1.received } }
        public var sent: Int64 { endpoints.reduce(0) { $0 + $1.sent } }
        public var cancelled: Int { endpoints.reduce(0) { $0 + $1.cancelled } }
    }

    public static let shared = InstantNetworkMeter()

    private struct Bytes {
        var received: Int64 = 0
        var sent: Int64 = 0
    }

    private final class TaskReference {
        weak var task: URLSessionTask?

        init(_ task: URLSessionTask) { self.task = task }
    }

    private struct Active {
        let endpoint: String
        let time: Date
        var taskReference: TaskReference?
        var status: Int?
        var body = Bytes()
        var metrics: Bytes?
        var baseline = Bytes()
        var counted = true

        func sample(_ id: UUID, now: Date, error: (any Error)? = nil, pending: Bool = false) -> Call {
            let task = taskReference?.task
            let received = metrics?.received ?? max(body.received, task?.countOfBytesReceived ?? 0)
            let sent = metrics?.sent ?? max(body.sent, task?.countOfBytesSent ?? 0)
            let cancelled = error is CancellationError || (error as? URLError)?.code == .cancelled
            return Call(id: id, time: time, status: status ?? (task?.response as? HTTPURLResponse)?.statusCode,
                        cancelled: cancelled, failed: error != nil && !cancelled, pending: pending,
                        received: max(0, received - baseline.received), sent: max(0, sent - baseline.sent),
                        duration: max(0, now.timeIntervalSince(time)))
        }
    }

    private let lock = NSLock()
    private var enabled = false
    private var resetAt: Date?
    private var active: [UUID: Active] = [:]
    private var finished: [String: Endpoint] = [:]

    public init() {}

    public func setEnabled(_ enabled: Bool) {
        lock.withLock {
            self.enabled = enabled
            if enabled, resetAt == nil { resetAt = .now }
            if !enabled { active.removeAll() }
        }
    }

    public func reset(at now: Date = .now) {
        lock.withLock {
            for id in Array(active.keys) {
                guard var entry = active[id] else { continue }
                let call = entry.sample(id, now: now)
                entry.baseline.received += call.received
                entry.baseline.sent += call.sent
                entry.counted = false
                active[id] = entry
            }
            finished.removeAll()
            resetAt = now
        }
    }

    public func snapshot(at now: Date = .now) -> Snapshot {
        lock.withLock {
            var rows = finished
            for (id, entry) in active {
                let call = entry.sample(id, now: now, pending: true)
                Self.add(call, to: entry.endpoint, counted: entry.counted, rows: &rows)
            }
            return Snapshot(elapsed: max(0, now.timeIntervalSince(resetAt ?? now)), endpoints: rows.values.sorted {
                $0.count == $1.count ? $0.id < $1.id : $0.count > $1.count
            })
        }
    }

    public func start(_ request: URLRequest, template: String? = nil, now: Date? = nil) -> InstantNetworkCall? {
        start(request, template: template, now: now, delegateFinishes: false)
    }

    fileprivate func start(_ request: URLRequest, template: String?, now: Date? = nil,
                           delegateFinishes: Bool, blocksRedirects: Bool = false) -> InstantNetworkCall? {
        lock.withLock {
            guard enabled else { return nil }
            let id = UUID()
            let endpoint = (request.httpMethod ?? "GET") + " " + (template ?? Self.pathTemplate(for: request.url))
            active[id] = Active(endpoint: endpoint, time: now ?? .now)
            return InstantNetworkCall(meter: self, id: id, delegateFinishes: delegateFinishes, blocksRedirects: blocksRedirects)
        }
    }

    static func pathTemplate(for url: URL?) -> String {
        let parts = url?.path.split(separator: "/").map(String.init) ?? []
        let route = parts.starts(with: ["api", "v1"]) ? Array(parts.dropFirst(2)) : parts
        let idParents: Set<String> = ["files", "messages", "submissions", "tasks", "presence", "scheduled-tasks",
                                      "invites", "members", "photos", "albums", "comments", "plans", "pairings",
                                      "segments", "sessions", "device-tool-invocations", "device-recoveries", "shares",
                                      "attachments", "briefs", "cards", "commitments", "deletions", "installations",
                                      "logins", "memories", "notes", "sources"]
        let literalChildren: Set<String> = ["redeem", "register", "credentials", "sharing", "mine", "remove",
                                            "verify", "reset", "lookup"]
        let result = route.enumerated().map { index, part in
            if UUID(uuidString: part) != nil || part.allSatisfy(\.isNumber) { return "{id}" }
            guard index > 0, !literalChildren.contains(part) else { return part }
            let parent = route[index - 1]
            if idParents.contains(parent) || ["devices", "uploads", "library", "custom"].contains(parent)
                || (parent == "connectors" && part != "custom")
            { return "{id}" }
            return part
        }
        return "/" + result.joined(separator: "/")
    }

    fileprivate func attach(_ id: UUID, task: URLSessionTask?, response: URLResponse?) {
        lock.withLock {
            guard var entry = active[id] else { return }
            if let task { entry.taskReference = TaskReference(task) }
            if let status = ((response ?? task?.response) as? HTTPURLResponse)?.statusCode { entry.status = status }
            active[id] = entry
        }
    }

    fileprivate func add(_ id: UUID, received: Int64, sent: Int64) {
        lock.withLock {
            active[id]?.body.received += received
            active[id]?.body.sent += sent
        }
    }

    fileprivate func metrics(_ id: UUID, transactions: [URLSessionTaskTransactionMetrics]) {
        let known = transactions.filter { $0.resourceFetchType != .unknown }
        guard !known.isEmpty else { return }
        let bytes = known.filter { $0.resourceFetchType != .localCache }.reduce(into: Bytes()) {
            $0.received += $1.countOfResponseHeaderBytesReceived + $1.countOfResponseBodyBytesReceived
            $0.sent += $1.countOfRequestHeaderBytesSent + $1.countOfRequestBodyBytesSent
        }
        lock.withLock { active[id]?.metrics = bytes }
    }

    fileprivate func finish(_ id: UUID, error: (any Error)?, now: Date = .now) {
        lock.withLock {
            guard let entry = active.removeValue(forKey: id) else { return }
            Self.add(entry.sample(id, now: now, error: error), to: entry.endpoint, counted: entry.counted, rows: &finished)
        }
    }

    private static func add(_ call: Call, to key: String, counted: Bool, rows: inout [String: Endpoint]) {
        guard counted || call.received > 0 || call.sent > 0 else { return }
        var row = rows[key] ?? Endpoint(id: key)
        row.received += call.received
        row.sent += call.sent
        if counted {
            row.count += 1
            if call.cancelled { row.cancelled += 1 }
            row.calls.append(call)
            row.calls.sort { $0.time > $1.time }
            if row.calls.count > 20 { row.calls.removeLast() }
        }
        rows[key] = row
    }
}

public final class InstantNetworkCall: NSObject, URLSessionTaskDelegate {
    private let meter: InstantNetworkMeter
    private let id: UUID
    private let delegateFinishes: Bool
    private let blocksRedirects: Bool

    fileprivate init(meter: InstantNetworkMeter, id: UUID, delegateFinishes: Bool, blocksRedirects: Bool) {
        self.meter = meter
        self.id = id
        self.delegateFinishes = delegateFinishes
        self.blocksRedirects = blocksRedirects
    }

    public func attach(task: URLSessionTask? = nil, response: URLResponse? = nil) {
        meter.attach(id, task: task, response: response)
    }

    public func add(received: Int64 = 0, sent: Int64 = 0) { meter.add(id, received: received, sent: sent) }

    public func finish(error: (any Error)? = nil, at now: Date = .now) { meter.finish(id, error: error, now: now) }

    public func urlSession(_ session: URLSession, task: URLSessionTask, didFinishCollecting metrics: URLSessionTaskMetrics) {
        attach(task: task)
        meter.metrics(id, transactions: metrics.transactionMetrics)
    }

    public func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: (any Error)?) {
        attach(task: task)
        if delegateFinishes { finish(error: error) }
    }

    public func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                           newRequest request: URLRequest, completionHandler: @escaping @Sendable (URLRequest?) -> Void) {
        if blocksRedirects { completionHandler(nil) }
        else if let delegate = session.delegate as? URLSessionTaskDelegate,
                delegate.urlSession?(session, task: task, willPerformHTTPRedirection: response, newRequest: request,
                                     completionHandler: completionHandler) != nil { return }
        else { completionHandler(request) }
    }
}

public extension URLSession {
    func impoData(from url: URL, template: String) async throws -> (Data, URLResponse) {
        try await impoData(for: URLRequest(url: url), template: template)
    }

    func impoData(for request: URLRequest, template: String? = nil) async throws -> (Data, URLResponse) {
        guard let call = InstantNetworkMeter.shared.start(request, template: template) else { return try await data(for: request) }
        return try await measured(call) {
            let result = try await data(for: request, delegate: call)
            call.add(received: Int64(result.0.count), sent: Int64(request.httpBody?.count ?? 0))
            return result
        }
    }

    func impoDownload(for request: URLRequest) async throws -> (URL, URLResponse) {
        guard let call = InstantNetworkMeter.shared.start(request) else { return try await download(for: request) }
        return try await measured(call) {
            let result = try await download(for: request, delegate: call)
            call.add(received: (try? result.0.resourceValues(forKeys: [.fileSizeKey]).fileSize).map(Int64.init) ?? 0)
            return result
        }
    }

    func impoUpload(for request: URLRequest, from body: Data, template: String) async throws -> (Data, URLResponse) {
        guard let call = InstantNetworkMeter.shared.start(request, template: template, delegateFinishes: false, blocksRedirects: true)
        else { return try await upload(for: request, from: body) }
        return try await measured(call) {
            let result = try await upload(for: request, from: body, delegate: call)
            call.add(received: Int64(result.0.count), sent: Int64(body.count))
            return result
        }
    }

    func impoUpload(for request: URLRequest, fromFile file: URL, template: String) async throws -> (Data, URLResponse) {
        guard let call = InstantNetworkMeter.shared.start(request, template: template, delegateFinishes: false, blocksRedirects: true)
        else { return try await upload(for: request, fromFile: file) }
        return try await measured(call) {
            let result = try await upload(for: request, fromFile: file, delegate: call)
            call.add(received: Int64(result.0.count), sent: (try? file.resourceValues(forKeys: [.fileSizeKey]).fileSize).map(Int64.init) ?? 0)
            return result
        }
    }

    func impoBytes(for request: URLRequest) async throws -> (AsyncBytes, URLResponse) {
        guard let call = InstantNetworkMeter.shared.start(request, template: nil, delegateFinishes: true)
        else { return try await bytes(for: request) }
        do {
            let result = try await bytes(for: request, delegate: call)
            call.attach(task: result.0.task, response: result.1)
            return result
        } catch {
            call.finish(error: error)
            throw error
        }
    }

    private func measured<Value>(_ call: InstantNetworkCall, operation: () async throws -> (Value, URLResponse)) async rethrows -> (Value, URLResponse) {
        do {
            let result = try await operation()
            call.attach(response: result.1)
            call.finish()
            return result
        } catch {
            call.finish(error: error)
            throw error
        }
    }
}
