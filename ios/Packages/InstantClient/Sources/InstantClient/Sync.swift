import Foundation

/// A notice from `GET /events`.
public enum SyncNotice: Equatable, Sendable {
    /// The first event of every connection: the account's current data version.
    case version(Int)
    /// A committed change. An empty `resources` list means every resource.
    case changed(version: Int, resources: [String], deviceId: String?)
    case messageSync(version: Int)
    /// A person event: one of the person's session cursors or followed sessions changed; the client reads
    /// `GET /read-state` again (contracts/sync.md, Person events). It carries no data version.
    case readState(SessionReadChange)
    /// Someone in a Group the reader shares came online or went offline (contracts/family.md, Who is online).
    case presence(PresenceChange)

    /// Decodes one SSE event. Unknown event names give nil; a known name with bad data throws. A `notice` is for a
    /// running Desktop app only (contracts/notifications.md, Desktop notice), so it is unknown here.
    public static func decode(_ event: SSEEvent) throws -> SyncNotice? {
        struct Body: Decodable { let version: Int; let resources: [String]?; let deviceId: String? }
        if event.name == "readState" {
            do { return .readState(try JSONDecoder().decode(SessionReadChange.self, from: Data(event.data.utf8))) }
            catch { throw StreamProtocolError.malformedChunk(event.name) }
        }
        if event.name == "presence" {
            do { return .presence(try JSONDecoder().decode(PresenceChange.self, from: Data(event.data.utf8))) }
            catch { throw StreamProtocolError.malformedChunk(event.name) }
        }
        guard event.name == "version" || event.name == "changed" || event.name == "messageSync" else { return nil }
        let body: Body
        do { body = try JSONDecoder().decode(Body.self, from: Data(event.data.utf8)) }
        catch { throw StreamProtocolError.malformedChunk(event.name) }
        if event.name == "version" { return .version(body.version) }
        if event.name == "messageSync" { return .messageSync(version: body.version) }
        return .changed(version: body.version, resources: body.resources ?? [], deviceId: body.deviceId)
    }
}

/// The `readState` event's data. `lastReadSeq` is there when one of the person's devices moved that cursor (a read,
/// or a message they sent); absent for a new finished item or a newly followed session.
public struct SessionReadChange: Decodable, Equatable, Sendable {
    public let sessionId: String
    public let ownerId: String?
    public let lastReadSeq: Int?
    public init(sessionId: String, ownerId: String? = nil, lastReadSeq: Int? = nil) {
        self.sessionId = sessionId; self.ownerId = ownerId; self.lastReadSeq = lastReadSeq
    }
}

/// The `presence` event's data: whether a person has an app in the foreground now.
public struct PresenceChange: Codable, Equatable, Sendable {
    public let userId: String
    public let online: Bool
    public init(userId: String, online: Bool) { self.userId = userId; self.online = online }
}

/// `GET /family/presence`: each member of the Group the client names, and whether they are online.
public struct GroupPresence: Decodable, Equatable, Sendable {
    public let people: [PresenceChange]
}

public extension InstantClient {
    /// The members of the Group the client names who are online now. 404 `presence_off` for an account without it.
    func groupPresence() async throws -> GroupPresence { try await send("GET", ["family", "presence"]) }
}

/// What a device reports with `PUT /presence/:deviceId` (contracts/sync.md, Presence): whether the app is in the
/// foreground, and the session on screen. Reported when the stream opens and when it changes, never on a timer.
public struct DevicePresence: Equatable, Sendable {
    public var active: Bool
    /// The conversation on screen; nil on any other screen and always while not active.
    public var viewing: String?
    public init(active: Bool, viewing: String?) { self.active = active; self.viewing = active ? viewing : nil }
    /// The presence of an app that is not in the foreground.
    public static let away = DevicePresence(active: false, viewing: nil)
}

