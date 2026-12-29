import Foundation
import InstantClient
import UIKit
import XCTest
@testable import Instant

/// contracts/family-everyday.md, The switch's look: the pure rules that choose what the switch draws, when it shows at
/// a cold start, and what the device keeps.
final class SpaceLookTests: XCTestCase {
    private let smiths = "7d0c2a8e-4a51-4d0e-9a55-0d7c7f1b2a10"
    private let lees = "3f6b1c2d-8e4a-4b7c-9d10-2a3b4c5d6e7f"
    private let ada = LookPerson(name: "Ada", imageUrl: "https://img.example/ada.png")
    private let bob = LookPerson(name: "Bob", imageUrl: nil)

    func testPersonalIgnoresOldAgentAppearanceAndKeepsItsMode() throws {
        let data = Data(#"{"agentName":"Robin","avatarIndex":6,"mode":"Power"}"#.utf8)
        let saved = try JSONDecoder().decode(SpaceLook.self, from: data)
        XCTAssertEqual(saved, SpaceLook(mode: "Power"))
        for kept in [nil, saved] {
            let look = SpaceLookRules.look(owner: nil, listedName: nil, read: nil, kept: kept)
            XCTAssertEqual(look, SwitchLook(picture: .agent, name: String(localized: "Impo")))
        }
    }

    func testAFamilyDrawsItsOwnFacesAndNeverAnotherFamilysRead() {
        let readSmiths = SpaceLookRules.ReadFamily(id: smiths.uppercased(), name: "The Smiths", people: [ada, bob])
        XCTAssertEqual(SpaceLookRules.look(owner: smiths, listedName: nil, read: readSmiths, kept: nil),
                       SwitchLook(picture: .faces([ada, bob]), name: "The Smiths", people: 2), "This launch's read of the same Family")

        // Switched to the Lees while the Smiths are still the Family read last (a super admin in several).
        XCTAssertEqual(SpaceLookRules.look(owner: lees, listedName: "The Lees", read: readSmiths, kept: nil),
                       SwitchLook(picture: .none, name: "The Lees", people: nil), "Nothing known yet: an empty slot, the name it is listed with")
        let keptLees = SpaceLook(familyName: "Lees", people: [bob])
        XCTAssertEqual(SpaceLookRules.look(owner: lees, listedName: "The Lees", read: readSmiths, kept: keptLees),
                       SwitchLook(picture: .faces([bob]), name: "The Lees", people: 1), "Its kept faces; the listed name wins")
        XCTAssertEqual(SpaceLookRules.look(owner: lees, listedName: nil, read: nil, kept: keptLees).name, "Lees",
                       "Before any list answers, the kept name")
        XCTAssertEqual(SpaceLookRules.look(owner: lees, listedName: nil, read: nil, kept: SpaceLook(familyName: "Lees", people: [])).picture,
                       .none, "No faces is an empty slot, never a stand-in icon")
    }

    func testAFamilysLookHasThePeopleWhoJoinedTheReaderFirstAndDrawsUpToNine() {
        let members = [
            FamilyMember(id: "m1", status: "active", role: "owner", person: FamilyPerson(userId: "u1", name: "Ada", imageUrl: "https://img.example/ada.png")),
            FamilyMember(id: "i1", status: "pending", person: FamilyPerson(userId: "u9", name: "Invited")),
            FamilyMember(id: "m2", status: "active", person: FamilyPerson(userId: "u2", name: "Bob", isSelf: true)),
            FamilyMember(id: "i2", status: "pending", contact: "ca•••@example.com"),
        ]
        XCTAssertEqual(SpaceLookRules.people(members), [LookPerson(name: "Bob", imageUrl: nil, isSelf: true), ada])
        let membersWithPictures = (1...11).map { LookPerson(name: "P\($0)", imageUrl: nil) }
        let look = SpaceLookRules.look(owner: smiths, listedName: "The Smiths", read: nil, kept: SpaceLook(people: membersWithPictures))
        XCTAssertEqual(look.picture, .faces(Array(membersWithPictures.prefix(9))))
        XCTAssertEqual(look.people, 11)
    }

    /// A cold start shows the switch the account had at its last launch; this launch's reads can only take it away.
    func testTheSwitchAtAColdStartAndWhatTheReadsMayTakeAway() {
        func shown(_ gate: Bool?, kept: Bool, open: Bool = false, loaded: Bool = false, rows: Bool = false) -> Bool {
            SpaceLookRules.switchShown(gate: gate, keptShown: kept, familyOpen: open, loaded: loaded, rows: rows)
        }
        XCTAssertTrue(shown(nil, kept: true), "Before the profile answers, as at the last launch")
        XCTAssertFalse(shown(nil, kept: false), "An account that never had it sees none")
        XCTAssertTrue(shown(nil, kept: false, open: true), "A Family that reopened always shows it")
        XCTAssertTrue(shown(true, kept: true), "Admitted, Family reads not answered yet")
        XCTAssertTrue(shown(true, kept: false, rows: true))
        XCTAssertFalse(shown(true, kept: true, loaded: true, rows: false), "No Family, no invite, nothing to create: it goes")
        XCTAssertTrue(shown(true, kept: false, loaded: true, rows: true))
        XCTAssertTrue(shown(true, kept: false, open: true, loaded: true), "The open Family until the app leaves it")
        XCTAssertFalse(shown(false, kept: true), "`family` absent takes it away")
        XCTAssertFalse(shown(false, kept: true, open: true))
    }

    func testKeptLooksBelongToOneAccount() {
        let spaces = KeptSpaces(account: "http://127.0.0.1:3001|clerk:user_a", switchShown: true)
        XCTAssertEqual(SpaceLookRules.kept(spaces, account: "http://127.0.0.1:3001|clerk:user_a"), spaces)
        XCTAssertNil(SpaceLookRules.kept(spaces, account: "http://127.0.0.1:3001|clerk:user_b"), "Another account never sees them")
        XCTAssertNil(SpaceLookRules.kept(spaces, account: nil), "Nor anyone before the account is known")
    }

    func testTheReadsUpdateTheKeptLooksAndALeftFamilyLosesIt() {
        var spaces = KeptSpaces(account: "a")
        spaces = SpaceLookRules.withMode(spaces, owner: nil, mode: "Power")
        spaces = SpaceLookRules.withMode(spaces, owner: smiths.uppercased(), mode: "Balanced")
        let contexts = [OwnerContext(ownerId: "u1", kind: "personal", name: "Personal", role: nil),
                        OwnerContext(ownerId: smiths, kind: "family", name: "The Smiths", role: "owner"),
                        OwnerContext(ownerId: lees, kind: "family", name: "The Lees", role: "member")]
        spaces = SpaceLookRules.updated(spaces, contexts: contexts, read: .init(id: smiths, name: "The Smiths", people: [ada, bob]), switchShown: true)
        XCTAssertEqual(spaces.families, [smiths, lees], "In the order the list gives")
        XCTAssertEqual(spaces.looks[smiths], SpaceLook(mode: "Balanced", familyName: "The Smiths", people: [ada, bob], role: "owner"))
        XCTAssertEqual(spaces.looks[lees], SpaceLook(familyName: "The Lees", people: nil, role: "member"), "Named, faces not read yet, the reader's role as listed")
        XCTAssertEqual(spaces.looks["personal"]?.mode, "Power")
        XCTAssertTrue(spaces.switchShown)
        XCTAssertEqual(SpaceLookRules.keptFamilies(spaces).map(\.name), ["The Smiths", "The Lees"])

        let left = SpaceLookRules.updated(spaces, contexts: Array(contexts.prefix(2)), read: nil, switchShown: true)
        XCTAssertNil(left.looks[lees], "Leaving a Family drops its look")
        XCTAssertEqual(left.looks[smiths]?.role, "owner")
        let unlisted = [contexts[0], OwnerContext(ownerId: smiths, kind: "family", name: "The Smiths")]
        XCTAssertNil(SpaceLookRules.updated(spaces, contexts: unlisted, read: nil, switchShown: true).looks[smiths]?.role,
                     "A list without the role keeps none from before")
        XCTAssertEqual(left.looks[smiths]?.people, [ada, bob], "Another Family's read never clears a kept look")

        let closed = SpaceLookRules.gateClosed(spaces)
        XCTAssertFalse(closed.switchShown)
        XCTAssertEqual(Array(closed.looks.keys), ["personal"], "Outside the gate only Personal's agent is kept")
        XCTAssertTrue(closed.families.isEmpty)
    }

    /// Someone with only a Family opens it at a cold start without waiting, when it was open with the switch last time.
    func testAColdStartOpensTheKeptFamilyOnlyWhenItWasOpenAndListed() {
        var spaces = KeptSpaces(account: "a", switchShown: true, families: [smiths, lees])
        XCTAssertTrue(SpaceLookRules.opensKeptFamily(spaces, activeOwner: lees.uppercased()))
        XCTAssertFalse(SpaceLookRules.opensKeptFamily(spaces, activeOwner: nil), "Personal was open: nothing to open early")
        XCTAssertFalse(SpaceLookRules.opensKeptFamily(spaces, activeOwner: "9e1b0c2d-0000-4000-8000-000000000000"), "A Family not listed then")
        XCTAssertFalse(SpaceLookRules.opensKeptFamily(nil, activeOwner: smiths), "Nothing kept for this account")
        XCTAssertFalse(SpaceLookRules.opensKeptFamily(SpaceLookRules.gateClosed(spaces), activeOwner: smiths), "The gate was closed last time")
        spaces.switchShown = false
        XCTAssertFalse(SpaceLookRules.opensKeptFamily(spaces, activeOwner: smiths))
    }
}

/// A face shown once draws again at once, also after the app restarts, and goes with the account.
@MainActor final class FaceImagesTests: XCTestCase {
    func testPrimingReplacesAPhotoAtTheSameAddress() throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent("FaceImagesTests-\(UUID().uuidString)", isDirectory: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        let cache = FaceImages(directory: directory)
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        let address = "https://faces.example/ada.png"
        for side in [64.0, 96.0] {
            let size = CGSize(width: side, height: side)
            let bytes = UIGraphicsImageRenderer(size: size, format: format).pngData { context in
                context.cgContext.setFillColor(UIColor.systemTeal.cgColor)
                context.fill(CGRect(origin: .zero, size: size))
            }
            XCTAssertEqual(cache.prime(bytes, address: address)?.size, size)
            XCTAssertEqual(cache.cached(address)?.size, size)
        }
        XCTAssertEqual(FaceImages(directory: directory).cached(address)?.size.width, 96)
    }

