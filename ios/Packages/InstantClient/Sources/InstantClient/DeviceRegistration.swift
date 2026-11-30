import Foundation

/// The registration of this iPhone that the app holds for one account (contracts/client-protocol.md, Device tools).
///
/// The device connection registers and keeps the result. A send reads the held id instead of registering again, so
/// it makes one request. It registers first only when nothing is held for the account, or when the capabilities
/// changed since the held registration. Android keeps the same rule in `DeviceCoordinator.synchronizeRegistration`.
public struct HeldDeviceRegistration: Equatable, Sendable {
    /// The server and the signed-in identity the registration belongs to.
    public let scope: String
    public let deviceID: String
    /// The capabilities that registration sent, in the order the app lists them.
    public let tools: [String]

    public init(scope: String, deviceID: String, tools: [String]) {
        self.scope = scope
        self.deviceID = deviceID
        self.tools = tools
    }

    /// The id a send can use without a request: the held one, when it belongs to `scope` and registered `tools`.
    /// Nil means register first. Another account's id is never returned.
    public static func usableID(_ held: HeldDeviceRegistration?, scope: String, tools: [String]) -> String? {
        guard let held, held.scope == scope, held.tools == tools else { return nil }
        return held.deviceID
    }
}
