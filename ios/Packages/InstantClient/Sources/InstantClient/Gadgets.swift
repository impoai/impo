import Foundation

/// A city inferred from the connection IP. The map circle communicates approximation, not measured accuracy.
public struct GadgetLocation: Codable, Equatable, Sendable {
    public let source: String
    public let city: String
    public let region: String?
    public let country: String
    public let latitude: Double
    public let longitude: Double
    public let at: String
    public static let mapRadius: Double = 25_000
    public var label: String? {
        guard source == "ip", !city.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty, country.count == 2 else { return nil }
        return String(localized: "Near \(String(describing: city)), \(String(describing: country))", bundle: .module)
    }
    public var showsPin: Bool {
        label != nil && latitude.isFinite && longitude.isFinite && abs(latitude) <= 90 && abs(longitude) <= 180
    }
}

/// A gadget paired to the signed-in account, as the gadget gateway last saw it.
public struct Gadget: Codable, Equatable, Identifiable, Sendable {
    public let pairingId: String
    /// Empty until the gadget has connected once.
    public let nodeId: String
    public let name: String
    public let platform: String?
    public let version: String?
    public let location: GadgetLocation?
    public var locationLabel: String? { location?.label }
    public let online: Bool
    public let conversation: GadgetConversation?
    public let capabilities: [String: JSONValue]?
    /// Every command the gadget accepts, in the gateway's order; absent on older servers.
    public let commands: [GadgetCommandInfo]?
    public let events: [GadgetEvent]?
    public let instructions: String?
    /// "official" or "custom" (contracts/gadget-identity.md). Older servers omit it: the gadget is not set up.
    public let origin: String?
    /// The bound product; nil when the gadget is not set up.
    public let product: GadgetProduct?
    /// "dev" or "production"; official gadgets only.
    public let environment: String?
    /// The Live session on the gadget right now; absent on older servers.
    public let live: GadgetLive?
    /// Whether this account owns the gadget or uses it as a member (contracts/gadget-sharing.md);
    /// absent on older servers and in the gateway's answers to an edit.
    public private(set) var share: GadgetShare?
    public var isOfficial: Bool { origin == "official" }
    /// A gadget with a known origin and a bound product. Unknown origins and missing fields are not set up.
    public var isSetUp: Bool { product != nil && (origin == "official" || origin == "custom") }
    /// "Impo Desk · Official · Dev", "Impo Desk · Official", "Lamp · Custom" or "Custom · Not set up".
    public var originLabel: String {
        guard isSetUp, let product else { return String(localized: "Custom · Not set up", bundle: .module) }
        guard isOfficial else { return "\(product.name) · Custom" }
        return ([product.name, String(localized: "Official", bundle: .module), environment == "dev" ? String(localized: "Dev", bundle: .module) : nil] as [String?]).compactMap { $0 }.joined(separator: " · ")
    }
    public var connectionLabel: String { online ? String(localized: "Connected", bundle: .module) : hasConnected ? String(localized: "Offline", bundle: .module) : String(localized: "Awaiting connection", bundle: .module) }
    public var id: String { pairingId }
    /// Whether the gadget has ever reached Impo with this pairing.
    public var hasConnected: Bool { !nodeId.isEmpty }

    /// An edit's answer comes from the gateway without `share`: the list keeps the one it had.
    public func keepingShare(of previous: Gadget) -> Gadget {
        var gadget = self
        if gadget.share == nil { gadget.share = previous.share }
        return gadget
    }
}

/// The server keeps the existing route identifier so older installed clients still work.
public struct GadgetConversation: Codable, Equatable, Sendable {
    public let taskId: String
}

public struct GadgetProduct: Codable, Equatable, Sendable {
    public let id: String
    public let name: String
}

/// One command a gadget accepts. `prototype` is the server's monospace text
/// (`head.move(\n  yaw?: number -120…120,\n  …\n) → {yaw: number, pitch: number}`): shown as given.
public struct GadgetCommandInfo: Codable, Equatable, Sendable {
    public let name: String
    public let description: String
    public let prototype: String
}

public struct GadgetEvent: Codable, Equatable, Sendable {
    public let name: String
    public let description: String
}

/// Credentials the server issues for one gadget. They go to the gadget over the
/// encrypted BLE setup session and are not stored on the phone.
public struct GadgetPairingRecord: Decodable, Equatable, Sendable {
    public let pairingId: String
    public let accessToken: String
    public let refreshToken: String
    public let apiURL: String
    public let noiseHost: String

    public func provisioning(ssid: String, password: String) -> GadgetProvisioning {
        GadgetProvisioning(ssid: ssid, password: password, accessToken: accessToken, refreshToken: refreshToken, apiURL: apiURL, noiseHost: noiseHost)
    }
}

