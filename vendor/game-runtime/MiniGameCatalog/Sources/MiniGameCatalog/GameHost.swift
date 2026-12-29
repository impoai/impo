import Foundation

public struct GameTurn: Sendable, Equatable {
    public let action: String
    public let revision: Int
    public let cursor: Int
    public let data: [Int]

    init?(_ parameters: [AnyHashable: Any]) {
        guard let action = parameters["action"] as? String, Self.actions.contains(action),
              let revision = parameters["revision"] as? Int, let cursor = parameters["cursor"] as? Int,
              let data = parameters["data"] as? [Int] else { return nil }
        self.action = action
        self.revision = revision
        self.cursor = cursor
        self.data = data
    }

    static let actions: Set<String> = ["join", "watch", "place", "stroke", "undo", "finish", "guess", "restart"]
}

@MainActor public protocol GameHostDelegate: AnyObject {
    var gameHostRoom: GameHost.Room? { get }
    func gameHostAI(game: String, sha256: String, input: String) async throws -> Data
    /// One model question of a first-party toy, or a look at its answer. The app signs the player in first when nobody is.
    func gameHostModel(game: String, sha256: String, request: Data) async throws -> Data
    func gameHostAgentSession(game: String) async throws -> Data
    func gameHostFinished(score: Int)
    var gameHostPlayerActions: Set<String> { get }
    func gameHostPlayerAction(_ action: String, reply: @escaping GameHost.Reply)
    func gameHostPlayerAction(_ action: String, quote: GameHost.CreditQuote, reply: @escaping GameHost.Reply)
}

public extension GameHostDelegate {
    var gameHostRoom: GameHost.Room? { nil }
    func gameHostAI(game: String, sha256: String, input: String) async throws -> Data { throw CatalogError.unavailable }
    func gameHostModel(game: String, sha256: String, request: Data) async throws -> Data { throw CatalogError.unavailable }
    var gameHostPlayerActions: Set<String> { [] }
    func gameHostPlayerAction(_ action: String, reply: @escaping GameHost.Reply) { reply(["status": "unavailable"]) }
    func gameHostPlayerAction(_ action: String, quote: GameHost.CreditQuote, reply: @escaping GameHost.Reply) { reply(["status": "unavailable"]) }
}

@MainActor public final class GameHost {
    public typealias Reply = (Any?) -> Void

    public struct CreditQuote: Sendable {
        public let id: String
        public let limit: Int

        fileprivate init?(_ parameters: [AnyHashable: Any]) {
            guard parameters.count == 3, let id = parameters["id"] as? String,
                  id.utf8.count == 43, id.range(of: "^[A-Za-z0-9_-]+$", options: .regularExpression) != nil,
                  let limit = parameters["limit"] as? Int, (1...100_000).contains(limit) else { return nil }
            self.id = id
            self.limit = limit
        }
    }
    public typealias Room = @MainActor (GameTurn, @escaping Reply) -> Void

    public weak var delegate: (any GameHostDelegate)?
    public let game: String
    public let system: Bool
    public let room: Bool
    private var reading: (digest: String, limit: Int)?
    private let runtime: MiniGameRuntime
    private let modelDigest: String?
    public private(set) var isStopped = false
    private var round = GameRound()
    private var calls = [UUID: Task<Void, Never>]()

    public init(game: String, system: Bool, room: Bool, runtime: MiniGameRuntime = .legacy, modelDigest: String? = nil) {
        self.game = game
        self.system = system
        self.room = room
        self.runtime = runtime
        self.modelDigest = modelDigest
    }

    public convenience init(_ game: MiniGame) {
        self.init(game: game.id, system: game.isSystem, room: game.multiplayer, runtime: game.runtime, modelDigest: game.modelDigest)
        reading = game.readingLimit.map { (game.sha256, $0) }
    }

    public func serve(_ name: String, _ parameters: [AnyHashable: Any], reply: @escaping Reply) -> Bool {
        guard !isStopped, let delegate else { return false }
        switch name {
        case "plugin:playerActions":
            let actions = system ? delegate.gameHostPlayerActions.intersection(["shareGame", "sendGame", "creditShop", "creditRequest"]) : []
            reply(["actions": actions.sorted()])
        case "plugin:playerAction":
            guard system, let action = parameters["action"] as? String,
                  ["shareGame", "sendGame", "creditShop", "creditRequest"].contains(action), delegate.gameHostPlayerActions.contains(action) else {
                reply(["status": "unavailable"])
                return true
            }
            if action == "creditRequest" {
                guard runtime == .legacy, !room, let quote = CreditQuote(parameters) else {
                    reply(Self.unavailable)
                    return true
                }
                delegate.gameHostPlayerAction(action, quote: quote, reply: reply)
            } else {
                delegate.gameHostPlayerAction(action, reply: reply)
            }
        case "plugin:groupTurn":
            guard runtime == .legacy, room, system, let call = delegate.gameHostRoom else { return false }
            guard let turn = GameTurn(parameters) else {
                reply(["status": "retry"])
                return true
            }
            call(turn, reply)
        case "plugin:agentSession":
            guard runtime == .legacy, !room, system else { return false }
            request(reply) { [game] in try await delegate.gameHostAgentSession(game: game) }
        case "plugin:gameAI":
            guard let reading, parameters.count == 1, let input = parameters["input"] as? String, input.utf8.count <= reading.limit else { return false }
            request(reply) { [game] in try await delegate.gameHostAI(game: game, sha256: reading.digest, input: input) }
        case "plugin:llm":
            guard let modelDigest, JSONSerialization.isValidJSONObject(parameters),
                  let body = try? JSONSerialization.data(withJSONObject: parameters) else { return false }
            request(reply) { [game] in try await delegate.gameHostModel(game: game, sha256: modelDigest, request: body) }
        case "plugin:finish":
            guard !room else { return false }
            finish(parameters, reply: reply)
        default:
            return false
        }
        return true
    }

    public func stop() {
        guard !isStopped else { return }
        isStopped = true
        calls.values.forEach { $0.cancel() }
        calls.removeAll()
    }

    private func finish(_ parameters: [AnyHashable: Any], reply: @escaping Reply) {
        guard let score = round.finish(parameters) else {
            reply(["status": "rejected"])
            return
        }
        reply(["status": "ok"])
        Task { [weak self] in
            guard let self, !self.isStopped else { return }
            self.delegate?.gameHostFinished(score: score)
        }
    }

    private func request(_ reply: @escaping Reply, run: @escaping @MainActor () async throws -> Data) {
        guard calls.count < Self.waitingCalls else {
            reply(Self.unavailable)
            return
        }
        let key = UUID()
        calls[key] = Task { [weak self] in
            defer { self?.calls[key] = nil }
            var answer: [String: Any] = Self.unavailable
            if let data = try? await run(),
               let value = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] {
                answer = value
            }
            guard let self, !self.isStopped, !Task.isCancelled else { return }
            reply(answer)
        }
    }

    private static let waitingCalls = 4
    private static let unavailable: [String: Any] = ["status": "unavailable"]
}
