import Foundation

/// A Live session running on a gadget (contracts/client-protocol.md, Gadget Live).
public struct GadgetLive: Codable, Equatable, Sendable {
    /// "app" or "gadget": who started it.
    public let by: String
    public let startedAt: String
    public let apps: Int
}

/// Where to open the Live socket, within `expiresIn` seconds.
public struct GadgetLiveTicket: Decodable, Equatable, Sendable {
    public let url: String
    public let ticket: String
    public let nodeId: String
    public let expiresIn: Int
    public let live: GadgetLive?

    public func socketURL(client: String) -> URL? {
        guard var components = URLComponents(string: url) else { return nil }
        components.queryItems = [URLQueryItem(name: "ticket", value: ticket), URLQueryItem(name: "client", value: client)]
        return components.url
    }
}

public extension InstantClient {
    /// A ticket for this gadget's Live: issued only while the gadget is online.
    func gadgetLiveTicket(pairingId: String) async throws -> GadgetLiveTicket {
        try await send("POST", ["gadgets", "pairings", pairingId, "live"], body: .object([:]))
    }
}

/// One line of the Live transcript.
public struct GadgetLiveEntry: Decodable, Equatable, Identifiable, Sendable {
    public let at: Double
    /// "you", "live", "gadget" or "agent".
    public let who: String
    public let text: String
    public var id: String { "\(at)-\(who)-\(text.hashValue)" }

    public init(at: Double, who: String, text: String) { self.at = at; self.who = who; self.text = text }
}

/// One action during the Live: a gadget command or the agent, updated in place.
public struct GadgetLiveTool: Decodable, Equatable, Identifiable, Sendable {
    public let id: String
    /// "gadget" or "agent".
    public var lane: String
    public var name: String
    public var args: [String: JSONValue]?
    /// "running", "done", "failed" or "cancelled".
    public var state: String
    public var text: String?
    public var ms: Int?

    public var task: String? { if case .string(let value)? = args?["task"] { return value } else { return nil } }
}

/// One message from the gateway's Live socket. Audio frames are `type == "audio"` with `data` base64 PCM.
public struct GadgetLiveMessage: Decodable, Sendable {
    public struct Snapshot: Decodable, Sendable {
        public let by: String?
        public let startedAt: Double?
        public let model: String?
        enum CodingKeys: String, CodingKey { case by, startedAt = "started_at", model }
    }
    public let type: String
    public let text: String?
    public let data: String?
    public let name: String?
    public let value: JSONValue?
    public let event: [String: JSONValue]?
    public let id: String?
    public let lane: String?
    public let state: String?
    public let ms: Int?
    public let args: [String: JSONValue]?
    public let reason: String?
    public let on: Bool?
    public let yours: Bool?
    public let free: Bool?
    public let phase: String?
    public let live: Snapshot?
    public let readings: [String: JSONValue]?
    public let transcript: [GadgetLiveEntry]?
    public let tools: [GadgetLiveTool]?
    public let maxMs: Int?
    public let mic: Bool?

    enum CodingKeys: String, CodingKey {
        case type, text, name, value, id, lane, state, ms, args, reason, on, yours, free, phase, live, readings, transcript, tools, mic
        case data, maxMs = "max_ms"
    }

    public init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        type = try container.decode(String.self, forKey: .type)
        text = try container.decodeIfPresent(String.self, forKey: .text)
        name = try container.decodeIfPresent(String.self, forKey: .name)
        value = try container.decodeIfPresent(JSONValue.self, forKey: .value)
        id = try container.decodeIfPresent(String.self, forKey: .id)
        lane = try container.decodeIfPresent(String.self, forKey: .lane)
        state = try container.decodeIfPresent(String.self, forKey: .state)
        ms = try container.decodeIfPresent(Int.self, forKey: .ms)
        args = try container.decodeIfPresent([String: JSONValue].self, forKey: .args)
        reason = try container.decodeIfPresent(String.self, forKey: .reason)
        on = try container.decodeIfPresent(Bool.self, forKey: .on)
        yours = try container.decodeIfPresent(Bool.self, forKey: .yours)
        free = try container.decodeIfPresent(Bool.self, forKey: .free)
        phase = try container.decodeIfPresent(String.self, forKey: .phase)
        live = try container.decodeIfPresent(Snapshot.self, forKey: .live)
        readings = try container.decodeIfPresent([String: JSONValue].self, forKey: .readings)
        transcript = try container.decodeIfPresent([GadgetLiveEntry].self, forKey: .transcript)
        tools = try container.decodeIfPresent([GadgetLiveTool].self, forKey: .tools)
        maxMs = try container.decodeIfPresent(Int.self, forKey: .maxMs)
        mic = try container.decodeIfPresent(Bool.self, forKey: .mic)
        // "data" is base64 audio on audio frames and an object on events.
        if type == "audio" { data = try container.decodeIfPresent(String.self, forKey: .data); event = nil }
        else { data = nil; event = try? container.decodeIfPresent([String: JSONValue].self, forKey: .data) }
    }
}

/// The Live as the app shows it, folded from the socket's messages. Pure, so it is tested without a device.
public struct GadgetLiveState: Equatable, Sendable {
    public enum Phase: String, Sendable { case connecting, listening, thinking, speaking, ended }
    public enum Mic: Sendable { case mine, taken, free }

