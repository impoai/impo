import Foundation
import XCTest
@testable import InstantClient

private let group = "11111111-2222-4333-8444-555555555555"
private let source = "0039a200-2222-4333-8444-555555555555"
private let card = "0123456789abcdef01234567"

final class MiniGameLinkTests: XCTestCase {
    private let score: [String: Any] = ["version": 1, "kind": "score", "game": "orbit", "title": "Orbit", "score": 0]
    private let invite: [String: Any] = ["version": 1, "kind": "invite", "game": "five", "round": UUID().uuidString]

    private func message(_ parts: [[String: Any]], _ changes: [String: Any] = [:]) -> [String: Any] {
        let row: [String: Any] = ["id": source, "role": "user", "text": "Game night", "sequence": 4, "status": "completed",
                                  "parts": parts.map { ["type": "data-impo-mini-game", "data": $0] as [String: Any] }]
        return row.merging(changes) { _, next in next }
    }

    private func read(_ row: [String: Any]) throws -> ConversationMessage {
        try JSONDecoder().decode(ConversationMessage.self, from: JSONSerialization.data(withJSONObject: row))
    }

    func testForwardableResultsKeepTheirOwnMessageIDAndNeverTheRoom() throws {
        let replay: [String: Any] = ["version": 1, "kind": "replay", "game": "five", "scores": [0, 1]]
        let result = replay.merging(["kind": "result", "round": group]) { _, value in value }
        XCTAssertEqual(try read(message([replay])).miniGame?.kind, .replay)
        let future = replay.merging(["version": 2]) { _, next in next }
        XCTAssertEqual(try read(message([future])).miniGameMessage, .needsUpdate)
        XCTAssertEqual(try read(message([result])).miniGameMessage, .result)
        for item in [score, result, replay] {
            XCTAssertEqual(try read(message([item])).miniGameMessage?.canForwardResult, true)
        }
        for item in [invite, replay.merging(["round": group]) { _, value in value }, result.merging(["scores": [1, 1]]) { _, value in value }] {
            XCTAssertEqual(try read(message([item])).miniGameMessage?.canForwardResult, false)
        }
        let game = ForwardRules.Item(id: source, kind: .gameResult, text: "A score", author: "Bob", placed: true)
        let text = ForwardRules.Item(id: "b", kind: .message, text: "Before", author: "Bob", placed: true)
        let sent = ForwardRules.outgoing([text, game], batch: group)
        XCTAssertEqual(sent.last?.clientMessageId, "forward-" + group + "-1")
        XCTAssertEqual(sent.last?.gameMessageID, source)
        XCTAssertEqual(sent.last?.text, "")
        XCTAssertEqual(ForwardRules.quote([game]) { _, words in words }, "A score")
    }

    func testSyncAndStoredHistoryCarryTheSameLink() throws {
        let change: [String: Any] = ["ownerId": group, "conversationId": "chat", "messages": [message([score]), message([invite], ["id": UUID().uuidString])],
                                     "activeSubmissions": [], "deleted": []]
        let sync = try JSONDecoder().decode(MessageSyncChange.self, from: JSONSerialization.data(withJSONObject: change))
        XCTAssertEqual(sync.messages.map(\.miniGame?.game), ["orbit", "five"])
        XCTAssertEqual(sync.messages.map(\.miniGame?.kind), [.score, .invite])
        XCTAssertEqual(sync.messages.map(\.miniGameTitle), ["Orbit", nil])
        for (raw, row) in zip(sync.rawMessages, sync.messages) {
            let stored = StoreMessage(try JSONDecoder().decode(ConversationMessage.self, from: raw))
            XCTAssertEqual(stored.miniGame, row.miniGame)
            var delta = stored
            delta.miniGame = nil
            XCTAssertEqual(ChatTimeline<String>.forward(stored, delta).miniGame, row.miniGame)
            delta.bodyUnavailable = true
            XCTAssertNil(ChatTimeline<String>.forward(stored, delta).miniGame)
        }
    }

