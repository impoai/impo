import Foundation
import InstantClient
import PhotoIntelligence
import XCTest
@testable import Instant

/// The personal agent's photo tools on the iPhone (contracts/photo-intelligence.md): the person's own chat, the
/// photo module of the signed-in account, search on and AI consent, before and after the read.
@MainActor final class PhotoDeviceToolTests: XCTestCase {
    private let personal = "6f1d2c3b-0000-4000-8000-000000000001"
    private let familyID = "8afe815a-0c82-430d-971d-49fe86b6b5e3"

    private final class Made { var items: [FakePhotoIndex] = [] }

    private struct Fixture {
        let app: AppModel
        let photos: MyPhotosIndex
        let log: EventLog
        let fakes: () -> [FakePhotoIndex]
        let scope: String
    }

    private func fixture() async throws -> Fixture {
        let suite = "PhotoDeviceToolTests.\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        addTeardownBlock { defaults.removePersistentDomain(forName: suite) }
        let app = AppModel(defaults: defaults, session: URLSession(configuration: .ephemeral))
        addTeardownBlock { await app.drain() }
        app.useLiveBackend = true; app.backendURL = "http://127.0.0.1:39251"
        let scope = try XCTUnwrap(app.accountScope)
        let base = FileManager.default.temporaryDirectory.appendingPathComponent("PhotoDeviceToolTests-\(UUID().uuidString)")
        addTeardownBlock { try? FileManager.default.removeItem(at: base) }
        let log = EventLog(), secrets = SecretStores()
        let made = Made()
        let photos = MyPhotosIndex(base: base, secrets: { secrets.store($0) }) { account, _, _, _ in
            let fake = FakePhotoIndex(name: account.scope == scope ? "mine" : "other", log: log)
            fake.enabled = true
            made.items.append(fake)
            return fake
        }
        app.photos = photos
        app.accountId = personal
        app.aiConsent = true
        photos.use(MyPhotosIndex.Account(scope: scope, endpoint: URL(string: "http://127.0.0.1:39251")!))
        await photos.continueIfNeeded()
        return Fixture(app: app, photos: photos, log: log, fakes: { made.items }, scope: scope)
    }

    private func invocation(_ tool: String = "impo_photos_count", owner: String?) throws -> PendingInvocation {
        var fields: [String: JSONValue] = [
            "invocationId": .string(UUID().uuidString), "toolCallId": .string("call"), "deviceId": .string("device-a"),
            "expiresAt": .string(ISO8601DateFormatter().string(from: Date().addingTimeInterval(300))), "toolName": .string(tool),
            "input": .object(["group_by": .string("month")]),
        ]
        if let owner { fields["ownerId"] = .string(owner) }
        return try JSONDecoder().decode(PendingInvocation.self, from: JSONEncoder().encode(JSONValue.object(fields)))
    }

    private func waitUntil(_ condition: @autoclosure () async -> Bool, _ message: String) async {
        for _ in 0..<500 { if await condition() { return }; try? await Task.sleep(nanoseconds: 2_000_000) }
        XCTFail("timed out: \(message)")
    }

    func testThePersonsOwnChatGetsTheIndexAsText() async throws {
        let f = try await fixture()
        let call = try invocation(owner: personal.uppercased())
        XCTAssertTrue(f.app.deviceToolAllowed(call, operation: f.app.deviceOperationID))
        let result = try await f.app.executePhotoInvocation(call, tool: .count, operation: f.app.deviceOperationID)
        XCTAssertEqual(result, DeviceToolExecutionResult(success: true, output: .object(["total": .number(1)])))
        XCTAssertEqual(f.log.events, ["mine tool count"])
    }

    func testAFamilyTurnNeverReadsThePersonsIndex() async throws {
        let f = try await fixture()
        for owner in [familyID, nil] as [String?] {
            let call = try invocation(owner: owner)
            XCTAssertFalse(f.app.deviceToolAllowed(call, operation: f.app.deviceOperationID), "\(owner ?? "no owner") is not the person's own chat")
            let result = try await f.app.executePhotoInvocation(call, tool: .count, operation: f.app.deviceOperationID)
            XCTAssertEqual(result, DeviceToolExecutionResult(success: false, error: "personal_tool_only"))
        }
        f.app.accountId = nil
        let unknown = try await f.app.executePhotoInvocation(try invocation(owner: personal), tool: .count, operation: f.app.deviceOperationID)
        XCTAssertEqual(unknown.error, "personal_tool_only", "an unknown account is not the person's")
        XCTAssertEqual(f.log.events, [], "the index was never read")
    }

