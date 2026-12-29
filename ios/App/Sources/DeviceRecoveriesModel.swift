import Foundation
import InstantClient
import Observation

/// Product requests survive reconnects; only a foreground tap admits new work.
@MainActor @Observable
final class DeviceRecoveriesModel {
    private(set) var recoveries: [DeviceRecovery] = []
    private(set) var loading = false
    private(set) var changingID: String?
    private(set) var deviceID: String?
    private(set) var actionErrors: [String: String] = [:]
    @ObservationIgnored private let defaults: UserDefaults
    @ObservationIgnored private var scope: String?
    @ObservationIgnored private var client: (any DeviceRecoveryTransport)?
    @ObservationIgnored private var generation = UUID()
    @ObservationIgnored private var request = UUID()
    private struct UnconfirmedCommand: Codable {
        let id: String
        let previousSubmissionID: String?
    }
    private var unconfirmed: [String: UnconfirmedCommand] = [:]

    init(defaults: UserDefaults = .standard) { self.defaults = defaults }

    func configure(scope: String?, client: (any DeviceRecoveryTransport)?) {
        self.client = client
        guard self.scope != scope else { return }
        self.scope = scope; generation = UUID(); request = UUID()
        recoveries = []; loading = false; changingID = nil
        deviceID = nil; actionErrors = [:]
        if let scope {
            let prefix = scope + "|"
            unconfirmed = Dictionary(uniqueKeysWithValues: savedUnconfirmed.compactMap { key, value in
                key.hasPrefix(prefix) ? (String(key.dropFirst(prefix.count)), value) : nil
            })
        } else { unconfirmed = [:] }
    }

    func registered(deviceID: String, scope: String) {
        guard self.scope == scope else { return }
        self.deviceID = deviceID
    }

    /// Returns true when an unconfirmed attempt ended by leaving the list.
    @discardableResult func refresh() async -> Bool {
        guard let client, scope != nil, changingID == nil, !loading else { return false }
        let token = UUID(); request = token; loading = true
        defer { if request == token { loading = false } }
        do {
            let values = try await client.deviceRecoveries()
            guard request == token, !Task.isCancelled else { return false }
            recoveries = values
            // Only pending and running requests are listed. A request that left the list has ended.
            let listed = Set(values.map(\.id))
            let ended = unconfirmed.keys.filter { !listed.contains($0) }
            for id in ended { clearUnconfirmed(id) }
            actionErrors = actionErrors.filter { listed.contains($0.key) }
            for value in values where value.status == .pending {
                if let command = unconfirmed[value.id], value.submissionId != command.previousSubmissionID {
                    // The old attempt finished and is waiting for a new explicit tap.
                    clearUnconfirmed(value.id)
                }
            }
            return !ended.isEmpty
        } catch {
            // Keep the requests already shown; the next refresh tries again.
            return false
        }
    }

    func report(_ error: any Error, for id: String) {
        actionErrors[id] = Self.message(error)
    }

    func hasUnconfirmedContinuation(_ recovery: DeviceRecovery) -> Bool { unconfirmed[recovery.id] != nil }

