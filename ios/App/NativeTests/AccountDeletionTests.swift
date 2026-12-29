import Foundation
import XCTest
import InstantClient
@testable import Instant

@MainActor final class AccountDeletionTests: XCTestCase {
    func testDeletionRemovesOnlyTheSelectedAccountsOfflineAudio() async throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let alice = try ListeningStore(scope: "account-deletion|alice", root: root)
        let bob = try ListeningStore(scope: "account-deletion|bob", root: root)
        for store in [alice, bob] {
            let item = PendingRecording(id: UUID().uuidString, startedAt: Date(timeIntervalSince1970: 10), endedAt: Date(timeIntervalSince1970: 12), ready: true)
            try store.save(item); try Data([1, 2, 3]).write(to: store.audioURL(item.id))
        }
        let model = ListeningModel(storageRoot: root, observeAudio: false)
        try await model.deleteLocalAccountData(scope: "account-deletion|alice")
        XCTAssertFalse(FileManager.default.fileExists(atPath: alice.directory.path))
        XCTAssertEqual(try bob.recordings().count, 1)
        // An interrupted deletion can safely repeat after a restart.
        try await model.deleteLocalAccountData(scope: "account-deletion|alice")
        XCTAssertFalse(FileManager.default.fileExists(atPath: alice.directory.path))
        XCTAssertEqual(try bob.recordings().count, 1)
    }

    private let receiptKey = "impo.accountDeletion.receipt"
    private let pendingKey = "impo.accountDeletion.pending"

    private func withModel(_ check: (AppModel, ListeningModel, UserDefaults) async throws -> Void) async throws {
        let suite = "AccountDeletionTests." + UUID().uuidString
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(suite)
        defer { defaults.removePersistentDomain(forName: suite); try? FileManager.default.removeItem(at: root) }
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [DeletionStatusProtocol.self]
        let session = URLSession(configuration: config)
        defer { session.invalidateAndCancel() }
        let model = AppModel(defaults: defaults, session: session, appliesLaunchServerOverrides: false)
        let listening = ListeningModel(storageRoot: root, observeAudio: false)
        try await check(model, listening, defaults)
    }

    private func saved(_ defaults: UserDefaults, cleanup: Bool) throws {
        let receipt = try JSONDecoder().decode(AccountDeletionReceipt.self, from: DeletionStatusProtocol.body)
        let saved = AppModel.SavedDeletion(receipt: receipt, endpoint: URL(string: "https://deletion.invalid")!,
                                           scope: "fixture|clerk:old", identity: "clerk:old", localCleanupPending: cleanup)
        defaults.set(try JSONEncoder().encode(saved), forKey: receiptKey)
    }

    private func pending(_ defaults: UserDefaults) throws {
        let data = Data(#"{"challengeId":"closed","token":"fixture","expiresAt":"2026-12-21T00:05:00Z"}"#.utf8)
        let challenge = try JSONDecoder().decode(AccountDeletionChallenge.self, from: data)
        let intent = AppModel.PendingDeletion(challenge: challenge, endpoint: URL(string: "https://deletion.invalid")!,
                                               scope: "fixture|clerk:old", identity: "clerk:old")
        defaults.set(try JSONEncoder().encode(intent), forKey: pendingKey)
    }

    func testPriorVersionReceiptIsForgottenWithoutPresentingOrUnblockingTheOldIdentity() async throws {
        try await withModel { model, listening, defaults in
            defaults.set(["old"], forKey: "impo.deletedIdentities")
            try saved(defaults, cleanup: false)
            await model.recoverAccountDeletion(listening: listening)
            XCTAssertNil(model.deletionNotice)
            XCTAssertNil(defaults.data(forKey: receiptKey))
            XCTAssertEqual(defaults.stringArray(forKey: "impo.deletedIdentities"), ["old"])
            model.adoptAccount("clerk:new")
            await model.recoverAccountDeletion(listening: listening)
            XCTAssertNil(model.deletionNotice)
        }
    }

    func testRetryingLocalCleanupCannotShowAReceiptOrClearAnotherLogin() async throws {
        try await withModel { model, listening, defaults in
            model.adoptAccount("clerk:new")
            defaults.set("new draft", forKey: "instant.fixtureDraft")
            try saved(defaults, cleanup: true)
            await model.recoverAccountDeletion(listening: listening)
            XCTAssertNil(model.deletionNotice)
            XCTAssertNil(defaults.data(forKey: receiptKey))
            XCTAssertEqual(defaults.stringArray(forKey: "impo.deletedIdentities"), ["old"])
            XCTAssertEqual(defaults.string(forKey: AppModel.accountOwnerKey), "clerk:new")
            XCTAssertEqual(defaults.string(forKey: "instant.fixtureDraft"), "new draft")
        }
    }

    func testLostResponseShowsOneReceiptAndDismissalSurvivesRelaunch() async throws {
        try await withModel { model, listening, defaults in
            try pending(defaults)
            await model.recoverAccountDeletion(listening: listening)
            XCTAssertEqual(model.deletionNotice?.id, "closed")
            XCTAssertEqual(model.deletionNotice?.receipt.status, "deleted")
            XCTAssertEqual(model.deletionNotice?.receipt.receiptToken, "fixture")
            XCTAssertNil(defaults.data(forKey: pendingKey))
            XCTAssertNil(defaults.data(forKey: receiptKey))
            model.deletionNotice = nil
            let next = AppModel(defaults: defaults, appliesLaunchServerOverrides: false)
            await next.recoverAccountDeletion(listening: listening)
            XCTAssertNil(next.deletionNotice)
        }
    }

    func testNewIdentityDropsVisibleNoticeAndCannotReceiveDelayedConfirmation() async throws {
        try await withModel { model, listening, defaults in
            try pending(defaults)
            await model.recoverAccountDeletion(listening: listening)
            XCTAssertNotNil(model.deletionNotice)
            model.adoptAccount("clerk:new")
            XCTAssertNil(model.deletionNotice)
            try pending(defaults)
            await model.recoverAccountDeletion(listening: listening)
            XCTAssertNil(model.deletionNotice)
            XCTAssertNil(defaults.data(forKey: pendingKey))
            XCTAssertEqual(defaults.string(forKey: AppModel.accountOwnerKey), "clerk:new")
        }
    }
}

private final class DeletionStatusProtocol: URLProtocol, @unchecked Sendable {
    static let body = Data(#"{"requestId":"closed","status":"deleted","requestedAt":"2026-12-21T00:00:00Z","receiptToken":"fixture"}"#.utf8)

    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func startLoading() {
        guard let url = request.url, url.host == "deletion.invalid", request.httpMethod == "GET",
              url.path == "/api/v1/account/deletions/closed", request.value(forHTTPHeaderField: "Authorization") == "Bearer fixture" else {
            client?.urlProtocol(self, didFailWithError: URLError(.badURL))
            return
        }
        let response = HTTPURLResponse(url: url, statusCode: 200, httpVersion: nil, headerFields: ["Content-Type": "application/json"])!
        client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: Self.body)
        client?.urlProtocolDidFinishLoading(self)
    }
    override func stopLoading() {}
}
