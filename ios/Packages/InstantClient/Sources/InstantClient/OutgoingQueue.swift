import Foundation

public struct OutgoingQueue: Equatable, Sendable {
    public static let unconfirmedLimit = 50

    public struct Entry: Codable, Equatable, Sendable {
        public var clientId: String
        public var phase: OutgoingDelivery.Phase
        public var retryable: Bool

        public init(clientId: String, phase: OutgoingDelivery.Phase = .preparing, retryable: Bool = false) {
            self.clientId = clientId; self.phase = phase; self.retryable = retryable
        }

        public init(_ delivery: OutgoingDelivery) {
            self.init(clientId: delivery.clientId, phase: delivery.phase, retryable: delivery.retryable)
        }

        public init(from decoder: any Decoder) throws {
            let container = try decoder.container(keyedBy: CodingKeys.self)
            clientId = try container.decode(String.self, forKey: .clientId)
            phase = try container.decode(OutgoingDelivery.Phase.self, forKey: .phase)
            retryable = try container.decodeIfPresent(Bool.self, forKey: .retryable) ?? false
        }
    }

    public private(set) var entries: [Entry]
    public let unconfirmedLimit: Int

    public init(_ entries: [Entry] = [], unconfirmedLimit: Int = OutgoingQueue.unconfirmedLimit) {
        self.entries = entries; self.unconfirmedLimit = unconfirmedLimit
    }

    public init(deliveries: [OutgoingDelivery], unconfirmedLimit: Int = OutgoingQueue.unconfirmedLimit) {
        self.init(deliveries.map(Entry.init), unconfirmedLimit: unconfirmedLimit)
    }

    public var order: [String] { entries.map(\.clientId) }
    public var unconfirmed: Int { entries.filter { $0.phase != .accepted }.count }
    public var canSend: Bool { unconfirmed < unconfirmedLimit }

    public var next: String? {
        guard !entries.contains(where: { $0.phase == .sending }) else { return nil }
        return entries.first { $0.phase == .preparing }?.clientId
    }

    public func phase(of clientId: String) -> OutgoingDelivery.Phase? { index(clientId).map { entries[$0].phase } }

    @discardableResult
    public mutating func capture(_ clientId: String) -> Bool {
        guard canSend, index(clientId) == nil else { return false }
        entries.append(Entry(clientId: clientId))
        return true
    }

    @discardableResult
    public mutating func start(_ clientId: String) -> Bool {
        guard next == clientId, let index = index(clientId) else { return false }
        entries[index].phase = .sending
        entries[index].retryable = false
        return true
    }

    @discardableResult
    public mutating func fail(_ clientId: String, retryable: Bool = true) -> Bool {
        guard let index = index(clientId), entries[index].phase == .sending else { return false }
        entries[index].phase = .failed
        entries[index].retryable = retryable
        return true
    }

    @discardableResult
    public mutating func accept(_ clientId: String) -> Bool {
        guard let index = index(clientId), entries[index].phase == .sending || entries[index].phase == .failed else { return false }
        entries[index].phase = .accepted
        entries[index].retryable = false
        return true
    }

    @discardableResult
    public mutating func retry(_ clientId: String) -> Bool {
        guard let index = index(clientId), entries[index].phase == .failed, entries[index].retryable else { return false }
        return requeue(clientId)
    }

    @discardableResult
    public mutating func requeue(_ clientId: String) -> Bool {
        guard let index = index(clientId), entries[index].phase == .failed else { return false }
        var entry = entries.remove(at: index)
        entry.phase = .preparing
        entry.retryable = false
        entries.append(entry)
        return true
    }

    @discardableResult
    public mutating func dismiss(_ clientId: String) -> Bool {
        guard let index = index(clientId), entries[index].phase == .failed else { return false }
        entries.remove(at: index)
        return true
    }

    public mutating func restore(keeping waiting: Set<String> = []) {
        for index in entries.indices {
            let entry = entries[index]
            guard entry.phase == .sending || (entry.phase == .preparing && !waiting.contains(entry.clientId)) else { continue }
            entries[index].phase = .failed
            entries[index].retryable = true
        }
    }

    private func index(_ clientId: String) -> Int? { entries.firstIndex { $0.clientId == clientId } }
}