    /// The caller registers the current installation before invoking this method.
    func continueRecovery(_ recovery: DeviceRecovery, deviceID: String, foreground: Bool, capabilityAvailable: Bool) async -> DeviceRecoveryContinuation? {
        guard let client, let scope, changingID == nil,
              let current = recoveries.first(where: { $0.id == recovery.id }),
              current.status == .pending || (current.status == .running && unconfirmed[current.id] != nil) else { return nil }
        guard foreground else { actionErrors[recovery.id] = String(localized: "Keep Impo open to continue this request."); return nil }
        guard deviceID == recovery.deviceId else { actionErrors[recovery.id] = String(localized: "Open Impo on the device where you made this request to continue."); return nil }
        guard capabilityAvailable else { actionErrors[recovery.id] = String(localized: "Review this connection on your iPhone, then continue. No permission changes automatically."); return nil }
        let epoch = generation
        request = UUID(); loading = false; changingID = recovery.id; actionErrors.removeValue(forKey: recovery.id)
        defer { if generation == epoch { changingID = nil } }
        // Save before HTTP and retain across uncertain failures and process restarts.
        // A later timeout may offer another explicit attempt. Its previous
        // submission distinguishes that tap from retries of this HTTP command.
        let key = scope + "|" + recovery.id + "|" + (current.submissionId ?? "initial")
        let command = unconfirmed[recovery.id]?.id ?? savedCommands[key] ?? UUID().uuidString
        if unconfirmed[recovery.id] == nil {
            var commands = savedCommands
            commands[key] = command; savedCommands = commands
            unconfirmed[recovery.id] = UnconfirmedCommand(id: command, previousSubmissionID: current.submissionId)
            persistUnconfirmed(recovery.id)
        }
        do {
            let receipt = try await client.continueDeviceRecovery(id: recovery.id, deviceId: deviceID, clientMessageId: command)
            guard generation == epoch, !Task.isCancelled else { return nil }
            guard receipt.recovery.id == recovery.id, receipt.recovery.deviceId == deviceID else { throw InstantClientError.invalidResponse }
            clearUnconfirmed(recovery.id)
            replace(receipt.recovery)
            return receipt
        } catch {
            guard generation == epoch, !Task.isCancelled, !(error is CancellationError) else { return nil }
            report(error, for: recovery.id)
            return nil
        }
    }

    func cancel(_ recovery: DeviceRecovery) async {
        guard let client, scope != nil, changingID == nil,
              recoveries.contains(where: { $0.id == recovery.id }) else { return }
        let epoch = generation
        request = UUID(); loading = false; changingID = recovery.id; actionErrors.removeValue(forKey: recovery.id)
        defer { if generation == epoch { changingID = nil } }
        do {
            let updated = try await client.cancelDeviceRecovery(id: recovery.id)
            guard generation == epoch, !Task.isCancelled else { return }
            guard updated.id == recovery.id else { throw InstantClientError.invalidResponse }
            replace(updated)
        } catch {
            guard generation == epoch, !Task.isCancelled, !(error is CancellationError) else { return }
            report(error, for: recovery.id)
        }
    }

    /// An ended request leaves the cards; its outcome is in the conversation.
    private func replace(_ value: DeviceRecovery) {
        if value.isTerminal {
            clearUnconfirmed(value.id)
            recoveries.removeAll { $0.id == value.id }
        } else if let index = recoveries.firstIndex(where: { $0.id == value.id }) { recoveries[index] = value }
    }

    private var savedCommands: [String: String] {
        get { defaults.dictionary(forKey: "instant.deviceRecovery.commands") as? [String: String] ?? [:] }
        set { defaults.set(newValue, forKey: "instant.deviceRecovery.commands") }
    }

    private var savedUnconfirmed: [String: UnconfirmedCommand] {
        get {
            guard let data = defaults.data(forKey: "instant.deviceRecovery.unconfirmed") else { return [:] }
            return (try? JSONDecoder().decode([String: UnconfirmedCommand].self, from: data)) ?? [:]
        }
        set { defaults.set(try? JSONEncoder().encode(newValue), forKey: "instant.deviceRecovery.unconfirmed") }
    }

    private func persistUnconfirmed(_ id: String) {
        guard let scope else { return }
        var saved = savedUnconfirmed
        saved[scope + "|" + id] = unconfirmed[id]
        savedUnconfirmed = saved
    }

    private func clearUnconfirmed(_ id: String) {
        unconfirmed.removeValue(forKey: id)
        persistUnconfirmed(id)
    }

    private static func message(_ error: any Error) -> String {
        guard let api = error as? InstantAPIError else { return String(localized: "Couldn't update this device request. Try again; your request won't be sent twice.") }
        switch api.code {
        case "device_mismatch", "recovery_device_mismatch": return String(localized: "Open Impo on the device where you made this request to continue.")
        case "permission_revoked", "permission_required", "device_capability_unavailable": return String(localized: "Review this connection on your iPhone, then try again.")
        case "recovery_expired", "device_recovery_expired", "invocation_expired": return String(localized: "This request expired. Send a new message to try again.")
        case "conversation_busy", "config_upgrade_pending", "recovery_busy": return String(localized: "Wait for the current reply to finish, then continue this request.")
        default: return api.message
        }
    }
}
