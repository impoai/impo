import Foundation

/// A gadget paired to the signed-in account, as the gadget gateway last saw it.
public struct Gadget: Decodable, Equatable, Identifiable, Sendable {
    public let pairingId: String
    /// Empty until the gadget has connected once.
    public let nodeId: String
    public let name: String
    public let platform: String?
    public let version: String?
    public let online: Bool
    public let conversation: GadgetConversation?
    public let capabilities: [String: JSONValue]?
    public let events: [GadgetEvent]?
    public let instructions: String?
    /// "official" or "custom" (contracts/gadget-identity.md). Older servers omit it: the gadget is not set up.
    public let origin: String?
    /// The bound product; nil when the gadget is not set up.
    public let product: GadgetProduct?
    /// "dev" or "production"; official gadgets only.
    public let environment: String?
    public var isOfficial: Bool { origin == "official" }
    /// A gadget with a known origin and a bound product. Unknown origins and missing fields are not set up.
    public var isSetUp: Bool { product != nil && (origin == "official" || origin == "custom") }
    /// "Impo Desk · Official · Dev", "Impo Desk · Official", "Lamp · Custom" or "Custom · Not set up".
    public var originLabel: String {
        guard isSetUp, let product else { return "Custom · Not set up" }
        guard isOfficial else { return "\(product.name) · Custom" }
        return ([product.name, "Official", environment == "dev" ? "Dev" : nil] as [String?]).compactMap { $0 }.joined(separator: " · ")
    }
    public var connectionLabel: String { online ? "Connected" : hasConnected ? "Offline" : "Awaiting connection" }
    public var id: String { pairingId }
    /// Whether the gadget has ever reached Impo with this pairing.
    public var hasConnected: Bool { !nodeId.isEmpty }
}

/// The server keeps the existing route identifier so older installed clients still work.
public struct GadgetConversation: Decodable, Equatable, Sendable {
    public let taskId: String
}

public struct GadgetProduct: Decodable, Equatable, Sendable {
    public let id: String
    public let name: String
}

public struct GadgetEvent: Decodable, Equatable, Sendable {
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

private struct GadgetList: Decodable { let gadgets: [Gadget] }
private struct GadgetRemoval: Decodable {}

public extension InstantClient {
    func gadgets() async throws -> [Gadget] {
        let list: GadgetList = try await send("GET", ["gadgets"])
        return list.gadgets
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
