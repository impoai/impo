import Foundation
import Testing
@testable import MiniGameCatalog

@MainActor private final class Delegate: GameHostDelegate {
    var group = false
    var answer: Result<Data, any Error> = .success(Data(#"{"status":"ok","ticket":"t","expiresAt":5}"#.utf8))
    var agents = [String]()
    var turns = [GameTurn]()
    var scores = [Int]()

    var gameHostRoom: GameHost.Room? {
        guard group else { return nil }
        return { [weak self] turn, reply in
            self?.turns.append(turn)
            reply(["status": "ok", "revision": turn.revision])
        }
    }

    func gameHostAgentSession(game: String) async throws -> Data {
        agents.append(game)
        return try answer.get()
    }

    func gameHostFinished(score: Int) { scores.append(score) }
}

@MainActor private func call(_ host: GameHost, _ name: String, _ parameters: [AnyHashable: Any] = [:]) async -> (served: Bool, value: [String: Any]?) {
    var served = false
    var value: [String: Any]?
    await withCheckedContinuation { (done: CheckedContinuation<Void, Never>) in
        served = host.serve(name, parameters) {
            value = $0 as? [String: Any]
            done.resume()
        }
        if !served { done.resume() }
    }
    return (served, value)
}

@MainActor private func make(room: Bool = false, system: Bool = true, group: Bool = false) -> (GameHost, Delegate) {
    let delegate = Delegate()
    delegate.group = group
    let host = GameHost(game: room ? "five" : "xiangqi", system: system, room: room)
    host.delegate = delegate
    return (host, delegate)
}

@MainActor @Test func aSoloGameFinishesOnceAndTheHostPresentsTheScore() async {
    let (host, delegate) = make(system: false)
    #expect(await call(host, "plugin:finish", ["score": 24]).value?["status"] as? String == "ok")
    #expect(await call(host, "plugin:finish", ["score": 25]).value?["status"] as? String == "rejected")
    for _ in 0..<5 { await Task.yield() }
    #expect(delegate.scores == [24])
    #expect(await call(host, "plugin:groupTurn", ["action": "join", "revision": 0, "cursor": 0, "data": []]).served == false)
    #expect(await call(host, "plugin:share").served == false)
}

@MainActor @Test func theAgentCallSendsOnlyTheGameAndPassesTheObjectOn() async {
    let (host, delegate) = make()
    let reply = await call(host, "plugin:agentSession", ["session": "sess_other", "game": "chess", "source": UUID().uuidString])
    #expect(reply.value?["ticket"] as? String == "t")
    #expect(reply.value?["expiresAt"] as? Int == 5)
    #expect(delegate.agents == ["xiangqi"])
    delegate.answer = .success(Data("[1]".utf8))
    #expect(await call(host, "plugin:agentSession").value?["status"] as? String == "unavailable")
    delegate.answer = .failure(URLError(.notConnectedToInternet))
    #expect(await call(host, "plugin:agentSession").value?["status"] as? String == "unavailable")
}

@MainActor @Test func onlyASoloSystemGameMayAskForAnAgent() async {
    let (person, personal) = make(system: false)
    #expect(await call(person, "plugin:agentSession").served == false)
    let (room, group) = make(room: true, group: true)
    #expect(await call(room, "plugin:agentSession").served == false)
    #expect(personal.agents.isEmpty && group.agents.isEmpty)
    #expect(GameHost(game: "u-0123456789abcdef0123", system: false, room: false).system == false)
}

@MainActor @Test func aRoomGameTakesTurnsOnlyInAGroup() async {
    let (alone, personal) = make(room: true)
    #expect(await call(alone, "plugin:groupTurn", ["action": "join", "revision": 0, "cursor": 0, "data": []]).served == false)
    #expect(personal.turns.isEmpty)
    let (host, delegate) = make(room: true, group: true)
    #expect(await call(host, "plugin:groupTurn", ["action": "place", "revision": 3, "cursor": 1, "data": [7]]).value?["revision"] as? Int == 3)
    #expect(delegate.turns.first?.data == [7])
    #expect(await call(host, "plugin:groupTurn", ["action": "leave", "revision": 0, "cursor": 0, "data": []]).value?["status"] as? String == "retry")
    #expect(await call(host, "plugin:finish", ["score": 1]).served == false)
}

@MainActor @Test func aStoppedHostServesNothingAndDropsLateReplies() async {
    let (host, delegate) = make()
    var replies = 0
    #expect(host.serve("plugin:agentSession", [:]) { _ in replies += 1 })
    host.stop()
    for _ in 0..<5 { await Task.yield() }
    #expect(replies == 0)
    #expect(await call(host, "plugin:finish", ["score": 1]).served == false)
    #expect(delegate.scores.isEmpty)
}

@Test func theListMarksAgentTitles() throws {
    let entry: [String: Any] = [
        "id": "xiangqi", "creator": "system", "version": 1, "genre": "puzzle", "minPlayers": 1, "maxPlayers": 1, "icon": NSNull(),
        "bytes": 10, "sha256": String(repeating: "a", count: 64), "minRuntime": 1, "copy": ["en": ["Xiangqi", "Play"]]
    ]
    var marked = entry
    marked["agent"] = true
    var plain = entry
    plain["id"] = "orbit"
    let raw = try JSONSerialization.data(withJSONObject: ["etag": String(repeating: "b", count: 32), "games": [marked, plain]])
    #expect(try GameCatalog.index(raw).games.map(\.agent) == [true, false])
}

@MainActor @Test func SDKGamesCannotRequestServerSeats() async {
    let delegate = Delegate()
    delegate.group = true
    for runtime in [MiniGameRuntime.sdk11, .sdk12, .sdk13, .sdk14, .sdk15, .sdk20] {
        let host = GameHost(game: "sample", system: true, room: false, runtime: runtime)
        host.delegate = delegate
        #expect(await call(host, "plugin:agentSession").served == false)
        #expect(await call(host, "plugin:groupTurn", ["action": "join", "revision": 0, "cursor": 0, "data": []]).served == false)
        #expect(await call(host, "plugin:finish", ["score": 0]).value?["status"] as? String == "ok")
    }
    #expect(delegate.agents.isEmpty && delegate.turns.isEmpty)
}