/// Resource names from contracts/sync.md (Resources).
public enum SyncResource {
    public static let profile = "profile"
    public static let profileResearch = "profileResearch"
    public static let readState = "readState"
    public static let today = "today"
    public static let todaySettings = "todaySettings"
    public static let notificationSettings = "notificationSettings"
    public static let tasks = "tasks"
    public static let mainChat = "mainChat"
    public static let userModel = "userModel"
    public static let memories = "memories"
    public static let gadgets = "gadgets"
    public static let schedules = "schedules"
    public static let connectors = "connectors"
    public static let rewind = "rewind"
    public static let vault = "vault"
    public static let deviceInvocations = "deviceInvocations"
    public static let deviceRecoveries = "deviceRecoveries"
    public static let browser = "browser"
    /// The Family, its members and the context list (contracts/family.md, Sync).
    public static let family = "family"
    /// Family invites to this person.
    public static let familyInvites = "familyInvites"
    /// The person's photo evidence sources and the profile written from them (contracts/photo-life.md).
    public static let photoLife = "photoLife"
    public static let drive = "drive"
    /// Notices that name a device apply only to that device.
    public static let deviceScoped: Set<String> = [deviceInvocations, deviceRecoveries]

    /// One conversation's resource. The server writes task ids in lower case.
    public static func conversation(_ taskId: String) -> String { "conversation:" + taskId.lowercased() }

    /// The canonical spelling of a name, so `conversation:<ID>` matches whatever case either side used.
    public static func normalize(_ name: String) -> String {
        name.hasPrefix("conversation:") ? name.lowercased() : name
    }
}

/// Decides what to refetch. Notices are collected with `receive`, then `flush` (250 ms after
/// the first one) returns the shown resources to refetch and marks the rest stale.
public struct SyncPlanner: Sendable, Equatable {
    /// The version the client last applied; nil before the first `version` event.
    public private(set) var lastVersion: Int?
    /// This device's id, for notices that name a device. Unknown: every device notice applies.
    public var deviceID: String?
    private var pending: Set<String> = []
    private var pendingAll = false
    private var pendingFirstVersion = false
    /// Mark everything not shown stale at the next flush (a realignment after a known version).
    private var pendingAllStale = false
    private var stale: Set<String> = []
    /// Everything is stale except `fresh` (set by a realignment).
    private var staleAll = false
    private var fresh: Set<String> = []
    /// Per resource, the `Impo-Data-Version` of the answer applied last.
    private var applied: [String: Int] = [:]
    /// Resources named without a version since the last flush: the read state, by a `readState` person event and by
    /// every connection's `version` (person events carry no version and are not replayed). They are refetched
    /// whatever version their last answer carried.
    private var unversioned: Set<String> = []

    public init(deviceID: String? = nil) { self.deviceID = deviceID }

    /// True when something waits for `flush`.
    public var hasPending: Bool { pendingAll || pendingFirstVersion || !pending.isEmpty }

    /// Takes one notice. Returns true when it asks for a refetch.
    @discardableResult
    public mutating func receive(_ notice: SyncNotice) -> Bool {
        switch notice {
        case .version(let version):
            unversioned.insert(SyncResource.readState); pending.insert(SyncResource.readState)
            // A first connection realigns what is shown; screens shown later load on their own.
            // A later connection with another version also marks everything hidden stale. A smaller
            // version (a server reset) is taken as the new baseline too, so the client never stalls.
            guard version != lastVersion else { return true }
            if lastVersion == nil { pendingFirstVersion = true }
            else { pendingAll = true; pendingAllStale = true }
            lastVersion = version
            return true
        case .changed(let version, let resources, let deviceId):
            guard let last = lastVersion, version > last else { return false }
            lastVersion = version
            if resources.isEmpty { pendingAll = true; pendingAllStale = true; return true }
            var names = Set(resources.map(SyncResource.normalize))
            if let deviceId, let deviceID, deviceId != deviceID { names.subtract(SyncResource.deviceScoped) }
            guard !names.isEmpty else { return false }
            pending.formUnion(names)
            return true
        case .readState:
            requestReadState()
            return true
        case .messageSync, .presence:
            return false
        }
    }