    func testGameUpdateNoticeSurvivesSyncWithoutRestoringAnAction() throws {
        let current = StoreMessage(try read(message([score])))
        let future = score.merging(["version": 2]) { _, value in value }
        let row = StoreMessage(try read(message([future])))
        let text = StoreMessage(try read(message([])))
        XCTAssertEqual(row.miniGameMessage, .needsUpdate)
        XCTAssertNil(row.miniGame)
        XCTAssertEqual(row.text, "Game night")
        XCTAssertEqual(ChatTimeline<String>.forward(current, row).miniGameMessage, .needsUpdate)
        XCTAssertEqual(ChatTimeline<String>.forward(row, text).miniGameMessage, .needsUpdate)
        XCTAssertEqual(ChatTimeline<String>.forward(row, current).miniGame, current.miniGame)
        for edit in [["kind": "challenge"], ["game": "squares", "kind": "invite"]] {
            let updated = invite.merging(edit) { _, value in value }
            XCTAssertEqual(try read(message([updated])).miniGameMessage, .needsUpdate)
        }
        for edit: [String: Any] in [["kind": "result"], ["score": -1], ["game": "../bad"], ["version": 1.5], ["kind": ""]] {
            let invalid = score.merging(edit) { _, value in value }
            let plain = StoreMessage(try read(message([invalid])))
            XCTAssertEqual(ChatTimeline<String>.forward(current, plain).miniGameMessage, .text)
        }
        XCTAssertEqual(try read(message([score, future])).miniGameMessage, .text)
        for edit in [["body": "unavailable"], ["role": "assistant"], ["id": "local"], ["addressedTo": "agent"]] {
            XCTAssertNil(try read(message([future], edit)).miniGameMessage)
        }
    }

    func testUnrecognizedMessagesStayReadableWithoutAnAction() throws {
        let invalid: [[String: Any]] = [
            ["version": 2], ["kind": "result"], ["kind": "invite"], ["game": "five"], ["game": "bad/path"],
            ["score": -1], ["score": true], ["score": 1.5], ["score": 1_000_000_000], ["url": "https://example.org"]
        ]
        for edit in invalid {
            let decoded = try read(message([score.merging(edit) { _, value in value }]))
            XCTAssertNil(decoded.miniGame)
            XCTAssertNil(decoded.miniGameTitle)
            XCTAssertEqual(decoded.text, "Game night")
        }
        for row in [message([]), message([score, invite]), message([score], ["role": "assistant"]),
                    message([score], ["id": "local-1"]), message([score], ["status": "streaming"]),
                    message([score], ["addressedTo": "agent"]), message([score], ["body": "unavailable"]),
                    message([invite.merging(["round": "no"]) { _, v in v }])] {
            XCTAssertNil(try read(row).miniGame)
        }
    }

    func testToymixSDKNegotiationOnPlayAndVerifiedMessagePack() async throws {
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [ToymixSDKURLProtocol.self]
        let session = URLSession(configuration: config)
        defer { session.invalidateAndCancel() }
        let client = InstantClient(baseURL: URL(string: "https://sdk.test")!, bearerToken: "member", session: session)
        let legacy = try await client.playMiniGame(id: "orbit")
        XCTAssertEqual(legacy["sdk"], .string("original"))
        let ticket = try await client.playMiniGame(id: "orbit", sdkVersion: "2.0")
        XCTAssertEqual(ticket["sdk"], .string("2.0"))
        let table = try await client.miniGameAgent(game: "xiangqi", sdkVersion: "2.1")
        XCTAssertEqual(table["sdk"], .string("2.1"))
        let link = MiniGameLink(version: 1, game: "orbit", kind: .score)
        let shared = try await client.owner(group).miniGameMessagePack(link, messageID: source, sdkVersion: "2.0")
        XCTAssertTrue(shared.pack.isEmpty)
        XCTAssertEqual(try JSONDecoder().decode(JSONValue.self, from: shared.listing)["minRuntime"], .number(8))
    }

