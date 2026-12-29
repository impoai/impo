import Foundation

/// A Call already running on the account (contracts/client-protocol.md, Call).
public struct CallState: Decodable, Equatable, Sendable {
    public let startedAt: String
    public let apps: Int
}

/// Where to open the Call socket, within `expiresIn` seconds. The socket speaks the Gadget Live protocol
/// without the gadget messages, so `GadgetLiveMessage` and `GadgetLiveState` fold it.
public struct CallTicket: Decodable, Equatable, Sendable {
    public let url: String
    public let ticket: String
    public let expiresIn: Int
    public let call: CallState?

    public func socketURL(client: String) -> URL? {
        guard var components = URLComponents(string: url) else { return nil }
        components.queryItems = [URLQueryItem(name: "ticket", value: ticket), URLQueryItem(name: "client", value: client)]
        return components.url
    }
}

public extension InstantClient {
    /// A ticket for a Call with the agent from Main Chat; it joins the Call already running, if any.
    func callTicket(taskId: String? = nil) async throws -> CallTicket {
        try await send("POST", ["calls"], body: .object(taskId.map { ["taskId": .string($0)] } ?? [:]))
    }
}

/// A finished Call as Main Chat shows it, from a user message's `data-impo-call` part.
public struct CallRecord: Equatable, Sendable {
    public let startedAt: String
    public let endedAt: String
    public let transcript: [CallTranscriptLine]

    public init(startedAt: String, endedAt: String, transcript: [CallTranscriptLine]) {
        self.startedAt = startedAt; self.endedAt = endedAt; self.transcript = transcript
    }

    /// Nil for anything that is not a complete Call part; unknown speakers are left out.
    public init?(_ data: JSONValue?) {
        guard let data, let startedAt = data["startedAt"]?.string, let endedAt = data["endedAt"]?.string,
              case .array(let lines)? = data["transcript"] else { return nil }
        self.init(startedAt: startedAt, endedAt: endedAt, transcript: lines.compactMap { line in
            guard let who = line["who"]?.string, who == "person" || who == "agent", let text = line["text"]?.string else { return nil }
            return CallTranscriptLine(fromAgent: who == "agent", text: text)
        })
    }
}

/// One line of a Call transcript: the person's words or the agent's.
public struct CallTranscriptLine: Equatable, Sendable {
    public let fromAgent: Bool
    public let text: String

    public init(fromAgent: Bool, text: String) {
        self.fromAgent = fromAgent
        self.text = text
    }
}

public extension GadgetLiveState {
    /// Why a Call ended, in the person's terms.
    static func callEndedLabel(_ reason: String?) -> String {
        switch reason {
        case "voice": return String(localized: "Ended by voice", bundle: .module)
        case "app", "ended", "unavailable", nil: return String(localized: "Call ended", bundle: .module)
        case "max_duration": return String(localized: "Reached the 15 minute limit", bundle: .module)
        case "no_app": return String(localized: "Ended: nobody was listening", bundle: .module)
        case "brain_lost", "brain_unavailable": return String(localized: "Calls are unavailable right now", bundle: .module)
        case "connection_lost", "live_lost": return String(localized: "The call dropped. Check your connection and call again.", bundle: .module)
        case "admin": return String(localized: "Ended by Impo", bundle: .module)
        case let other?: return String(localized: "Ended: \(String(describing: other.replacingOccurrences(of: "_", with: " ")))", bundle: .module)
        }
    }
}

/// A page must have an existing conversation. Family Calls remain unavailable.
public struct ConversationCallTarget: Equatable, Sendable {
    public let taskId: String?
    public let name: String

    public static func page(mainChat: Bool = false, taskId: String? = nil, name: String, family: Bool = false) -> Self? {
        guard !family, mainChat || taskId?.isEmpty == false else { return nil }
        return Self(taskId: mainChat ? nil : taskId, name: name)
    }
}
