import Foundation
import XCTest
@testable import InstantClient

final class BoostTests: XCTestCase {
    private let group = "22222222-2222-4222-8222-222222222222"

    func testGroupFieldsCarryTheBoostedState() throws {
        let family = try JSONDecoder().decode(Family.self, from: Data(#"{"id":"f","name":"Lins","role":"member","boosted":true,"boosts":2,"owner":{"userId":"u","name":"Lin","imageUrl":null,"self":false},"members":2,"pending":0}"#.utf8))
        XCTAssertTrue(family.boosted)
        XCTAssertEqual(family.boosts, 2)
        XCTAssertEqual(family.withLocationSharing(true).boosts, 2)

        let member = try JSONDecoder().decode(FamilyMember.self, from: Data(#"{"id":"m","status":"active","role":"member","boosts":1,"person":{"userId":"u","name":"Lin","imageUrl":null,"self":false}}"#.utf8))
        XCTAssertTrue(member.isBooster)
        let invite = try JSONDecoder().decode(FamilyMember.self, from: Data(#"{"id":"i","status":"pending","role":"member","boosts":0}"#.utf8))
        XCTAssertFalse(invite.isBooster)

        struct Contexts: Decodable { let contexts: [OwnerContext] }
        let contexts = try JSONDecoder().decode(Contexts.self, from: Data(#"{"contexts":[{"ownerId":"p","kind":"personal","name":"Personal","role":null},{"ownerId":"f","kind":"family","name":"Lins","role":"member","boosted":false}]}"#.utf8)).contexts
        XCTAssertNil(contexts[0].boosted, "Personal has no badge")
        XCTAssertEqual(contexts[1].boosted, false)
    }

    func testBoostedChatLineNeedsItsBooster() {
        let line: JSONValue = .object(["type": .string(GroupEvent.partType), "data": .object(["kind": .string("boosted"), "userId": .string("u2")])])
        XCTAssertEqual(GroupEvent.from(parts: [line]), GroupEvent(kind: .boosted, userId: "u2"))
        XCTAssertNil(GroupEvent(.object(["kind": .string("boosted")])))
    }

    func testTheOfferFollowsTheReadersOwnBoosts() {
        XCTAssertEqual(BoostOffer(MyBoosts(total: 0, free: 0)), .paywall)
        XCTAssertEqual(BoostOffer(MyBoosts(total: 2, free: 1)), .boost(free: 1, total: 2))
        XCTAssertEqual(BoostOffer(MyBoosts(total: 2, free: 0)), .allInUse)
    }

    func testBoostersGroupBothBoostsOfOnePerson() {
        let lin = FamilyPerson(userId: "u1", name: "Lin")
        let ada = FamilyPerson(userId: "u2", name: "Ada", isSelf: true)
        let boosters = BoostRules.boosters([
            GroupBoost(id: "b1", person: lin, since: "2026-12-14T08:00:00.000Z"),
            GroupBoost(id: "b2", person: ada, since: "2026-12-14T09:00:00.000Z", endsAt: "2026-12-21T00:00:00.000Z"),
            GroupBoost(id: "b3", person: lin, since: "2026-12-14T10:00:00.000Z"),
        ])
        XCTAssertEqual(boosters.map { $0.person.name }, ["Lin", "Ada"])
        XCTAssertEqual(boosters.map { $0.count }, [2, 1])
        XCTAssertEqual(boosters.map { $0.endsAt }, [nil, "2026-12-21T00:00:00.000Z"])

        let mine = MyBoosts(total: 2, free: 0, placed: [
            PlacedBoost(id: "b2", ownerId: group.uppercased(), name: "Lins", since: "2026-12-14T09:00:00.000Z"),
            PlacedBoost(id: "b4", ownerId: "33333333-3333-4333-8333-333333333333", name: nil, since: "2026-12-01T09:00:00.000Z",
                        endsAt: "2026-12-21T00:00:00.000Z"),
        ])
        XCTAssertEqual(BoostRules.mine(mine, on: group).map(\.id), ["b2"])
        XCTAssertTrue(mine.placed[0].stoppable)
        XCTAssertFalse(mine.placed[1].stoppable)
    }

    func testABoostOnAnotherGroupCanMoveHereAndShowsWhereItGoes() throws {
        let mine = try JSONDecoder().decode(MyBoosts.self, from: Data(#"{"total":2,"free":0,"placed":[{"id":"b1","ownerId":"33333333-3333-4333-8333-333333333333","name":"Lins","picture":null,"since":"2026-12-14T09:00:00.000Z","endsAt":"2026-12-28T00:00:00.000Z","next":{"id":"b9","ownerId":"22222222-2222-4222-8222-222222222222","name":"Trip"}},{"id":"b2","ownerId":"22222222-2222-4222-8222-222222222222","name":"Trip","picture":null,"since":"2026-12-14T09:00:00.000Z","endsAt":null}]}"#.utf8))
        XCTAssertEqual(BoostRules.movable(mine, to: group).map(\.id), ["b1"])
        XCTAssertEqual(BoostRules.coming(mine, to: group.uppercased())?.next?.id, "b9")
        XCTAssertNil(BoostRules.coming(mine, to: "33333333-3333-4333-8333-333333333333"))
        XCTAssertNil(mine.placed[1].next, "a server without moves sends no next")
    }

    func testRoutesActOnTheNamedGroupAndOnThePerson() async throws {
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [BoostFixtureProtocol.self]
        let session = URLSession(configuration: config)
        defer { session.invalidateAndCancel() }
        let client = InstantClient(baseURL: URL(string: "https://boosts.boost-test.invalid")!, bearerToken: "swift-boost-test",
                                   session: session, ownerID: group)

        let read = try await client.familyBoosts()
        XCTAssertEqual(read.boosts.map(\.id), ["b1"])
        XCTAssertEqual(read.mine, MyBoosts(total: 2, free: 1, placed: []))
        let boosted = try await client.boostFamily()
        XCTAssertEqual(boosted.mine.free, 0)
        let mine = try await client.myBoosts()
        XCTAssertEqual(mine.placed.first?.name, nil)
        let stopped = try await client.stopBoost(id: "b2")
        XCTAssertEqual(stopped.placed.first?.endsAt, "2026-12-21T00:00:00.000Z")
        XCTAssertEqual(BoostFixtureProtocol.seen, [
            "GET /api/v1/family/boosts \(group)",
            "POST /api/v1/family/boosts \(group) {}",
            "GET /api/v1/boosts -",
            "DELETE /api/v1/boosts/b2 -",
        ])

        let outlook = BoostOutlook(power: false, now: .init(power: false, images: true), next: .init(power: false, images: true, percent: 0, times: 4), needed: 0)
        let confirmed = SpaceUsage(percent: 0, resetsAt: "2026-12-21T00:00:00.000Z", boosts: 0, boostOutlook: outlook)
        _ = try await client.boostFamily(expected: ExpectedBoosts(confirmed))
        let sent = try XCTUnwrap(BoostFixtureProtocol.seen.last)
        let json = try JSONDecoder().decode(JSONValue.self, from: Data(sent[try XCTUnwrap(sent.firstIndex(of: "{"))...].utf8))
        XCTAssertEqual(json, .object(["expected": .object(["boosts": .number(0), "resetsAt": .string("2026-12-21T00:00:00.000Z")])]))
    }
}

private final class BoostFixtureProtocol: URLProtocol, @unchecked Sendable {
    nonisolated(unsafe) static var seen: [String] = []

    override class func canInit(with request: URLRequest) -> Bool { request.url?.host?.hasSuffix(".boost-test.invalid") == true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func startLoading() {
        let method = request.httpMethod ?? "GET", path = request.url?.path ?? ""
        let owner = request.value(forHTTPHeaderField: "Impo-Owner") ?? "-"
        var line = "\(method) \(path) \(owner)"
        if let body = request.httpBody ?? request.httpBodyStream.map(Self.read), !body.isEmpty { line += " " + String(decoding: body, as: UTF8.self) }
        Self.seen.append(line)
        let placed = #"{"id":"b2","ownerId":"22222222-2222-4222-8222-222222222222","name":null,"picture":null,"since":"2026-12-14T09:00:00.000Z","endsAt":"2026-12-21T00:00:00.000Z"}"#
        let person = #"{"userId":"u1","name":"Lin","imageUrl":null,"self":false}"#
        let body: String = switch (method, path) {
        case ("GET", "/api/v1/family/boosts"):
            #"{"boosts":[{"id":"b1","person":\#(person),"since":"2026-12-14T08:00:00.000Z","endsAt":null}],"mine":{"total":2,"free":1,"placed":[]}}"#
        case ("POST", "/api/v1/family/boosts"):
            #"{"boosts":[],"mine":{"total":2,"free":0,"placed":[]}}"#
        default:
            #"{"mine":{"total":2,"free":0,"placed":[\#(placed)]}}"#
        }
        let response = HTTPURLResponse(url: request.url!, statusCode: method == "POST" ? 201 : 200, httpVersion: "HTTP/1.1",
                                       headerFields: ["Content-Type": "application/json"])!
        client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: Data(body.utf8))
        client?.urlProtocolDidFinishLoading(self)
    }
    override func stopLoading() {}

    private static func read(_ stream: InputStream) -> Data {
        stream.open(); defer { stream.close() }
        var data = Data(), buffer = [UInt8](repeating: 0, count: 1024)
        while stream.hasBytesAvailable {
            let count = stream.read(&buffer, maxLength: buffer.count)
            if count <= 0 { break }
            data.append(buffer, count: count)
        }
        return data
    }
}
