import Foundation

/// A credential a device of the account holds on its own (contracts/echo-sessions.md, Device credentials).
/// The secret is returned once by the server and never again.
public struct DeviceCredential: Decodable, Sendable, Equatable {
    public let id: String
    public let device: String
    public let token: String
}

public extension InstantClient {
    /// Mints a credential for a device of this account; only a signed-in session may.
    func createDeviceCredential(device: String = "watch") async throws -> DeviceCredential {
        try await send("POST", ["devices", "credentials"], body: .object(["device": .string(device)]))
    }
    /// Revokes every live credential of one device kind (sign-out, a lost watch).
    func revokeDeviceCredentials(device: String = "watch") async throws -> Int {
        struct Receipt: Decodable { let revoked: Int }
        let receipt: Receipt = try await send("DELETE", ["devices", "credentials"], query: [URLQueryItem(name: "device", value: device)])
        return receipt.revoked
    }
}