    func testAFaceIsKeptOnDiskAndDrawsAtOnceAfterARestart() async throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent("FaceImagesTests-\(UUID().uuidString)", isDirectory: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [FaceServerProtocol.self]
        let session = URLSession(configuration: config)
        defer { session.invalidateAndCancel() }
        FaceServerProtocol.requests = 0
        let address = "https://faces.example/ada.png"

        let first = FaceImages(directory: directory, session: session)
        XCTAssertNil(first.cached(address), "Not shown before: the initials draw")
        let loaded = await first.load(address)
        XCTAssertNotNil(loaded)
        XCTAssertLessThanOrEqual(max(loaded!.size.width, loaded!.size.height) * loaded!.scale, 160, "Kept small")
        XCTAssertNotNil(first.cached(address))

        let restarted = FaceImages(directory: directory, session: session)
        XCTAssertNotNil(restarted.cached(address), "Drawn from the disk without waiting for the network")
        _ = await restarted.load(address)
        XCTAssertEqual(FaceServerProtocol.requests, 1, "Read from the network once")

        restarted.clear()
        XCTAssertNil(restarted.cached(address))
        XCTAssertNil(FaceImages(directory: directory, session: session).cached(address), "Signing out drops the kept faces")
    }
}

private final class FaceServerProtocol: URLProtocol, @unchecked Sendable {
    nonisolated(unsafe) static var requests = 0
    override class func canInit(with request: URLRequest) -> Bool { request.url?.host == "faces.example" }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func startLoading() {
        Self.requests += 1
        let format = UIGraphicsImageRendererFormat.default()
        format.scale = 1
        let png = UIGraphicsImageRenderer(size: CGSize(width: 400, height: 300), format: format).pngData { context in
            UIColor.systemTeal.setFill(); context.fill(CGRect(x: 0, y: 0, width: 400, height: 300))
        }
        client?.urlProtocol(self, didReceive: HTTPURLResponse(url: request.url!, statusCode: 200, httpVersion: nil, headerFields: ["Content-Type": "image/png"])!, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: png)
        client?.urlProtocolDidFinishLoading(self)
    }
    override func stopLoading() {}
}
