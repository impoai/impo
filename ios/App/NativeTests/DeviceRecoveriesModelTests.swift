import Foundation
import InstantClient
import XCTest
@testable import Instant

@MainActor final class DeviceRecoveriesModelTests: XCTestCase {
    private func defaults() throws -> (UserDefaults, String) {
        let name = "DeviceRecoveriesModelTests.\(UUID().uuidString)"
        return (try XCTUnwrap(UserDefaults(suiteName: name)), name)
    }

    func testDiscoveryDoesNotExecuteAndContinuationChecksForegroundDeviceAndCapability() async throws {
        let (defaults, suite) = try defaults(); defer { defaults.removePersistentDomain(forName: suite) }
        let transport = RecoveryTransportDouble()
        let model = DeviceRecoveriesModel(defaults: defaults)
        model.configure(scope: "account-a", client: transport)
        await model.refresh()
        let recovery = try XCTUnwrap(model.recoveries.first)
        let background = await model.continueRecovery(recovery, deviceID: "phone-a", foreground: false, capabilityAvailable: true)
        XCTAssertNil(background)
        let wrongDevice = await model.continueRecovery(recovery, deviceID: "phone-b", foreground: true, capabilityAvailable: true)
        XCTAssertNil(wrongDevice)
        let disconnected = await model.continueRecovery(recovery, deviceID: "phone-a", foreground: true, capabilityAvailable: false)
        XCTAssertNil(disconnected)
        let commands = await transport.commands
        XCTAssertTrue(commands.isEmpty)
        XCTAssertEqual(model.recoveries.first?.status, .pending)
    }

    func testUncertainContinuationKeepsIdentityAcrossRelaunchAndStartsOnlyOnce() async throws {
        let (defaults, suite) = try defaults(); defer { defaults.removePersistentDomain(forName: suite) }
        let transport = RecoveryTransportDouble(failFirst: true)
        let first = DeviceRecoveriesModel(defaults: defaults)
        first.configure(scope: "account-a", client: transport)
        await first.refresh()
        let recovery = try XCTUnwrap(first.recoveries.first)
        let uncertain = await first.continueRecovery(recovery, deviceID: "phone-a", foreground: true, capabilityAvailable: true)
        XCTAssertNil(uncertain)
        XCTAssertNotNil(first.actionErrors[recovery.id])
        let relaunched = DeviceRecoveriesModel(defaults: defaults)
        relaunched.configure(scope: "account-a", client: transport)
        await relaunched.refresh()
        let receipt = await relaunched.continueRecovery(recovery, deviceID: "phone-a", foreground: true, capabilityAvailable: true)
        XCTAssertEqual(receipt?.submissionId, "continued-turn")
        XCTAssertEqual(relaunched.recoveries.first?.status, .running)
        let replayedTap = await relaunched.continueRecovery(recovery, deviceID: "phone-a", foreground: true, capabilityAvailable: true)
        XCTAssertNil(replayedTap)
        let commands = await transport.commands
        XCTAssertEqual(commands.count, 2)
        XCTAssertEqual(Set(commands).count, 1)
    }

    func testCancelledRequestLeavesTheCardsAndCannotContinue() async throws {
        let (defaults, suite) = try defaults(); defer { defaults.removePersistentDomain(forName: suite) }
        let transport = RecoveryTransportDouble()
        let model = DeviceRecoveriesModel(defaults: defaults)
        model.configure(scope: "account-a", client: transport)
        await model.refresh()
        let recovery = try XCTUnwrap(model.recoveries.first)
        await model.cancel(recovery)
        XCTAssertTrue(model.recoveries.isEmpty)
        let result = await model.continueRecovery(recovery, deviceID: "phone-a", foreground: true, capabilityAvailable: true)
        XCTAssertNil(result)
        let commands = await transport.commands
        XCTAssertTrue(commands.isEmpty)
    }