    func testGroupGamePackageAndTableUseTheSelectedMessage() async throws {
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [MiniGameURLProtocol.self]
        let session = URLSession(configuration: config)
        defer { session.invalidateAndCancel() }
        let client = InstantClient(baseURL: URL(string: "https://game.test")!, bearerToken: "member", session: session, ownerID: group)
        let link = MiniGameLink(version: 1, game: "xiangqi", kind: .score)
        let downloaded = try await client.miniGameMessagePack(link, messageID: source)
        XCTAssertEqual(downloaded.pack, Data("pack".utf8))
        XCTAssertEqual(try JSONDecoder().decode(JSONValue.self, from: downloaded.listing)["id"], .string("xiangqi"))
        let answer = try await client.miniGameAgent(game: link.game, source: source)
        XCTAssertEqual(answer["status"], .string("ok"))
        do {
            _ = try await client.miniGameMessagePack(MiniGameLink(version: 1, game: "chess", kind: .score), messageID: source)
            XCTFail("The message named another game")
        } catch InstantClientError.invalidResponse {}
        do {
            _ = try await client.owner(nil).miniGameAgent(game: link.game, source: source)
            XCTFail("Message access must stay in the Group")
        } catch InstantClientError.invalidIdentifier {}
    }

    func testGroupRequestsCarryOnlyTheExpectedReference() async throws {
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [MiniGameURLProtocol.self]
        let session = URLSession(configuration: config)
        defer { session.invalidateAndCancel() }
        let client = InstantClient(baseURL: URL(string: "https://game.test")!, bearerToken: "pilot", session: session, ownerID: group)
        let link = try XCTUnwrap(read(message([score])).miniGame)
        try await client.openMiniGame(link, messageID: source)
        for origin in [nil, source] {
            let receipt = try await client.shareMiniGame(game: "orbit", title: "Orbit", score: 5, clientMessageID: UUID().uuidString, source: origin)
            XCTAssertEqual(receipt.text, "Shared")
        }
        let moment = MiniGameMoment(post: source, card: card)
        let shared = try await client.shareMomentGame(game: "orbit", score: 5, clientMessageID: UUID().uuidString, moment: moment)
        XCTAssertEqual(shared.text, "Shared")
        for (game, wrong) in [("orbit", MiniGameMoment(post: "post", card: card)), ("orbit", MiniGameMoment(post: source, card: "ABC")),
                              ("five", moment), ("u-0123456789abcdef0123", moment)] {
            do {
                _ = try await client.shareMomentGame(game: game, score: 5, clientMessageID: UUID().uuidString, moment: wrong)
                XCTFail("An invalid Moments score was sent")
            } catch InstantClientError.invalidIdentifier {}
        }
        do {
            _ = try await client.owner(nil).shareMomentGame(game: "orbit", score: 5, clientMessageID: UUID().uuidString, moment: moment)
            XCTFail("A Moments score went to Personal")
        } catch InstantClientError.invalidIdentifier {}
        for action in ["join", "watch", "place", "leave"] {
            _ = try await client.miniGameRoom(game: "five", device: UUID(), session: UUID(), action: action, revision: 1, cursor: 2, data: [], source: source)
        }
        _ = try await client.miniGameRoom(game: "sketch", device: UUID(), session: UUID(), action: "join", revision: 0, cursor: 0, data: [], share: true)
        _ = try await client.miniGameRoom(game: "sketch", device: UUID(), session: UUID(), action: "watch", revision: 0, cursor: 0, data: [])
        do {
            let wrong = try XCTUnwrap(read(message([invite])).miniGame)
            try await client.openMiniGame(wrong, messageID: source)
            XCTFail("A different game was authorized")
        } catch InstantClientError.invalidResponse {}
        do {
            try await client.owner(nil).openMiniGame(link, messageID: source)
            XCTFail("Personal has no group games")
        } catch InstantClientError.invalidIdentifier {}
    }