    public mutating func requestReadState() {
        unversioned.insert(SyncResource.readState); pending.insert(SyncResource.readState)
    }

    /// An answer for `resource` was applied; its data is at least as new as `version`.
    public mutating func applied(_ resource: String, version: Int?) {
        guard let version else { return }
        let name = SyncResource.normalize(resource)
        applied[name] = max(applied[name] ?? version, version)
    }

    public func hasApplied(_ resource: String, through version: Int) -> Bool {
        (applied[SyncResource.normalize(resource)] ?? Int.min) >= version
    }

    /// The shown resources to refetch now; the pending ones not shown become stale. A shown
    /// resource whose last answer already carries the current version is not fetched again.
    public mutating func flush(shown: Set<String>, openedSeparately: Set<String> = []) -> Set<String> {
        defer { pending = []; pendingAll = false; pendingFirstVersion = false; pendingAllStale = false; unversioned = [] }
        let current = lastVersion ?? 0
        for name in unversioned.subtracting(shown) { applied[name] = nil }
        let behind = shown.filter { (applied[$0] ?? Int.min) < current || unversioned.contains($0) }
        if pendingAll && pendingAllStale {
            staleAll = true; fresh = shown; stale = []
            return behind
        }
        let initial = pendingFirstVersion ? shown.subtracting(openedSeparately) : []
        let refetch = (pendingAll ? shown : pending.union(initial).intersection(shown)).intersection(behind)
        for name in pending.subtracting(shown) { stale.insert(name); fresh.remove(name) }
        stale.subtract(refetch)
        if staleAll { fresh.formUnion(refetch) }
        return refetch
    }

    public func isStale(_ resource: String) -> Bool {
        let name = SyncResource.normalize(resource)
        if let answer = applied[name], let lastVersion, answer >= lastVersion { return false }
        return stale.contains(name) || (staleAll && !fresh.contains(name))
    }

    /// A resource came on screen. Returns true when it must be refetched now (it changed while hidden).
    public mutating func show(_ resource: String) -> Bool {
        let name = SyncResource.normalize(resource)
        guard isStale(name) else { return false }
        stale.remove(name)
        if staleAll { fresh.insert(name) }
        return true
    }

    /// Sign-out or an account switch: the next account starts from nothing.
    public mutating func reset() { self = SyncPlanner() }
}

/// Which registered screens show which resources. A registration with several resources is
/// refreshed once when any of them changes.
public struct SyncRegistry<Token: Hashable & Sendable>: Sendable {
    private var entries: [Token: Set<String>] = [:]
    public init() {}

    public mutating func register(_ token: Token, resources: [String]) {
        entries[token] = Set(resources.map(SyncResource.normalize))
    }
    public mutating func unregister(_ token: Token) { entries[token] = nil }
    public var shown: Set<String> { entries.values.reduce(into: []) { $0.formUnion($1) } }
    public func resources(of token: Token) -> Set<String> { entries[token] ?? [] }
    /// The registrations to refresh for these resources.
    public func matching(_ resources: Set<String>) -> [Token] {
        entries.compactMap { !$0.value.isDisjoint(with: resources) ? $0.key : nil }
    }
}

/// Reconnect delays after a broken stream: 1, 2, 4 … seconds, at most 30.
public struct SyncBackoff: Sendable, Equatable {
    private var attempt = 0
    public let maximum: Int
    public init(maximum: Int = 30) { self.maximum = maximum }
    public mutating func next() -> Int {
        defer { attempt += 1 }
        return min(maximum, 1 << min(attempt, 10))
    }
    /// A connection delivered its first event.
    public mutating func reset() { attempt = 0 }
}

/// `Impo-Data-Version`: the version the server read before it read the data in that response.
public enum DataVersion {
    public static let header = "Impo-Data-Version"