    /// The app already signed in as B while the photo module still belongs to A (its `use` has not run yet).
    func testAModuleOfAnotherAccountIsNeverRead() async throws {
        let f = try await fixture()
        f.photos.use(MyPhotosIndex.Account(scope: "https://other.test/|clerk:someone", endpoint: URL(string: "https://other.test")!))
        await f.photos.continueIfNeeded()
        let call = try invocation(owner: personal)
        XCTAssertFalse(f.app.deviceToolAllowed(call, operation: f.app.deviceOperationID), "not advertised for the module of another account")
        do { _ = try await f.app.executePhotoInvocation(call, tool: .count, operation: f.app.deviceOperationID); XCTFail("read another account's index") }
        catch { XCTAssertTrue(error is CancellationError) }
        XCTAssertFalse(f.log.events.contains { $0.hasSuffix("tool count") })
    }

    func testAnAccountChangeWhileItReadsDropsTheResult() async throws {
        let f = try await fixture()
        let gate = Gate()
        f.fakes().first?.readGate = gate
        let operation = f.app.deviceOperationID
        let running = Task { try await f.app.executePhotoInvocation(try self.invocation(owner: self.personal), tool: .count, operation: operation) }
        await waitUntil(await gate.waiting > 0, "the tool reads")
        f.photos.use(MyPhotosIndex.Account(scope: "https://other.test/|clerk:someone", endpoint: URL(string: "https://other.test")!))
        await gate.release()
        do { _ = try await running.value; XCTFail("a result from the account before was sent") } catch { XCTAssertTrue(error is CancellationError) }
    }

    func testConsentAndSearchAreCheckedAgainBeforeTheResultLeaves() async throws {
        let f = try await fixture()
        let gate = Gate()
        f.fakes().first?.readGate = gate
        let operation = f.app.deviceOperationID
        let call = try invocation(owner: personal)
        let running = Task { try await f.app.executePhotoInvocation(call, tool: .count, operation: operation) }
        await waitUntil(await gate.waiting > 0, "the tool reads")
        f.app.aiConsent = false
        await gate.release()
        let refused = try await running.value
        XCTAssertEqual(refused, DeviceToolExecutionResult(success: false, error: "ai_consent_required"))
        XCTAssertFalse(f.app.deviceToolAllowed(call, operation: operation), "and the runner sends nothing")

        f.app.aiConsent = true
        await f.photos.disable()
        XCTAssertFalse(f.app.deviceToolAllowed(call, operation: operation), "search off: not advertised, nothing sent")
        let off = try await f.app.executePhotoInvocation(call, tool: .count, operation: operation)
        XCTAssertEqual(off.error, "photos_off")
    }

    /// What the iPhone registers: the nine tools only while search is on for the signed-in account's module.
    func testThePhotoToolsAreRegisteredOnlyForTheSignedInAccountsSearch() async throws {
        let f = try await fixture()
        let photoTools = { Set(f.app.availableDeviceTools).intersection(PhotoDeviceTools.names) }
        XCTAssertEqual(photoTools(), Set(PhotoDeviceTools.names))
        f.photos.use(MyPhotosIndex.Account(scope: "https://other.test/|clerk:someone", endpoint: URL(string: "https://other.test")!))
        await f.photos.continueIfNeeded()
        XCTAssertEqual(photoTools(), [], "the module still of another account")
        f.photos.use(MyPhotosIndex.Account(scope: f.scope, endpoint: URL(string: "http://127.0.0.1:39251")!))
        await f.photos.continueIfNeeded()
        XCTAssertEqual(photoTools(), Set(PhotoDeviceTools.names))
        await f.photos.disable()
        XCTAssertEqual(photoTools(), [], "search off")
    }

    func testTheNineToolsMapToThePackage() {
        XCTAssertEqual(PhotoDeviceTools.names.count, 9)
        XCTAssertEqual(Set(PhotoDeviceTools.tools.values), Set(AgentToolName.allCases))
        XCTAssertEqual(PhotoDeviceTools.tool("impo_photos_search"), .searchPhotos)
        XCTAssertNil(PhotoDeviceTools.tool("impo_get_current_location"))
    }
}
