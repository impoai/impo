import Foundation

/// Handoff carries identifiers only. The iPhone reads the message with its own signed-in account.
struct WatchMessageHandoff: Equatable, Identifiable, Sendable {
    static let activityType = "ai.impo.watch.message"
    static let messageKey = "watchOpenMessage"
    let taskID: String?
    let sessionID: String
    let messageID: String
    let sequence: Int
    var id: String { messageID }

    var payload: [String: Any] {
        var info: [String: Any] = ["session": sessionID, "message": messageID, "sequence": sequence]
        if let taskID { info["task"] = taskID }
        return info
    }

    func configure(_ activity: NSUserActivity) {
        activity.title = "Impo"
        activity.userInfo = payload
        activity.isEligibleForHandoff = true
    }

    init(taskID: String?, sessionID: String, messageID: String, sequence: Int) {
        self.taskID = taskID; self.sessionID = sessionID; self.messageID = messageID; self.sequence = sequence
    }

    init?(_ activity: NSUserActivity) {
        guard activity.activityType == Self.activityType, let info = activity.userInfo as? [String: Any] else { return nil }
        self.init(payload: info)
    }

    init?(payload info: [String: Any]) {
        guard let sessionID = info["session"] as? String,
              let messageID = info["message"] as? String, let sequence = info["sequence"] as? Int,
              UUID(uuidString: sessionID) != nil, UUID(uuidString: messageID) != nil,
              Self.validSequence(sequence) else { return nil }
        let taskID = info["task"] as? String
        guard info["task"] == nil || taskID.flatMap(UUID.init(uuidString:)) != nil else { return nil }
        self.init(taskID: taskID, sessionID: sessionID, messageID: messageID, sequence: sequence)
    }

    static func validSequence(_ sequence: Int) -> Bool {
        sequence > 0 && sequence < Int.max && Int64(sequence) < 9_007_199_254_740_991
    }
}