    func testUnacknowledgedRunningContinuationReplaysTheSameCommandAfterRelaunch() async throws {
        let (defaults, suite) = try defaults(); defer { defaults.removePersistentDomain(forName: suite) }
        let transport = RecoveryTransportDouble(failFirst: true, runningAfterFailure: true)
        let first = DeviceRecoveriesModel(defaults: defaults)
        first.configure(scope: "account-a", client: transport)
        await first.refresh()
        let original = try XCTUnwrap(first.recoveries.first)
        _ = await first.continueRecovery(original, deviceID: "phone-a", foreground: true, capabilityAvailable: true)
        await first.refresh()
        XCTAssertEqual(first.recoveries.first?.status, .running)
        XCTAssertTrue(first.hasUnconfirmedContinuation(original))

        let reopened = DeviceRecoveriesModel(defaults: defaults)
        reopened.configure(scope: "account-a", client: transport)
        await reopened.refresh()
        let running = try XCTUnwrap(reopened.recoveries.first)
        XCTAssertTrue(reopened.hasUnconfirmedContinuation(running))
        let receipt = await reopened.continueRecovery(running, deviceID: "phone-a", foreground: true, capabilityAvailable: true)
        XCTAssertEqual(receipt?.submissionId, "continued-turn")
        XCTAssertFalse(reopened.hasUnconfirmedContinuation(running))
        let repeated = await reopened.continueRecovery(running, deviceID: "phone-a", foreground: true, capabilityAvailable: true)
        XCTAssertNil(repeated)
        let commands = await transport.commands
        XCTAssertEqual(commands.count, 2)
        XCTAssertEqual(commands[0], commands[1], "A committed receipt does not change the unacknowledged command's identity")
        await transport.timeoutAgain()
        await reopened.refresh()
        let pendingAgain = try XCTUnwrap(reopened.recoveries.first)
        _ = await reopened.continueRecovery(pendingAgain, deviceID: "phone-a", foreground: true, capabilityAvailable: true)
        let afterAnotherTimeout = await transport.commands
        XCTAssertEqual(afterAnotherTimeout.count, 3)
        XCTAssertNotEqual(afterAnotherTimeout[2], commands[0], "Replaying admission must not reserve the next attempt's command")
    }

    func testObservedEndOfAnUnconfirmedAttemptClearsItsRetryCommand() async throws {
        for status in ["completed", "pending"] {
            let (defaults, suite) = try defaults(); defer { defaults.removePersistentDomain(forName: suite) }
            let transport = RecoveryTransportDouble(failFirst: true, runningAfterFailure: true)
            let model = DeviceRecoveriesModel(defaults: defaults)
            model.configure(scope: "account-a", client: transport)
            await model.refresh()
            let original = try XCTUnwrap(model.recoveries.first)
            _ = await model.continueRecovery(original, deviceID: "phone-a", foreground: true, capabilityAvailable: true)
            await transport.setStatus(status)
            let ended = await model.refresh()
            XCTAssertEqual(ended, status == "completed", "Only a request that left the list ends its attempt")
            XCTAssertFalse(model.hasUnconfirmedContinuation(original))
            XCTAssertEqual(model.recoveries.isEmpty, status == "completed")
            let receipt = await model.continueRecovery(model.recoveries.first ?? original, deviceID: "phone-a", foreground: true, capabilityAvailable: true)
            let commands = await transport.commands
            if status == "pending" {
                XCTAssertNotNil(receipt)
                XCTAssertEqual(commands.count, 2)
                XCTAssertNotEqual(commands[0], commands[1], "A new pending attempt requires a new explicit command")
            } else {
                XCTAssertNil(receipt)
                XCTAssertEqual(commands.count, 1)
            }
        }
    }

    func testAnotherTimeoutAllowsANewExplicitAttemptWithANewCommand() async throws {
        let (defaults, suite) = try defaults(); defer { defaults.removePersistentDomain(forName: suite) }
        let transport = RecoveryTransportDouble()
        let model = DeviceRecoveriesModel(defaults: defaults)
        model.configure(scope: "account-a", client: transport)
        await model.refresh()
        let initial = try XCTUnwrap(model.recoveries.first)
        _ = await model.continueRecovery(initial, deviceID: "phone-a", foreground: true, capabilityAvailable: true)
        await transport.timeoutAgain()
        await model.refresh()
        let another = try XCTUnwrap(model.recoveries.first)
        _ = await model.continueRecovery(another, deviceID: "phone-a", foreground: true, capabilityAvailable: true)
        let commands = await transport.commands
        XCTAssertEqual(commands.count, 2)
        XCTAssertNotEqual(commands[0], commands[1])
    }