/// A Wi-Fi network the gadget can see.
public struct GadgetNetwork: Decodable, Equatable, Identifiable, Sendable {
    public let ssid: String
    public let rssi: Int
    public let secure: Bool
    public var id: String { ssid }
}

public struct GadgetList: Decodable, Sendable {
    public let gadgets: [Gadget]
    public let incomplete: Bool?
}
private struct GadgetRemoval: Decodable {}

public extension InstantClient {
    func gadgets() async throws -> [Gadget] {
        try await gadgetList().gadgets
    }

    func gadgetList() async throws -> GadgetList {
        try await send("GET", ["gadgets"])
    }

    /// Opens or resumes the same conversation used by this gadget's messages and events.
    func openGadgetConversation(pairingId: String) async throws -> GadgetConversation {
        try await send("POST", ["gadgets", "pairings", pairingId, "conversation"], body: .object([:]))
    }

    /// Issues credentials for one new gadget on the signed-in account. `name` labels
    /// the gadget in the list until it connects and reports its own.
    func createGadgetPairing(name: String? = nil) async throws -> GadgetPairingRecord {
        try await send("POST", ["gadgets", "pairings"], body: .object(name.map { ["name": .string(String($0.prefix(64)))] } ?? [:]))
    }

    /// Saves this account's display name without changing the device or its conversation.
    func renameGadget(pairingId: String, name: String) async throws -> Gadget {
        try await send("PATCH", ["gadgets", "pairings", pairingId], body: .object(["name": .string(name)]))
    }

    /// Unpairs a gadget: its credentials stop working and it is disconnected.
    func removeGadget(pairingId: String) async throws {
        let _: GadgetRemoval = try await send("DELETE", ["gadgets", "pairings", pairingId])
    }
}

/// Where a message of a gadget conversation came from (contracts/gadget-conversation.md).
/// An origin that does not fit its message's role, or that this client does not know, is nil:
/// the message shows as the ordinary message it carries.
public enum GadgetOrigin: Equatable, Sendable {
    /// Said to the gadget; the user message's text is the transcript.
    case voice
    /// A gadget event; the user message's text is `label`.
    case event(name: String, label: String)
    /// A Live session that ended; the user message's text is empty.
    case liveSession(startedAt: String, endedAt: String, transcript: [GadgetTranscriptLine])
    /// The gadget spoke this assistant reply.
    case spoken

    public init?(_ data: JSONValue?, role: String) {
        guard let data else { return nil }
        switch (role, data["origin"]?.string) {
        case ("user", "voice"): self = .voice
        case ("user", "event"):
            guard let name = data["name"]?.string, let label = data["label"]?.string else { return nil }
            self = .event(name: name, label: label)
        case ("user", "live_session"):
            guard let startedAt = data["startedAt"]?.string, let endedAt = data["endedAt"]?.string,
                  case .array(let lines)? = data["transcript"] else { return nil }
            self = .liveSession(startedAt: startedAt, endedAt: endedAt, transcript: lines.compactMap { line in
                guard let who = line["who"]?.string, who == "person" || who == "gadget", let text = line["text"]?.string else { return nil }
                return GadgetTranscriptLine(fromGadget: who == "gadget", text: text)
            })
        case ("assistant", "spoken"): self = .spoken
        default: return nil
        }
    }
}

/// One line of a Live session transcript: the person's words or the gadget's.
public struct GadgetTranscriptLine: Equatable, Sendable {
    public let fromGadget: Bool
    public let text: String

    public init(fromGadget: Bool, text: String) {
        self.fromGadget = fromGadget
        self.text = text
    }
}

/// What the composer's Live tile does with the account's gadgets (docs/composer.md).
public enum GadgetLiveChoice: Equatable, Sendable {
    /// Exactly one gadget is online: start or join its Live.
    case start(Gadget)
    /// Several are online: the person picks one, in this order.
    case pick([Gadget])
    case noneOnline
    case nonePaired

    public init(_ gadgets: [Gadget]) {
        let online = gadgets.filter(\.online)
        switch online.count {
        case 0: self = gadgets.isEmpty ? .nonePaired : .noneOnline
        case 1: self = .start(online[0])
        // A running Live first: joining it is the likely intent.
        default: self = .pick(online.filter { $0.live != nil } + online.filter { $0.live == nil })
        }
    }

    public static let noneOnlineNotice = String(localized: "None of your gadgets is online.", bundle: .module)
    public static let nonePairedNotice = String(localized: "Pair a gadget to go Live with it.", bundle: .module)
}
