import Foundation

public struct OutgoingDelivery: Codable, Equatable, Sendable {
    public enum Phase: String, Codable, Sendable { case preparing, sending, failed, accepted }
    public var scope: String
    public var clientId: String
    public var text: String
    public var phase: Phase = .preparing
    public var attempt: Int = 0
    public var receiptKey: String?
    public var serverMessageId: String?
    public var failureCode: String?
    public var retryable: Bool = false
    public var canRetry: Bool { phase == .failed && retryable }

    /// What a row shows for this delivery (contracts/outgoing-delivery.md, "Impo rows keep their height across a send").
    public enum Presentation: Equatable, Sendable {
        /// Nothing: the message is accepted.
        case none
        /// A small indicator beside the bubble that adds no height; nothing is drawn under the bubble.
        case indicator
        /// The inline reason under the bubble, with Retry when allowed. Only a failed record has it.
        case line
    }

    /// Preparing and sending never add a line, so acceptance leaves the row's height unchanged.
    public var presentation: Presentation {
        switch phase {
        case .preparing, .sending: .indicator
        case .failed: .line
        case .accepted: .none
        }
    }

    /// Whether Thinking… shows below a conversation. It appears as soon as one's own message is preparing or
    /// sending and stays while the reply runs, so acceptance adds no row (contracts/outgoing-delivery.md,
    /// "Impo rows keep their height across a send"). `outgoing` is the phase of the message being sent, if any.
    public static func showsThinking(outgoing: Phase?, running: Bool) -> Bool {
        running || outgoing == .preparing || outgoing == .sending
    }

    public init(scope: String, clientId: String, text: String) {
        self.scope = scope; self.clientId = clientId; self.text = text
    }
    public struct Event: Decodable, Sendable {
        public enum Kind: String, Decodable, Sendable { case attemptStarted, attemptFailed, receiptAccepted, messageObserved, restored, dismissed }
        public var type: Kind
        public var scope: String
        public var clientId: String
        public var attempt: Int?
        public var code: String?
        public var retryable: Bool?
        public var receiptKey: String?
        public var serverMessageId: String?
        public var messageId: String?
        public var role: String?
        public var messageClientId: String?
        public var messageReceiptKey: String?
        public init(_ type: Kind, scope: String, clientId: String, attempt: Int? = nil, code: String? = nil,
                    retryable: Bool? = nil, receiptKey: String? = nil, serverMessageId: String? = nil,
                    messageId: String? = nil, role: String? = nil, messageClientId: String? = nil) {
            self.type = type; self.scope = scope; self.clientId = clientId; self.attempt = attempt; self.code = code
            self.retryable = retryable; self.receiptKey = receiptKey; self.serverMessageId = serverMessageId
            self.messageId = messageId; self.role = role; self.messageClientId = messageClientId
        }
    }
    public struct Message: Decodable, Sendable {
        public var scope: String
        public var id: String
        public var role: String
        public var clientId: String?
        public var receiptKey: String?
        public init(scope: String, id: String, role: String, clientId: String? = nil, receiptKey: String? = nil) {
            self.scope = scope; self.id = id; self.role = role; self.clientId = clientId; self.receiptKey = receiptKey
        }
    }
    public func matches(_ message: Message) -> Bool {
        message.scope == scope && message.role == "user" && (message.clientId == clientId
            || (serverMessageId != nil && message.id == serverMessageId)
            || (receiptKey != nil && message.receiptKey == receiptKey))
    }
    public func reduced(_ event: Event) -> Self? {
        guard event.scope == scope, event.clientId == clientId else { return self }
        var next = self
        switch event.type {
        case .attemptStarted:
            guard (phase == .preparing || canRetry), let attempt = event.attempt, attempt > self.attempt else { return self }
            next.phase = .sending; next.attempt = attempt; next.failureCode = nil; next.retryable = false
        case .attemptFailed:
            guard phase != .accepted, event.attempt == attempt else { return self }
            next.phase = .failed; next.failureCode = event.code; next.retryable = event.retryable == true
        case .receiptAccepted:
            guard phase != .accepted else { return self }
            next.phase = .accepted; next.receiptKey = event.receiptKey
            next.serverMessageId = event.serverMessageId ?? serverMessageId; next.failureCode = nil; next.retryable = false
        case .messageObserved:
            guard let id = event.messageId, matches(Message(scope: event.scope, id: id, role: event.role ?? "",
                clientId: event.messageClientId, receiptKey: event.messageReceiptKey)) else { return self }
            next.serverMessageId = id
        case .restored:
            if phase == .preparing || phase == .sending { next.phase = .failed; next.failureCode = "unconfirmed"; next.retryable = true }
        case .dismissed: return phase == .failed ? nil : self
        }
        return next
    }
    public mutating func apply(_ kind: Event.Kind, attempt: Int? = nil, code: String? = nil, retryable: Bool? = nil,
                               receiptKey: String? = nil, serverMessageId: String? = nil) {
        self = reduced(Event(kind, scope: scope, clientId: clientId, attempt: attempt, code: code, retryable: retryable,
            receiptKey: receiptKey, serverMessageId: serverMessageId)) ?? self
    }
    public struct Projection: Codable, Equatable, Sendable {
        public var localVisible: Bool
        public var matchedServerId: String?
        public var visibleUserRows: Int
        public var attachedPhase: Phase?
    }
    public static func project(activeScope: String, outgoing: Self?, canonical: [Message]) -> Projection {
        let rows = canonical.filter { $0.scope == activeScope }
        let visible = outgoing.flatMap { $0.scope == activeScope ? $0 : nil }
        let matched = visible.flatMap { state in rows.first { state.matches($0) } }
        let local = visible != nil && matched == nil
        return Projection(localVisible: local, matchedServerId: matched?.id,
            visibleUserRows: rows.filter { $0.role == "user" }.count + (local ? 1 : 0), attachedPhase: visible?.phase)
    }
}