    public var phase: Phase = .connecting
    public var name = ""
    public var by: String?
    public var startedAt: Double?
    public var maxMs = 15 * 60_000
    public var readings: [String: JSONValue] = [:]
    public var transcript: [GadgetLiveEntry] = []
    public var tools: [GadgetLiveTool] = []
    /// What the person is saying, so far this turn.
    public var heard = ""
    /// What the live voice is saying, so far this turn.
    public var said = ""
    public var mic: Mic = .free
    public var latencyMs: Int?
    public var endedReason: String?

    public init() {}

    private static let transcriptKeep = 100

    private mutating func push(_ who: String, _ text: String, now: Double) {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        transcript.append(GadgetLiveEntry(at: now, who: who, text: trimmed))
        if transcript.count > Self.transcriptKeep { transcript.removeFirst(transcript.count - Self.transcriptKeep) }
    }

    /// Folds one message in. Unknown messages change nothing; nothing reopens an ended Live.
    public mutating func apply(_ message: GadgetLiveMessage, now: Double = Date().timeIntervalSince1970 * 1000) {
        switch message.type {
        case "snapshot":
            phase = Phase(rawValue: message.phase ?? "") ?? .connecting
            if message.phase == "starting" { phase = .connecting }
            if let value = message.name { name = value }
            by = message.live?.by
            startedAt = message.live?.startedAt
            if let value = message.maxMs { maxMs = value }
            readings = message.readings ?? [:]
            transcript = message.transcript ?? []
            tools = message.tools ?? []
            mic = message.mic == true ? .mine : .free
        case "phase":
            if phase != .ended, let next = Phase(rawValue: message.phase ?? "") { phase = next }
        case "heard":
            heard += message.text ?? ""
            said = ""
        case "said":
            push("you", heard, now: now)
            heard = ""
            said += message.text ?? ""
        case "turn":
            push("you", heard, now: now)
            push("live", said, now: now)
            heard = ""; said = ""
            if phase != .ended { phase = .listening }
        case "interrupted":
            if !said.trimmingCharacters(in: .whitespaces).isEmpty { push("live", "\(said.trimmingCharacters(in: .whitespacesAndNewlines)) …", now: now) }
            said = ""
            if phase != .ended { phase = .listening }
        case "typed":
            push("you", message.text ?? "", now: now)
        case "stream":
            if let key = message.name, let value = message.value { readings[key] = value }
        case "event":
            let details = message.event.flatMap { $0.isEmpty ? nil : Self.describe(.object($0)) }
            push("gadget", [message.name ?? "", details].compactMap { $0 }.joined(separator: " "), now: now)
        case "tool":
            guard let id = message.id, let lane = message.lane, let state = message.state else { return }
            if let index = tools.firstIndex(where: { $0.id == id }) {
                var tool = tools[index]
                tool.state = state
                if let value = message.name { tool.name = value }
                if let value = message.args { tool.args = value }
                if let value = message.text { tool.text = value }
                if let value = message.ms { tool.ms = value }
                tools[index] = tool
            } else {
                tools.append(GadgetLiveTool(id: id, lane: lane, name: message.name ?? "", args: message.args, state: state, text: message.text, ms: message.ms))
                if tools.count > 40 { tools.removeFirst(tools.count - 40) }
            }
            if lane == "agent", state == "done", let text = message.text { push("agent", text, now: now) }
        case "mic":
            mic = message.yours == true ? .mine : message.free == true ? .free : .taken
        case "latency":
            if let value = message.ms { latencyMs = value }
        case "live":
            if message.on == false { phase = .ended; endedReason = message.reason ?? "ended" }
        default:
            break
        }
    }

    public func runningTools(lane: String) -> [GadgetLiveTool] { tools.filter { $0.lane == lane && $0.state == "running" } }

    /// A reading or a value, as a short label.
    public static func describe(_ value: JSONValue) -> String {
        switch value {
        case .string(let text): return text
        case .number(let number): return number == number.rounded() && abs(number) < 1e15 ? String(Int(number)) : String(number)
        case .bool(let flag): return flag ? "yes" : "no"
        case .null: return "—"
        case .array(let items): return "[" + items.map(describe).joined(separator: ", ") + "]"
        case .object(let fields): return fields.keys.sorted().map { "\($0) \(describe(fields[$0]!))" }.joined(separator: ", ")
        }
    }

    /// Why a Live ended, in the person's terms. The same words as the Web client.
    public static func endedLabel(_ reason: String?) -> String {
        switch reason {
        case "voice": return String(localized: "Ended by voice", bundle: .module)
        case "app", nil: return String(localized: "Ended", bundle: .module)
        case "gadget": return String(localized: "Ended on the gadget", bundle: .module)
        case "gadget_offline": return String(localized: "The gadget went offline", bundle: .module)
        case "max_duration": return String(localized: "Reached the 15 minute limit", bundle: .module)
        case "no_app": return String(localized: "Ended: nobody was listening", bundle: .module)
        case "brain_lost", "brain_unavailable": return String(localized: "Live is unavailable right now", bundle: .module)
        case "admin": return String(localized: "Ended by Impo", bundle: .module)
        case let other?: return String(localized: "Ended: \(String(describing: other.replacingOccurrences(of: "_", with: " ")))", bundle: .module)
        }
    }
}