    func testAToymixLinkIsResolvedByIDWithoutTheGroup() async throws {
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [GameLibraryURLProtocol.self]
        let session = URLSession(configuration: config)
        defer { session.invalidateAndCancel() }
        let client = InstantClient(baseURL: URL(string: "https://library.test")!, bearerToken: "pilot", session: session, ownerID: group)
        let answer = try await client.resolveToymix(id: "orbit", sdkVersion: "2.3")
        XCTAssertEqual(answer, ToymixAnswer(card: ToymixCard(game: "orbit", title: "Orbit", icon: nil, opensInImpo: true,
                                                              url: URL(string: "https://toymix.app/play/orbit")!), fresh: 300, keep: 604_800))
        let hidden = try await client.resolveToymix(id: "u-0123456789abcdef0123", sdkVersion: "2.3")
        XCTAssertEqual(hidden, ToymixAnswer(card: nil, fresh: 60, keep: 0))
        for id in ["u-other", "u-0123456789ABCDEF0123", "../x", ""] {
            do {
                _ = try await client.resolveToymix(id: id, sdkVersion: "2.3")
                XCTFail("An invalid ID was sent")
            } catch InstantClientError.invalidIdentifier {}
        }
    }

    func testAToymixAnswerMustNameTheRequestedGame() throws {
        func check(_ id: String = "orbit", app: String = "impo", url: String = "https://toymix.app/play/orbit", as expected: String = "orbit") throws -> ToymixAnswer {
            let raw = #"{"version":1,"id":"\#(id)","status":"available","card":{"title":"Orbit","icon":"bm90IGEgcG5n"},"open":{"app":"\#(app)","url":"\#(url)"},"cache":{"fresh":300,"keep":600}}"#
            return try JSONDecoder().decode(ToymixResolution.self, from: Data(raw.utf8)).checked(expected)
        }
        XCTAssertNil(try check().card?.icon)
        XCTAssertEqual(try check(app: "toymix").card?.opensInImpo, false)
        XCTAssertEqual(try check(app: "later").card?.opensInImpo, false)
        XCTAssertEqual(try check(url: "https://toymix.app/agents/orbit").card?.opensInImpo, true)
        let work = "u-0123456789abcdef0123"
        XCTAssertEqual(try check(work, url: "https://toymix.app/play/" + work, as: work).card?.opensInImpo, false)
        XCTAssertThrowsError(try check("cat"))
        for url in ["https://toymix.app/play/cat", "https://toymix.app.evil.example/play/orbit", "http://toymix.app/play/orbit"] {
            XCTAssertThrowsError(try check(url: url), url)
        }
    }

