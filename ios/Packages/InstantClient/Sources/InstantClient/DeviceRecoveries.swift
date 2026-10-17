import Foundation

/// An owned device read that can continue after its original device returns.
public struct DeviceRecovery: Codable, Equatable, Identifiable, Sendable {
    public enum Status: String, Codable, Sendable {
        case pending, running, completed, cancelled, expired, failed
    }
    public let id: String
    public let conversationId: String
    public let messageId: String
    public let deviceId: String
    public let toolName: String
    public let title: String
    public let detail: String
    public let status: Status
    public let createdAt: String
    public let expiresAt: String
    public let submissionId: String?

    public var isTerminal: Bool { status != .pending && status != .running }
}

public struct DeviceRecoveryContinuation: Decodable, Sendable {
    public let recovery: DeviceRecovery
    public let messageId: String
    public let submissionId: String
}

public protocol DeviceRecoveryTransport: Sendable {
    func deviceRecoveries() async throws -> [DeviceRecovery]
    func continueDeviceRecovery(id: String, deviceId: String, clientMessageId: String) async throws -> DeviceRecoveryContinuation
    func cancelDeviceRecovery(id: String) async throws -> DeviceRecovery
}

private struct DeviceRecoveryList: Decodable { let recoveries: [DeviceRecovery] }
private struct DeviceRecoveryResponse: Decodable { let recovery: DeviceRecovery }

extension InstantClient: DeviceRecoveryTransport {
    public func deviceRecoveries() async throws -> [DeviceRecovery] {
        let result: DeviceRecoveryList = try await send("GET", ["device-recoveries"])
        return result.recoveries
    }

    public func continueDeviceRecovery(id: String, deviceId: String, clientMessageId: String) async throws -> DeviceRecoveryContinuation {
        try await send("POST", ["device-recoveries", id, "continue"], body: .object([
            "deviceId": .string(deviceId), "clientMessageId": .string(clientMessageId),
        ]))
    }

    public func cancelDeviceRecovery(id: String) async throws -> DeviceRecovery {
        let result: DeviceRecoveryResponse = try await send("POST", ["device-recoveries", id, "cancel"], body: .object([:]))
        return result.recovery
    }
}