    public static func parse(_ response: URLResponse) -> Int? {
        guard let value = (response as? HTTPURLResponse)?.value(forHTTPHeaderField: header) else { return nil }
        return Int(value.trimmingCharacters(in: .whitespaces))
    }

    public final class Reading: @unchecked Sendable {
        private let lock = NSLock()
        private var value: Int?
        /// Several responses: the answer is at least as new as the oldest of them.
        func record(_ version: Int) { lock.withLock { value = min(value ?? version, version) } }
        public var version: Int? { lock.withLock { value } }
    }
    @TaskLocal static var reading: Reading?

    /// Runs the requests in `operation` and returns the data version of their answer.
    public nonisolated(nonsending) static func read<Value>(_ operation: nonisolated(nonsending) () async throws -> Value) async rethrows -> (value: Value, version: Int?) {
        let reading = Reading()
        let value = try await $reading.withValue(reading) { try await operation() }
        return (value, reading.version)
    }
}

extension InstantClient {
    /// `GET /events` (contracts/sync.md). `device` is this phone's device id, its push installation id; with it the
    /// stream also carries the person's `readState` and `notice` events, renews the presence that device reported
    /// and ends that presence at once when it closes. Without it the stream carries the owner's notices only. The
    /// stream ends when the server closes it; cancel the consuming task to close it from here.
    public func events(device: String? = nil) -> AsyncThrowingStream<SyncNotice, any Error> {
        AsyncThrowingStream(bufferingPolicy: .unbounded) { continuation in
            let task = Task {
                do {
                    let query = device.map { [URLQueryItem(name: "device", value: $0), URLQueryItem(name: "client", value: "ios")] } ?? []
                    var request = try await makeRequest("GET", ["events"], query: query)
                    request.setValue("text/event-stream", forHTTPHeaderField: "Accept")
                    request.setValue(nil, forHTTPHeaderField: "Content-Type")
                    // A keepalive comes every 25 s; a minute of silence is a dead connection.
                    request.timeoutInterval = 60
                    let (bytes, response) = try await retryingAuthorization(for: request) { request in
                        let (bytes, response) = try await session.impoBytes(for: request)
                        guard let http = response as? HTTPURLResponse else { throw InstantClientError.invalidResponse }
                        guard (200..<300).contains(http.statusCode) else {
                            var data = Data()
                            for try await byte in bytes {
                                data.append(byte)
                                if data.count > 65_536 { break }
                            }
                            throw decodeError(data: data, statusCode: http.statusCode)
                        }
                        return (bytes, response)
                    }
                    guard (response as? HTTPURLResponse)?.value(forHTTPHeaderField: "content-type")?.lowercased().contains("text/event-stream") == true else {
                        throw StreamProtocolError.unsupportedStream
                    }
                    var parser = SSEParser(maximumEventBytes: 65_536)
                    for try await byte in bytes {
                        try Task.checkCancellation()
                        if let event = try parser.feedEvent(byte: byte), let notice = try SyncNotice.decode(event) {
                            continuation.yield(notice)
                        }
                    }
                    continuation.finish()
                } catch {
                    continuation.finish(throwing: error)
                }
            }
            continuation.onTermination = { @Sendable _ in task.cancel() }
        }
    }
}

extension InstantClient {
    /// `PUT /presence/:deviceId` (contracts/sync.md, Presence): this device is active or not, and the session on
    /// screen. It is the person's presence, whatever space is open.
    public func reportPresence(deviceId: String, _ presence: DevicePresence) async throws {
        let viewing: JSONValue = presence.viewing.map { .object(["sessionId": .string($0)]) } ?? .null
        var request = try await makeRequest("PUT", ["presence", deviceId])
        request.httpBody = try JSONEncoder().encode(JSONValue.object(["active": .bool(presence.active), "viewing": viewing]))
        let (data, response) = try await authorizedData(for: request)
        guard let http = response as? HTTPURLResponse else { throw InstantClientError.invalidResponse }
        guard (200..<300).contains(http.statusCode) else { throw decodeError(data: data, statusCode: http.statusCode) }
    }
}