    func testAPlayTicketComesFromTheAccountsAPI() async throws {
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [GameLibraryURLProtocol.self]
        let session = URLSession(configuration: config)
        defer { session.invalidateAndCancel() }
        let client = InstantClient(baseURL: URL(string: "https://library.test")!, bearerToken: "pilot", session: session)
        XCTAssertFalse(client.usesPlainHTTP)
        XCTAssertTrue(InstantClient(baseURL: URL(string: "http://127.0.0.1:3043")!, bearerToken: "pilot").usesPlainHTTP)
        let own = "u-0123456789abcdef0123"
        let current = try await client.playMiniGame(id: own)
        XCTAssertEqual(current["game"]?["version"], .number(2))
        let ticket = try await client.playMiniGame(id: own, version: 1)
        XCTAssertEqual(ticket["game"]?["version"], .number(1))
        let encoder = JSONEncoder()
        encoder.outputFormatting = .sortedKeys
        XCTAssertEqual(String(decoding: try encoder.encode(ticket["game"]), as: UTF8.self),
                       #"{"bytes":43897,"id":"u-0123456789abcdef0123","version":1}"#, "whole numbers stay whole for the game host")
        do {
            _ = try await client.playMiniGame(id: "orbit", version: 3)
            XCTFail("A game that was turned off was offered")
        } catch let error as InstantAPIError {
            XCTAssertEqual([String(error.statusCode), error.code], ["404", "mini_game_unavailable"])
        }
        for call: () async throws -> JSONValue in [
            { try await client.playMiniGame(id: "../x") }, { try await client.playMiniGame(id: own, version: 0) },
            { try await client.playMiniGame(id: own, version: 1_000_000) }
        ] {
            do {
                _ = try await call()
                XCTFail("An invalid request was sent")
            } catch InstantClientError.invalidIdentifier {}
        }
        do {
            _ = try await client.owner(group).shareMiniGame(game: own, title: "Star Hop", score: 1, clientMessageID: UUID().uuidString)
            XCTFail("A person's game sent a score")
        } catch InstantClientError.invalidIdentifier {}
    }
}

private final class ToymixSDKURLProtocol: URLProtocol, @unchecked Sendable {
    override class func canInit(with request: URLRequest) -> Bool { request.url?.host == "sdk.test" }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func stopLoading() {}
    override func startLoading() {
        let sdk = request.value(forHTTPHeaderField: "X-Toymix-SDK") ?? "original"
        let body: String
        if request.url?.path == "/api/v1/mini-games/message-pack" {
            XCTAssertEqual(sdk, "2.0")
            XCTAssertEqual(request.value(forHTTPHeaderField: "Impo-Owner"), group)
            body = #"{"link":{"version":1,"game":"orbit","kind":"score"},"game":{"id":"orbit","minRuntime":8,"packRuntime":7},"updateRequired":true}"#
        } else {
            XCTAssertNil(request.value(forHTTPHeaderField: "Impo-Owner"))
            body = #"{"sdk":"\#(sdk)"}"#
        }
        client?.urlProtocol(self, didReceive: HTTPURLResponse(url: request.url!, statusCode: 200, httpVersion: nil, headerFields: nil)!, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: Data(body.utf8))
        client?.urlProtocolDidFinishLoading(self)
    }
}

private final class GameLibraryURLProtocol: URLProtocol, @unchecked Sendable {
    override class func canInit(with request: URLRequest) -> Bool { request.url?.host == "library.test" }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func stopLoading() {}
    override func startLoading() {
        var data = request.httpBody ?? Data()
        if let stream = request.httpBodyStream {
            stream.open()
            defer { stream.close() }
            var buffer = [UInt8](repeating: 0, count: 4096)
            while stream.hasBytesAvailable {
                let count = stream.read(&buffer, maxLength: buffer.count)
                if count <= 0 { break }
                data.append(buffer, count: count)
            }
        }
        let fields = (try? JSONDecoder().decode([String: JSONValue].self, from: data)) ?? [:]
        var status = 200
        let response: String
        XCTAssertEqual(request.value(forHTTPHeaderField: "Authorization"), "Bearer pilot")
        XCTAssertNil(request.value(forHTTPHeaderField: "Impo-Owner"))
        switch (request.httpMethod, request.url?.path) {
        case ("POST", "/api/v1/mini-games/resolve"):
            XCTAssertEqual(request.value(forHTTPHeaderField: "X-Toymix-SDK"), "2.3")
            XCTAssertEqual(fields.keys.sorted(), ["id", "version"])
            response = fields["id"] == .string("orbit")
                ? #"{"version":1,"id":"orbit","status":"available","card":{"revision":7,"creator":"system","title":"Orbit","hint":"Tap.","icon":null},"open":{"app":"impo","url":"https://toymix.app/play/orbit"},"cache":{"fresh":300,"keep":604800}}"#
                : #"{"version":1,"id":"u-0123456789abcdef0123","status":"unavailable","cache":{"fresh":60,"keep":0}}"#
        case ("POST", "/api/v1/mini-games/games/u-0123456789abcdef0123/play"):
            XCTAssertTrue([[:], ["version": .number(1)]].contains(fields))
            let version = fields["version"] == nil ? 2 : 1
            response = #"{"game":{"id":"u-0123456789abcdef0123","version":\#(version),"bytes":43897},"url":"https://packs.test/a.pack","expiresAt":"2026-12-15T08:10:00.000Z"}"#
        case ("POST", "/api/v1/mini-games/games/orbit/play"):
            status = 404
            response = #"{"error":{"code":"mini_game_unavailable","message":"This game is unavailable.","retryable":false}}"#
        default:
            XCTFail("Unexpected route")
            return
        }
        client?.urlProtocol(self, didReceive: HTTPURLResponse(url: request.url!, statusCode: status, httpVersion: nil, headerFields: nil)!, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: Data(response.utf8))
        client?.urlProtocolDidFinishLoading(self)
    }
}

private final class MiniGameURLProtocol: URLProtocol, @unchecked Sendable {
    override class func canInit(with request: URLRequest) -> Bool { request.url?.host == "game.test" }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func stopLoading() {}
    override func startLoading() {
        var data = request.httpBody ?? Data()
        if let stream = request.httpBodyStream {
            stream.open()
            defer { stream.close() }
            var buffer = [UInt8](repeating: 0, count: 4096)
            while stream.hasBytesAvailable {
                let count = stream.read(&buffer, maxLength: buffer.count)
                if count <= 0 { break }
                data.append(buffer, count: count)
            }
        }
        let fields = (try? JSONDecoder().decode([String: JSONValue].self, from: data)) ?? [:]
        let response: String
        XCTAssertEqual(request.httpMethod, "POST")
        XCTAssertEqual(request.value(forHTTPHeaderField: "Impo-Owner"), group)
        XCTAssertEqual(request.value(forHTTPHeaderField: "Impo-Group-Chat"), "1")
        switch request.url?.path {
        case "/api/v1/mini-games/message-pack":
            XCTAssertEqual(fields, ["version": .number(1), "messageId": .string(source)])
            response = #"{"link":{"game":"xiangqi","kind":"score","version":1},"game":{"id":"xiangqi","agent":true},"pack":"cGFjaw=="}"#
        case "/api/v1/mini-games/agent":
            XCTAssertEqual(fields, ["version": .number(1), "game": .string("xiangqi"), "source": .string(source)])
            response = #"{"status":"ok"}"#
        case "/api/v1/mini-games/open":
            XCTAssertEqual(fields, ["version": .number(1), "messageId": .string(source)])
            response = #"{"game":"orbit","kind":"score","version":1}"#
        case "/api/v1/mini-games/share":
            XCTAssertEqual(fields.count, 5)
            XCTAssertEqual(fields["score"], .number(5))
            XCTAssertEqual(fields["version"], .number(1))
            XCTAssertEqual(fields["game"], .string("orbit"))
            XCTAssertNotNil(fields["clientMessageId"]?.string.flatMap(UUID.init(uuidString:)))
            if fields["source"] != nil { XCTAssertEqual(fields["source"], .string(source)) }
            else if fields["moment"] != nil { XCTAssertEqual(fields["moment"], .object(["post": .string(source), "card": .string(card)])) }
            else { XCTAssertEqual(fields["title"], .string("Orbit")) }
            response = #"{"messageId":"receipt","text":"Shared","sequence":1}"#
        case "/api/v1/mini-games/room":
            let joining = fields["game"] == .string("five")
            XCTAssertEqual(fields["source"], joining ? .string(source) : nil)
            XCTAssertEqual(fields["chatVersion"], joining || fields["action"] == .string("join") ? .number(1) : nil)
            response = #"{"status":"ok"}"#
        default:
            XCTFail("Unexpected route")
            return
        }
        client?.urlProtocol(self, didReceive: HTTPURLResponse(url: request.url!, statusCode: 200, httpVersion: nil, headerFields: nil)!, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: Data(response.utf8))
        client?.urlProtocolDidFinishLoading(self)
    }
}