    func testAccountSwitchDiscardsLateContinuationAndVisibleState() async throws {
        let (defaults, suite) = try defaults(); defer { defaults.removePersistentDomain(forName: suite) }
        let transport = RecoveryTransportDouble(delayed: true)
        let model = DeviceRecoveriesModel(defaults: defaults)
        model.configure(scope: "account-a", client: transport)
        model.registered(deviceID: "phone-a", scope: "account-a")
        await model.refresh()
        let recovery = try XCTUnwrap(model.recoveries.first)
        let continuation = Task { await model.continueRecovery(recovery, deviceID: "phone-a", foreground: true, capabilityAvailable: true) }
        while model.changingID == nil { await Task.yield() }
        model.configure(scope: "account-b", client: transport)
        let receipt = await continuation.value
        XCTAssertNil(receipt)
        XCTAssertTrue(model.recoveries.isEmpty)
        XCTAssertTrue(model.actionErrors.isEmpty)
        XCTAssertNil(model.changingID)
        XCTAssertNil(model.deviceID)
    }

    func testRefreshingDoesNotTurnDeniedOrMissingDeviceDataIntoPermissionClaims() async throws {
        let (defaults, suite) = try defaults(); defer { defaults.removePersistentDomain(forName: suite) }
        let model = DeviceRecoveriesModel(defaults: defaults)
        model.configure(scope: "account-a", client: RecoveryTransportDouble())
        await model.refresh()
        XCTAssertEqual(model.recoveries.first?.toolName, "impo_list_calendar_events")
        XCTAssertTrue(model.actionErrors.isEmpty)
    }
}

private actor RecoveryTransportDouble: DeviceRecoveryTransport {
    var commands: [String] = []
    let failFirst: Bool
    let delayed: Bool
    let runningAfterFailure: Bool
    var refreshStatus = "pending"
    var pendingSubmissionID: String?
    init(failFirst: Bool = false, delayed: Bool = false, runningAfterFailure: Bool = false) {
        self.failFirst = failFirst; self.delayed = delayed; self.runningAfterFailure = runningAfterFailure
    }

    static func record(_ status: String, submissionID: String? = nil) throws -> DeviceRecovery {
        try JSONDecoder().decode(DeviceRecovery.self, from: Data("""
        {"id":"recovery-a","conversationId":"main-a","messageId":"message-a","deviceId":"phone-a","toolName":"impo_list_calendar_events","title":"Read your calendar","detail":"Your iPhone is needed.","status":"\(status)","createdAt":"2026-10-16T10:00:00Z","expiresAt":"2026-10-23T10:00:00Z","submissionId":\(submissionID.map { "\"\($0)\"" } ?? "null")}
        """.utf8))
    }
    func deviceRecoveries() async throws -> [DeviceRecovery] {
        ["pending", "running"].contains(refreshStatus) ? [try Self.record(refreshStatus, submissionID: pendingSubmissionID)] : []
    }
    func timeoutAgain() { pendingSubmissionID = "continued-turn"; refreshStatus = "pending" }
    func setStatus(_ value: String) { refreshStatus = value }
    func continueDeviceRecovery(id: String, deviceId: String, clientMessageId: String) async throws -> DeviceRecoveryContinuation {
        commands.append(clientMessageId)
        if delayed { try await Task.sleep(for: .milliseconds(100)) }
        if failFirst && commands.count == 1 {
            if runningAfterFailure { refreshStatus = "running"; pendingSubmissionID = "continued-turn" }
            throw URLError(.networkConnectionLost)
        }
        let recovery = String(decoding: try JSONEncoder().encode(Self.record("running")), as: UTF8.self)
        return try JSONDecoder().decode(DeviceRecoveryContinuation.self, from: Data("{\"recovery\":\(recovery),\"messageId\":\"continued-message\",\"submissionId\":\"continued-turn\"}".utf8))
    }
    func cancelDeviceRecovery(id: String) async throws -> DeviceRecovery { try Self.record("cancelled") }
}
